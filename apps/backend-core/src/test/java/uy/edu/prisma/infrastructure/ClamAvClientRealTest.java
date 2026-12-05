package uy.edu.prisma.infrastructure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lowagie.text.Document;
import com.lowagie.text.Paragraph;
import com.lowagie.text.pdf.PdfWriter;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import uy.edu.prisma.config.ClamAvConfig.ClamAvProperties;

@EnabledIfEnvironmentVariable(named = "CLAMAV_HOST", matches = ".+")
class ClamAvClientRealTest {

  private static final String EICAR =
      "X5O!P%@AP[4\\PZX54(P^)7CC)7}$EICAR-STANDARD-ANTIVIRUS-TEST-FILE!$H+H*";

  private ClamAvClient client() {
    String host = System.getenv("CLAMAV_HOST");
    int port = Integer.parseInt(System.getenv().getOrDefault("CLAMAV_PORT", "3310"));
    return new ClamAvClient(new ClamAvProperties(host, port, Duration.ofMinutes(3)));
  }

  @Test
  void eicarIsDetectedByTheRealAntivirus() {
    ClamAvClient.ScanResult result = client().scan(EICAR.getBytes(StandardCharsets.US_ASCII));

    assertEquals(ClamAvClient.Status.INFECTED, result.status());
    assertTrue(result.signature().toUpperCase().contains("EICAR"), result.signature());
  }

  // CLAMAV_LIMITS_ALERT=missing para probar contra un clamd sin AlertExceedsMax.
  @Test
  void theLimitsAlertIsRecognizedOnTheRealAntivirus() {
    ClamAvClient.AlertState expected = expected("CLAMAV_LIMITS_ALERT");

    for (int i = 0; i < 2; i++) {
      ClamAvClient.AlertCheck check = client().checkLimitsAlert();
      assertEquals(expected, check.state(), check.detail());
    }
  }

  // CLAMAV_ENCRYPTED_ALERT=missing para probar contra un clamd sin AlertEncrypted.
  @Test
  void theEncryptedAlertIsRecognizedOnTheRealAntivirus() {
    ClamAvClient.AlertState expected = expected("CLAMAV_ENCRYPTED_ALERT");

    for (int i = 0; i < 2; i++) {
      ClamAvClient.AlertCheck check = client().checkEncryptedAlert();
      assertEquals(expected, check.state(), check.detail());
    }
  }

  private static ClamAvClient.AlertState expected(String variable) {
    return "missing".equals(System.getenv(variable))
        ? ClamAvClient.AlertState.MISSING
        : ClamAvClient.AlertState.ACTIVE;
  }

  @Test
  void aHarmlessFileIsCleanWithTheRealAntivirus() {
    ClamAvClient.ScanResult result =
        client().scan("%PDF-1.4 contenido inofensivo".getBytes(StandardCharsets.US_ASCII));

    assertEquals(ClamAvClient.Status.CLEAN, result.status());
    assertNull(result.signature());
  }

  @Test
  void aFileAtTheHundredMegabyteLimitIsScanned() {
    byte[] content = new byte[100 * 1024 * 1024];

    ClamAvClient.ScanResult result = client().scan(content);

    assertEquals(ClamAvClient.Status.CLEAN, result.status(), result.detail());
  }

  @Test
  void eicarInsideALargeZipIsStillDetected() throws Exception {
    byte[] filler = new byte[1024 * 1024];
    int fillerMegabytes = 99;
    CRC32 crc = new CRC32();
    for (int i = 0; i < fillerMegabytes; i++) {
      crc.update(filler);
    }
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
      ZipEntry stored = new ZipEntry("relleno.bin");
      stored.setMethod(ZipEntry.STORED);
      stored.setSize((long) fillerMegabytes * filler.length);
      stored.setCompressedSize(stored.getSize());
      stored.setCrc(crc.getValue());
      zip.putNextEntry(stored);
      for (int i = 0; i < fillerMegabytes; i++) {
        zip.write(filler);
      }
      zip.closeEntry();
      zip.putNextEntry(new ZipEntry("eicar.txt"));
      zip.write(EICAR.getBytes(StandardCharsets.US_ASCII));
      zip.closeEntry();
    }
    assertTrue(bytes.size() > 98 * 1024 * 1024);

