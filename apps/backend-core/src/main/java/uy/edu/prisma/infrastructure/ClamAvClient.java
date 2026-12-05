package uy.edu.prisma.infrastructure;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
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
  // La muestra de la comprobación pesa unos 10 kB y clamd la resuelve en milisegundos. La espera es
  // corta porque las tareas programadas comparten un solo hilo.
  private static final int CHECK_TIMEOUT_MS = 10_000;
  // El motor admite 256 argumentos en un encabezado MIME. Es un valor fijo del código de ClamAV: no
  // se cambia en clamd.conf.
  private static final int CHECK_SAMPLE_ARGUMENTS = 1_000;
  private static final String CHECK_SAMPLE_ENTRY = "autochequeo.txt";
  // Posición de los indicadores dentro de las cabeceras de un ZIP.
  private static final int LOCAL_HEADER_FLAGS = 6;
  private static final int CENTRAL_HEADER_FLAGS = 8;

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

  /** Estado de una alerta ({@code AlertExceedsMax} o {@code AlertEncrypted}) en clamd. */
  public enum AlertState {
    /** clamd avisó lo que la alerta tiene que avisar sobre la muestra. */
    ACTIVE,
    /** clamd dio por limpia la muestra. */
    MISSING,
    /** No hubo una respuesta de la que se pueda concluir algo. */
    UNKNOWN
  }

  /** {@code detail} explica un {@link AlertState#UNKNOWN}. */
  public record AlertCheck(AlertState state, String detail) {}

  private final ClamAvProperties properties;

  public ClamAvClient(ClamAvProperties properties) {
    this.properties = properties;
  }

  public ScanResult scan(byte[] content) {
    try {
      return instream(content, (int) properties.timeout().toMillis());
    } catch (IOException e) {
      log.warn("No se pudo analizar el archivo con ClamAV: {}", e.getMessage());
      return ScanResult.error(e.getMessage());
    }
  }

  /**
   * Comprueba por comportamiento que clamd avise cuando un contenido supera sus límites: el
   * protocolo no permite leer su configuración. Le manda un correo inofensivo con un encabezado de
   * más argumentos de los que el motor procesa. Con {@code AlertExceedsMax yes} contesta {@code
   * Heuristics.Limits.Exceeded.*}; sin la alerta, {@code OK}.
   *
   * <p>No comprueba los valores de los límites ni que {@code MaxFileSize} quede por encima de
   * {@code MaxScanSize}. Con {@code ScanMail no} informaría que falta la alerta aunque esté.
   */
  public AlertCheck checkLimitsAlert() {
    return checkAlert(limitsAlertSample(), Evidence.NotAnalyzableCause.LIMITS);
  }

  /**
   * Lo mismo con {@code AlertEncrypted}: le manda un ZIP inofensivo cuya única entrada está marcada
   * como cifrada. Con la alerta contesta {@code Heuristics.Encrypted.Zip}; sin ella, {@code OK}.
   *
   * <p>Prueba la alerta con un ZIP: no los otros formatos. Con {@code ScanArchive no} informaría
   * que falta la alerta aunque esté.
   */
  public AlertCheck checkEncryptedAlert() {
    return checkAlert(encryptedAlertSample(), Evidence.NotAnalyzableCause.ENCRYPTED);
  }

  /** La alerta está activa solo si clamd avisa por la causa que la muestra provoca. */
  private AlertCheck checkAlert(byte[] sample, Evidence.NotAnalyzableCause expected) {
    try {
      ScanResult result =
          instream(sample, (int) Math.min(CHECK_TIMEOUT_MS, properties.timeout().toMillis()));
      return switch (result.status()) {
        case NOT_ANALYZABLE ->
            result.cause() == expected
                ? new AlertCheck(AlertState.ACTIVE, null)
                : unexpectedSignature(result);
        case CLEAN -> new AlertCheck(AlertState.MISSING, null);
        case INFECTED -> unexpectedSignature(result);
        case ERROR -> new AlertCheck(AlertState.UNKNOWN, result.detail());
      };
    } catch (IOException e) {
      return new AlertCheck(AlertState.UNKNOWN, e.getMessage());
    }
  }

  private static AlertCheck unexpectedSignature(ScanResult result) {
    return new AlertCheck(
        AlertState.UNKNOWN, "firma inesperada para la muestra: " + result.signature());
  }

  // El identificador al azar hace que cada muestra sea distinta: clamd recuerda lo que ya dio por
  // limpio y no debe contestar de memoria.
  static byte[] limitsAlertSample() {
    StringBuilder mail =
        new StringBuilder("From: autochequeo@prisma.invalid\r\n")
            .append("To: autochequeo@prisma.invalid\r\n")
            .append("Subject: PRISMA autochequeo del antivirus ")
            .append(UUID.randomUUID())
            .append("\r\nMIME-Version: 1.0\r\nContent-Type: text/plain");
    for (int i = 0; i < CHECK_SAMPLE_ARGUMENTS; i++) {
      mail.append(";\r\n a").append(i).append("=x");
    }
    mail.append("\r\n\r\nMensaje de prueba sin contenido.\r\n");
    return mail.toString().getBytes(StandardCharsets.US_ASCII);
  }

  // Un ZIP con una entrada de texto sin comprimir y el bit de «cifrada» puesto a mano: no hay clave
  // ni contenido oculto. El identificador al azar evita la respuesta de memoria, como arriba.
  static byte[] encryptedAlertSample() {
    byte[] text =
        ("PRISMA autochequeo del antivirus " + UUID.randomUUID())
            .getBytes(StandardCharsets.US_ASCII);
    CRC32 crc = new CRC32();
    crc.update(text);
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
      ZipEntry entry = new ZipEntry(CHECK_SAMPLE_ENTRY);
      entry.setMethod(ZipEntry.STORED);
      entry.setSize(text.length);
      entry.setCompressedSize(text.length);
      entry.setCrc(crc.getValue());
      zip.putNextEntry(entry);
      zip.write(text);
      zip.closeEntry();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    byte[] sample = bytes.toByteArray();
    // El directorio central empieza donde lo dice el registro final (los últimos 22 bytes).
    int centralDirectory =
        ByteBuffer.wrap(sample, sample.length - 6, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
    sample[LOCAL_HEADER_FLAGS] |= 1;
    sample[centralDirectory + CENTRAL_HEADER_FLAGS] |= 1;
    return sample;
  }

  private ScanResult instream(byte[] content, int readTimeoutMs) throws IOException {
    try (Socket socket = new Socket()) {
      socket.connect(
          new InetSocketAddress(properties.host(), properties.port()), CONNECT_TIMEOUT_MS);
      socket.setSoTimeout(readTimeoutMs);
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
