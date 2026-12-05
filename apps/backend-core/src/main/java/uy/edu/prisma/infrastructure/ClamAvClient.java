package uy.edu.prisma.infrastructure;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import uy.edu.prisma.config.ClamAvConfig.ClamAvProperties;
import uy.edu.prisma.domain.entity.Evidence;

@Component
public class ClamAvClient {

  private static final Logger log = LoggerFactory.getLogger(ClamAvClient.class);
  private static final int CHUNK_SIZE = 64 * 1024;
  private static final int CONNECT_TIMEOUT_MS = 5_000;
  private static final int PING_TIMEOUT_MS = 5_000;

  // Alerta de AlertExceedsMax: clamd dejó de mirar parte del archivo porque supera uno de sus
  // límites (MaxScanSize, MaxFileSize, MaxFiles, MaxRecursion, MaxScanTime, Email*). La llama
  // FOUND, pero no es una detección. Se compara el nombre completo: el prefijo
  // «Heuristics.Limits.Exceeded.» lo reserva el motor, y una firma de una base no oficial llega con
  // el sufijo «.UNOFFICIAL».
  private static final Pattern LIMITS_EXCEEDED =
      Pattern.compile("Heuristics\\.Limits\\.Exceeded\\.[A-Za-z0-9]+");
  // Alerta de AlertEncrypted: contenido cifrado o protegido (Zip, 7Zip, RAR, PDF), que clamd no
  // puede revisar. También la llama FOUND y se compara entera por lo mismo.
  private static final Pattern ENCRYPTED = Pattern.compile("Heuristics\\.Encrypted\\.[A-Za-z0-9]+");

  public enum Status {
    CLEAN,
    INFECTED,
    /** clamd contestó, pero no pudo revisar el archivo entero: no se sabe si está limpio. */
    NOT_ANALYZABLE,
    ERROR
  }

  public record ScanResult(Status status, String signature, String detail) {
    static ScanResult clean() {
      return new ScanResult(Status.CLEAN, null, null);
    }

    static ScanResult infected(String signature) {
      return new ScanResult(Status.INFECTED, signature, null);
    }

    /**
     * {@code signature} es la alerta (de clamd o propia, con el prefijo {@code PRISMA.}); {@code
     * detail}, su última parte: el límite superado, el formato cifrado o lo que no se puede abrir.
     */
    public static ScanResult notAnalyzable(String signature) {
      return new ScanResult(
          Status.NOT_ANALYZABLE, signature, signature.substring(signature.lastIndexOf('.') + 1));
    }

    /** Por qué no se pudo revisar entero. Solo tiene sentido con {@link Status#NOT_ANALYZABLE}. */
    public Evidence.NotAnalyzableCause cause() {
      if (signature.contains(".Limits.")) {
        return Evidence.NotAnalyzableCause.LIMITS;
      }
      return signature.contains(".Encrypted.")
          ? Evidence.NotAnalyzableCause.ENCRYPTED
          : Evidence.NotAnalyzableCause.UNREADABLE;
    }

    static ScanResult error(String detail) {
      return new ScanResult(Status.ERROR, null, detail);
    }
  }

  private final ClamAvProperties properties;

  public ClamAvClient(ClamAvProperties properties) {
    this.properties = properties;
  }

  public ScanResult scan(byte[] content) {
    try (Socket socket = new Socket()) {
      socket.connect(
          new InetSocketAddress(properties.host(), properties.port()), CONNECT_TIMEOUT_MS);
      socket.setSoTimeout((int) properties.timeout().toMillis());
      DataOutputStream out = new DataOutputStream(socket.getOutputStream());
      out.write("zINSTREAM\0".getBytes(StandardCharsets.US_ASCII));
      for (int offset = 0; offset < content.length; offset += CHUNK_SIZE) {
        int length = Math.min(CHUNK_SIZE, content.length - offset);
        out.writeInt(length);
        out.write(content, offset, length);
      }
      out.writeInt(0);
      out.flush();
      return parse(readReply(socket.getInputStream()));
    } catch (IOException e) {
      log.warn("No se pudo analizar el archivo con ClamAV: {}", e.getMessage());
      return ScanResult.error(e.getMessage());
    }
  }

  /**
   * {@code PING} de clamd, con espera corta. Después de un análisis fallido sirve para distinguir
   * un antivirus caído (no contesta) de un archivo que el antivirus no puede analizar.
   */
  public boolean isAlive() {
    try (Socket socket = new Socket()) {
      socket.connect(
          new InetSocketAddress(properties.host(), properties.port()), CONNECT_TIMEOUT_MS);
      socket.setSoTimeout(PING_TIMEOUT_MS);
      socket.getOutputStream().write("zPING\0".getBytes(StandardCharsets.US_ASCII));
      socket.getOutputStream().flush();
      return "PONG".equals(readReply(socket.getInputStream()));
    } catch (IOException e) {
      log.debug("ClamAV no responde al PING: {}", e.getMessage());
      return false;
    }
  }

  private static String readReply(InputStream in) throws IOException {
    return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\0", "").strip();
  }

  static ScanResult parse(String reply) {
    if (reply.endsWith("OK")) {
      return ScanResult.clean();
    }
    if (reply.endsWith("FOUND")) {
      String body = reply.substring(0, reply.length() - "FOUND".length()).strip();
      int colon = body.indexOf(':');
      String signature = colon >= 0 ? body.substring(colon + 1).strip() : body;
      return LIMITS_EXCEEDED.matcher(signature).matches() || ENCRYPTED.matcher(signature).matches()
          ? ScanResult.notAnalyzable(signature)
          : ScanResult.infected(signature);
    }
    return ScanResult.error(reply.isEmpty() ? "Respuesta vacía de ClamAV" : reply);
  }
}