    ClamAvClient.ScanResult result = client().scan(bytes.toByteArray());

    assertEquals(ClamAvClient.Status.INFECTED, result.status(), result.detail());
  }

  /** Con {@code AlertEncrypted yes}, como en docker-compose.yml. */
  @Test
  void anEncryptedZipInsideAZipIsNotReportedAsClean() throws Exception {
    byte[] inner = zip("a.txt", "contenido".getBytes(StandardCharsets.US_ASCII));
    // Marca de «cifrada» (bit 0) en la cabecera local y en el directorio central.
    inner[6] |= 1;
    inner[indexOfCentralDirectory(inner) + 8] |= 1;

    ClamAvClient.ScanResult result = client().scan(zip("dentro.zip", inner));

    assertEquals(ClamAvClient.Status.NOT_ANALYZABLE, result.status(), result.toString());
    assertEquals("Zip", result.detail());
  }

  @Test
  void aPasswordProtectedPdfIsNotReportedAsClean() throws Exception {
    ClamAvClient.ScanResult result = client().scan(encryptedPdfWithEicar("Usuario123"));

    assertEquals(ClamAvClient.Status.NOT_ANALYZABLE, result.status(), result.toString());
    assertEquals("PDF", result.detail());
  }

  /** Solo con restricciones de permisos (se abre sin clave): clamd la descifra y la revisa. */
  @Test
  void aPermissionRestrictedPdfIsStillScannedInside() throws Exception {
    ClamAvClient.ScanResult result = client().scan(encryptedPdfWithEicar(null));

    assertEquals(ClamAvClient.Status.INFECTED, result.status(), result.toString());
  }

  // PDF cifrado que lleva EICAR como adjunto: solo se detecta si el antivirus logra descifrarlo.
  private static byte[] encryptedPdfWithEicar(String userPassword) throws Exception {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    Document document = new Document();
    PdfWriter writer = PdfWriter.getInstance(document, bytes);
    writer.setEncryption(
        userPassword == null ? null : userPassword.getBytes(StandardCharsets.US_ASCII),
        "Duenio123".getBytes(StandardCharsets.US_ASCII),
        PdfWriter.ALLOW_PRINTING,
        PdfWriter.ENCRYPTION_AES_128);
    document.open();
    document.add(new Paragraph("evidencia"));
    writer.addFileAttachment("adjunto", EICAR.getBytes(StandardCharsets.US_ASCII), null, "e.txt");
    document.close();
    return bytes.toByteArray();
  }

  private static byte[] zip(String name, byte[] content) throws Exception {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
      zip.putNextEntry(new ZipEntry(name));
      zip.write(content);
      zip.closeEntry();
    }
    return bytes.toByteArray();
  }

  private static int indexOfCentralDirectory(byte[] zip) {
    for (int i = 0; i + 3 < zip.length; i++) {
      if (zip[i] == 'P' && zip[i + 1] == 'K' && zip[i + 2] == 1 && zip[i + 3] == 2) {
        return i;
      }
    }
    throw new AssertionError("sin directorio central");
  }

  /**
   * Con la configuración de docker-compose.yml: un ZIP chico cuya única entrada se expande a 230 MB
   * supera {@code MaxScanSize}. Con {@code MaxFileSize} por debajo de {@code MaxScanSize}, clamd
   * recorta la entrada y contesta {@code OK}.
   */
  @Test
  void aZipThatExpandsBeyondTheScanLimitIsNotReportedAsClean() throws Exception {
    byte[] filler = new byte[1024 * 1024];
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
      zip.putNextEntry(new ZipEntry("relleno.bin"));
      for (int i = 0; i < 230; i++) {
        zip.write(filler);
      }
      zip.closeEntry();
    }

    ClamAvClient.ScanResult result = client().scan(bytes.toByteArray());

    assertEquals(ClamAvClient.Status.NOT_ANALYZABLE, result.status(), result.toString());
    assertEquals("MaxScanSize", result.detail());
  }
}
