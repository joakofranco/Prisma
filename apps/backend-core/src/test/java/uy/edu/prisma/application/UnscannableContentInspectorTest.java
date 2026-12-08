package uy.edu.prisma.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Optional;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.apache.commons.compress.archivers.zip.Zip64Mode;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream;
import org.apache.poi.hssf.record.crypto.Biff8EncryptionKey;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.poifs.crypt.EncryptionInfo;
import org.apache.poi.poifs.crypt.EncryptionMode;
import org.apache.poi.poifs.crypt.Encryptor;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import uy.edu.prisma.infrastructure.ClamAvClient;

class UnscannableContentInspectorTest {

  private static final byte[] TEXT =
      "contenido de la evidencia ".repeat(20).getBytes(StandardCharsets.UTF_8);

  static byte[] zip(String name, byte[] content) throws IOException {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
      zip.putNextEntry(new ZipEntry(name));
      zip.write(content);
      zip.closeEntry();
    }
    return bytes.toByteArray();
  }

  private static int indexOf(byte[] data, int third, int fourth) {
    for (int i = 0; i + 3 < data.length; i++) {
      if (data[i] == 'P' && data[i + 1] == 'K' && data[i + 2] == third && data[i + 3] == fourth) {
        return i;
      }
    }
    throw new AssertionError("cabecera no encontrada");
  }

  // Cambia el método declarado en la cabecera local, en el directorio central o en los dos.
  static byte[] withMethod(byte[] zip, Integer local, Integer central) {
    byte[] copy = zip.clone();
    if (local != null) {
      copy[indexOf(copy, 3, 4) + 8] = local.byteValue();
    }
    if (central != null) {
      copy[indexOf(copy, 1, 2) + 10] = central.byteValue();
    }
    return copy;
  }

  static byte[] withEncryptedFlag(byte[] zip) {
    byte[] copy = zip.clone();
    copy[indexOf(copy, 3, 4) + 6] |= 1;
    copy[indexOf(copy, 1, 2) + 8] |= 1;
    return copy;
  }

  static byte[] zip64(String name, byte[] content) {
    byte[] file = name.getBytes(StandardCharsets.US_ASCII);
    Deflater deflater = new Deflater(Deflater.DEFAULT_COMPRESSION, true);
    deflater.setInput(content);
    deflater.finish();
    byte[] deflated = new byte[content.length + 64];
    int compressed = deflater.deflate(deflated);
    deflater.end();
    CRC32 crc = new CRC32();
    crc.update(content);
    ByteBuffer out =
        ByteBuffer.allocate(compressed + 2 * file.length + 128).order(ByteOrder.LITTLE_ENDIAN);
    out.putInt(0x04034b50).putShort((short) 45).putShort((short) 0).putShort((short) 8);
    out.putShort((short) 0).putShort((short) 0x21).putInt((int) crc.getValue());
    out.putInt(-1).putInt(-1).putShort((short) file.length).putShort((short) 20).put(file);
    out.putShort((short) 1).putShort((short) 16).putLong(content.length).putLong(compressed);
    out.put(deflated, 0, compressed);
    int directory = out.position();
    out.putInt(0x02014b50).putShort((short) 45).putShort((short) 45).putShort((short) 0);
    out.putShort((short) 8).putShort((short) 0).putShort((short) 0x21);
    out.putInt((int) crc.getValue()).putInt(compressed).putInt(content.length);
    out.putShort((short) file.length).putShort((short) 0).putShort((short) 0);
    out.putShort((short) 0).putShort((short) 0).putInt(0).putInt(0).put(file);
    int size = out.position() - directory;
    out.putInt(0x06054b50).putShort((short) 0).putShort((short) 0).putShort((short) 1);
    out.putShort((short) 1).putInt(size).putInt(directory).putShort((short) 0);
    return Arrays.copyOf(out.array(), out.position());
  }

  private static byte[] zipWithExtraField(String name) throws IOException {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
      ZipEntry entry = new ZipEntry(name);
      entry.setExtra(new byte[] {(byte) 0xFE, (byte) 0xCA, 0, 0});
      zip.putNextEntry(entry);
      zip.write(TEXT);
      zip.closeEntry();
    }
    return bytes.toByteArray();
  }

  private static byte[] withZip64ExtraId(byte[] zip, int extraOffset) {
    byte[] copy = zip.clone();
    assertEquals((byte) 0xFE, copy[extraOffset]);
    copy[extraOffset] = 1;
    copy[extraOffset + 1] = 0;
    return copy;
  }

  private static String signatureOf(byte[] content) {
    Optional<ClamAvClient.ScanResult> found = UnscannableContentInspector.inspect(content);
    assertTrue(found.isPresent(), "tendría que ser no analizable");
    assertEquals(ClamAvClient.Status.NOT_ANALYZABLE, found.get().status());
    return found.get().signature();
  }

  private static void assertNothingFound(byte[] content) {
    assertEquals(Optional.empty(), UnscannableContentInspector.inspect(content));
  }

  @Test
  void ordinaryContentIsLeftAlone() throws Exception {
    assertNothingFound("%PDF-1.4".getBytes(StandardCharsets.US_ASCII));
    assertNothingFound(new byte[0]);
    assertNothingFound(zip("a.txt", TEXT));
    assertNothingFound(zip("a.zip", zip("b.zip", zip("c.txt", TEXT))));
    assertNothingFound(zip("carpeta/", new byte[0]));
    assertNothingFound(zip("planilla.xlsx", xlsx()));
    assertNothingFound(zip("planilla.xls", xls(null)));
  }

  @Test
  void aBzip2EntryIsNotRejectedBecauseTheAntivirusOpensIt() throws Exception {
    ByteArrayOutputStream compressed = new ByteArrayOutputStream();
    try (BZip2CompressorOutputStream out = new BZip2CompressorOutputStream(compressed)) {
      out.write(TEXT);
    }
    CRC32 crc = new CRC32();
    crc.update(TEXT);
    ZipArchiveEntry entry = new ZipArchiveEntry("a.txt");
    entry.setMethod(12);
    entry.setSize(TEXT.length);
    entry.setCompressedSize(compressed.size());
    entry.setCrc(crc.getValue());
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (ZipArchiveOutputStream zip = new ZipArchiveOutputStream(bytes)) {
      zip.addRawArchiveEntry(entry, new ByteArrayInputStream(compressed.toByteArray()));
    }

    assertNothingFound(bytes.toByteArray());
  }

  @ParameterizedTest
  @ValueSource(ints = {14, 93, 95, 98})
  void anEntryTheAntivirusCannotDecompressIsFoundAtAnyDepth(int method) throws Exception {
    byte[] unsupported = withMethod(zip("a.txt", TEXT), method, method);
    String expected = "PRISMA.Unreadable.ZipMethod" + method;

    assertEquals(expected, signatureOf(unsupported));
    assertEquals(expected, signatureOf(zip("dentro.zip", unsupported)));
    assertEquals(expected, signatureOf(zip("o.zip", zip("dentro.zip", unsupported))));
  }

  @Test
  void headersThatDisagreeAreNotTrusted() throws Exception {
    byte[] plain = zip("a.txt", TEXT);

    assertEquals("PRISMA.Unreadable.ZipMethod14", signatureOf(withMethod(plain, 14, null)));
    assertEquals("PRISMA.Unreadable.ZipMethod14", signatureOf(withMethod(plain, null, 14)));
    // Los dos métodos se pueden abrir, pero no son el mismo.
    assertEquals("PRISMA.Unreadable.ZipHeaders", signatureOf(withMethod(plain, 0, null)));
  }

  @Test
  void anEncryptedEntryIsFoundInANestedZip() throws Exception {
    byte[] encrypted = withEncryptedFlag(zip("a.txt", TEXT));

    assertEquals("PRISMA.Encrypted.Zip", signatureOf(zip("dentro.zip", encrypted)));
    assertEquals(
        "PRISMA.Encrypted.Zip",
        signatureOf(zip("dentro.zip", withMethod(zip("a.txt", TEXT), 99, 99))));
  }

  @Test
  void aZip64EntryIsFoundAtAnyDepthBecauseTheAntivirusSkipsIt() throws Exception {
    String expected = "PRISMA.Unreadable.Zip64";
    byte[] zip64 = zip64("a.txt", TEXT);

    assertEquals(expected, signatureOf(zip64));
    assertEquals(expected, signatureOf(zip("dentro.zip", zip64)));
    assertEquals(expected, signatureOf(zip("o.zip", zip("dentro.zip", zip64))));
  }

  @Test
  void aZip64ArchiveWrittenByAStandardToolIsFound() throws Exception {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (ZipArchiveOutputStream zip = new ZipArchiveOutputStream(bytes)) {
      zip.setUseZip64(Zip64Mode.Always);
      zip.putArchiveEntry(new ZipArchiveEntry("a.txt"));
      zip.write(TEXT);
      zip.closeArchiveEntry();
    }

    assertEquals("PRISMA.Unreadable.Zip64", signatureOf(bytes.toByteArray()));
    assertEquals("PRISMA.Unreadable.Zip64", signatureOf(zip("dentro.zip", bytes.toByteArray())));
  }

  @Test
  void aZip64ExtraFieldInEitherHeaderIsEnough() throws Exception {
    String name = "a.txt";
    byte[] plain = zipWithExtraField(name);
    assertNothingFound(plain);

    int local = indexOf(plain, 3, 4) + 30 + name.length();
    int central = indexOf(plain, 1, 2) + 46 + name.length();

    assertEquals("PRISMA.Unreadable.Zip64", signatureOf(withZip64ExtraId(plain, local)));
    assertEquals("PRISMA.Unreadable.Zip64", signatureOf(withZip64ExtraId(plain, central)));
  }

  @Test
  void aNestedZipThatCannotBeOpenedIsNotAnalyzable() throws Exception {
    byte[] whole = zip("a.txt", TEXT);
    byte[] truncated = Arrays.copyOf(whole, whole.length / 2);

    assertEquals("PRISMA.Unreadable.Zip", signatureOf(zip("roto.zip", truncated)));
  }

  @Test
  void passwordProtectedOfficeDocumentsInsideAZipAreFound() throws Exception {
    String expected = "PRISMA.Encrypted.Office";

    assertEquals(expected, signatureOf(zip("a.xlsx", encrypted(xlsx(), EncryptionMode.agile))));
    assertEquals(expected, signatureOf(zip("a.docx", encrypted(xlsx(), EncryptionMode.standard))));
    assertEquals(expected, signatureOf(zip("a.xls", xls("Secreto123"))));
    // .doc: se arma a mano la cabecera, con y sin la marca fEncrypted.
    assertEquals(expected, signatureOf(zip("a.doc", doc(true))));
    assertNothingFound(zip("a.doc", doc(false)));
  }

  @Test
  void anOle2HeaderThatIsNotADocumentIsLeftToTheAntivirus() throws Exception {
    byte[] garbage = {
      (byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1, 1, 2
    };

    assertNothingFound(zip("a.bin", garbage));
  }

  @Test
  void nestingAndEntryCountHaveACeiling() throws Exception {
    byte[] nested = zip("a.txt", TEXT);
    for (int i = 1; i < UnscannableContentInspector.MAX_DEPTH; i++) {
      nested = zip("n.zip", nested);
    }
    assertNothingFound(nested);
    assertEquals("PRISMA.Limits.ZipDepth", signatureOf(zip("n.zip", nested)));

    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
      for (int i = 0; i <= UnscannableContentInspector.MAX_ENTRIES; i++) {
        zip.putNextEntry(new ZipEntry("v" + i));
        zip.closeEntry();
      }
    }
    assertEquals("PRISMA.Limits.ZipEntries", signatureOf(bytes.toByteArray()));
  }

  @Test
  void nestedZipsThatExpandTooMuchAreNotLoadedInMemory() throws Exception {
    // Un ZIP anidado (por su firma) que se expande más allá del presupuesto.
    byte[] block = new byte[1024 * 1024];
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
      zip.putNextEntry(new ZipEntry("enorme.zip"));
      zip.write(new byte[] {0x50, 0x4B, 0x03, 0x04});
      for (long written = 0;
          written <= UnscannableContentInspector.MAX_NESTED_BYTES;
          written += block.length) {
        zip.write(block);
      }
      zip.closeEntry();
    }

    assertEquals("PRISMA.Limits.ZipSize", signatureOf(bytes.toByteArray()));
  }

  private static byte[] xlsx() throws IOException {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (XSSFWorkbook workbook = new XSSFWorkbook()) {
      workbook.createSheet("a");
      workbook.write(bytes);
    }
    return bytes.toByteArray();
  }

  private static byte[] xls(String password) throws IOException {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    Biff8EncryptionKey.setCurrentUserPassword(password);
    try (HSSFWorkbook workbook = new HSSFWorkbook()) {
      workbook.createSheet("a");
      workbook.write(bytes);
    } finally {
      Biff8EncryptionKey.setCurrentUserPassword(null);
    }
    return bytes.toByteArray();
  }

  private static byte[] encrypted(byte[] document, EncryptionMode mode)
      throws IOException, GeneralSecurityException {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (POIFSFileSystem fs = new POIFSFileSystem()) {
      Encryptor encryptor = new EncryptionInfo(mode).getEncryptor();
      encryptor.confirmPassword("Secreto123");
      try (OutputStream out = encryptor.getDataStream(fs)) {
        out.write(document);
      }
      fs.writeFilesystem(bytes);
    }
    return bytes.toByteArray();
  }

  private static byte[] doc(boolean encrypted) throws IOException {
    byte[] fib = new byte[512];
    fib[11] = (byte) (encrypted ? 0x01 : 0x00);
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (POIFSFileSystem fs = new POIFSFileSystem()) {
      fs.createDocument(new ByteArrayInputStream(fib), "WordDocument");
      fs.writeFilesystem(bytes);
    }
    return bytes.toByteArray();
  }
}
