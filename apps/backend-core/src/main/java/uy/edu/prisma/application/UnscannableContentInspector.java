package uy.edu.prisma.application;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Collections;
import java.util.Optional;
import java.util.Set;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.apache.commons.compress.utils.SeekableInMemoryByteChannel;
import org.apache.poi.poifs.filesystem.DirectoryNode;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import uy.edu.prisma.infrastructure.ClamAvClient.ScanResult;

/**
 * Segunda mirada sobre lo que clamd dio por limpio: busca, dentro de un ZIP (o .docx) y de los ZIP
 * que lleve adentro, contenido que clamd no abre y tampoco avisa, aun con {@code AlertEncrypted}:
 * entradas comprimidas con un método que no soporta (LZMA, PPMd, XZ, Zstandard) y documentos de
 * Office con contraseña. También rechaza el ZIP anidado que no se puede abrir.
 *
 * <p>No busca malware ni extrae nada a disco. Lo que encuentra se informa como «no analizable», con
 * una firma propia ({@code PRISMA.*}). No mira dentro de otros contenedores (7z, RAR, tar, PDF).
 */
final class UnscannableContentInspector {

  private static final Logger log = LoggerFactory.getLogger(UnscannableContentInspector.class);

  private static final byte[] ZIP_MAGIC = {0x50, 0x4B, 0x03, 0x04};
  private static final byte[] OLE2_MAGIC = {
    (byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1
  };
  private static final byte[] CENTRAL_HEADER_MAGIC = {0x50, 0x4B, 0x01, 0x02};
  private static final byte[] END_OF_DIRECTORY_MAGIC = {0x50, 0x4B, 0x05, 0x06};
  private static final byte[] ZIP64_LOCATOR_MAGIC = {0x50, 0x4B, 0x06, 0x07};
  private static final int LOCAL_HEADER_SIZE = 30;
  private static final int CENTRAL_HEADER_SIZE = 46;
  private static final int END_OF_DIRECTORY_SIZE = 22;
  private static final int ZIP64_LOCATOR_SIZE = 20;
  private static final int ZIP64_EXTRA_ID = 0x0001;
  private static final long ZIP64_MAGIC = 0xFFFFFFFFL;
  // Métodos de compresión que clamd 1.4 abre: sin comprimir, Deflate, Deflate64 y BZip2.
  private static final Set<Integer> SCANNABLE_METHODS = Set.of(0, 8, 9, 12);
  // Método con el que se marca una entrada cifrada con AES (WinZip).
  private static final int AES_METHOD = 99;

  // Topes propios, parecidos a los de clamd: sin ellos un ZIP armado a propósito agota la memoria.
  static final int MAX_DEPTH = 16;
  static final int MAX_ENTRIES = 10_000;
  // Suma de lo que se descomprime en memoria: solo los ZIP y documentos de Office anidados.
  static final long MAX_NESTED_BYTES = 210L * 1024 * 1024;

  private static final int BIFF_FILEPASS = 0x2F;
  private static final int BIFF_EOF = 0x0A;
  private static final int MAX_BIFF_RECORDS = 1_000;

  private static final class Budget {
    private int entries = MAX_ENTRIES;
    private long bytes = MAX_NESTED_BYTES;
  }

  private UnscannableContentInspector() {}

  /** Vacío si no hay nada que clamd haya dejado sin abrir, o si el contenido no es un ZIP. */
  static Optional<ScanResult> inspect(byte[] content) {
    if (!startsWith(content, ZIP_MAGIC)) {
      return Optional.empty();
    }
    return inspectZip(content, 1, new Budget());
  }

  private static Optional<ScanResult> inspectZip(byte[] content, int depth, Budget budget) {
    if (depth > MAX_DEPTH) {
      return finding("Limits.ZipDepth");
    }
    if (directoryUsesZip64(content)) {
      return finding("Unreadable.Zip64");
    }
    try (ZipFile zip = new ZipFile(new SeekableInMemoryByteChannel(content))) {
      for (ZipArchiveEntry entry : Collections.list(zip.getEntries())) {
        if (--budget.entries < 0) {
          return finding("Limits.ZipEntries");
        }
        // Una carpeta o un archivo vacío no esconden nada.
        if (entry.getSize() == 0 && entry.getCompressedSize() == 0) {
          continue;
        }
        Optional<ScanResult> found = inspectHeaders(content, entry);
        if (found.isEmpty()) {
          found = inspectData(zip, entry, depth, budget);
        }
        if (found.isPresent()) {
          return found;
        }
      }
      return Optional.empty();
    } catch (IOException | RuntimeException e) {
      log.debug("No se pudo abrir un ZIP de la evidencia: {}", e.getMessage());
      return finding("Unreadable.Zip");
    }
  }

  // Se miran las dos cabeceras: clamd se guía por la local y los descompresores, por el directorio
  // central. Si no coinciden, lo que se analiza puede no ser lo que se extrae.
  private static Optional<ScanResult> inspectHeaders(byte[] content, ZipArchiveEntry entry) {
    int offset = Math.toIntExact(entry.getLocalHeaderOffset());
    if (offset < 0
        || offset > content.length - LOCAL_HEADER_SIZE
        || !Arrays.equals(content, offset, offset + 4, ZIP_MAGIC, 0, 4)) {
      return finding("Unreadable.Zip");
    }
    int extraStart = offset + LOCAL_HEADER_SIZE + uint16(content, offset + 26);
    int extraEnd = extraStart + uint16(content, offset + 28);
    if (extraEnd > content.length) {
      return finding("Unreadable.Zip");
    }
    if (uint32(content, offset + 18) == ZIP64_MAGIC
        || uint32(content, offset + 22) == ZIP64_MAGIC
        || hasZip64Extra(content, extraStart, extraEnd)) {
      return finding("Unreadable.Zip64");
    }
    int localFlags = uint16(content, offset + 6);
    int localMethod = uint16(content, offset + 8);
    int method = entry.getMethod();
    if (entry.getGeneralPurposeBit().usesEncryption()
        || (localFlags & 1) != 0
        || method == AES_METHOD
        || localMethod == AES_METHOD) {
      return finding("Encrypted.Zip");
    }
    if (!SCANNABLE_METHODS.contains(method)) {
      return finding("Unreadable.ZipMethod" + method);
    }
    if (!SCANNABLE_METHODS.contains(localMethod)) {
      return finding("Unreadable.ZipMethod" + localMethod);
    }
    return method == localMethod ? Optional.empty() : finding("Unreadable.ZipHeaders");
  }

  private static boolean directoryUsesZip64(byte[] content) {
    int end = lastIndexOf(content, END_OF_DIRECTORY_MAGIC, content.length - END_OF_DIRECTORY_SIZE);
    if (end < 0) {
      return false;
    }
    if (end >= ZIP64_LOCATOR_SIZE
        && Arrays.equals(content, end - ZIP64_LOCATOR_SIZE, end - 16, ZIP64_LOCATOR_MAGIC, 0, 4)) {
      return true;
    }
    int entries = uint16(content, end + 10);
    long directoryOffset = uint32(content, end + 16);
    if (uint16(content, end + 8) == 0xFFFF
        || entries == 0xFFFF
        || uint32(content, end + 12) == ZIP64_MAGIC
        || directoryOffset == ZIP64_MAGIC) {
      return true;
    }
    long position = directoryOffset;
    for (int i = 0; i < entries && position <= content.length - CENTRAL_HEADER_SIZE; i++) {
      int header = (int) position;
      if (!Arrays.equals(content, header, header + 4, CENTRAL_HEADER_MAGIC, 0, 4)) {
        return false;
      }
      int extraStart = header + CENTRAL_HEADER_SIZE + uint16(content, header + 28);
      int extraEnd = extraStart + uint16(content, header + 30);
      if (uint32(content, header + 20) == ZIP64_MAGIC
          || uint32(content, header + 24) == ZIP64_MAGIC
          || uint32(content, header + 42) == ZIP64_MAGIC
          || hasZip64Extra(content, extraStart, Math.min(extraEnd, content.length))) {
        return true;
      }
      position = (long) extraEnd + uint16(content, header + 32);
    }
    return false;
  }

  private static boolean hasZip64Extra(byte[] content, int start, int end) {
    int position = start;
    while (position <= end - 4) {
      if (uint16(content, position) == ZIP64_EXTRA_ID) {
        return true;
      }
      position += 4 + uint16(content, position + 2);
    }
    return false;
  }

  private static int lastIndexOf(byte[] data, byte[] magic, int from) {
    int lowest = Math.max(0, from - 0xFFFF);
    for (int i = from; i >= lowest; i--) {
      if (Arrays.equals(data, i, i + magic.length, magic, 0, magic.length)) {
        return i;
      }
    }
    return -1;
  }

  private static Optional<ScanResult> inspectData(
      ZipFile zip, ZipArchiveEntry entry, int depth, Budget budget) throws IOException {
    try (InputStream in = zip.getInputStream(entry)) {
      byte[] head = in.readNBytes(OLE2_MAGIC.length);
      boolean nestedZip = startsWith(head, ZIP_MAGIC);
      if (!nestedZip && !startsWith(head, OLE2_MAGIC)) {
        return Optional.empty();
      }
      // Un byte de más alcanza para saber que no entra en lo que queda.
      byte[] rest = in.readNBytes(Math.toIntExact(budget.bytes) - head.length + 1);
      long size = (long) head.length + rest.length;
      if (size > budget.bytes) {
        return finding("Limits.ZipSize");
      }
      budget.bytes -= size;
      byte[] nested = Arrays.copyOf(head, Math.toIntExact(size));
      System.arraycopy(rest, 0, nested, head.length, rest.length);
      if (nestedZip) {
        return inspectZip(nested, depth + 1, budget);
      }
      return isPasswordProtectedOffice(nested) ? finding("Encrypted.Office") : Optional.empty();
    }
  }

  /**
   * Documento de Office con contraseña: OOXML cifrado (parte {@code EncryptedPackage}), .xls con el
   * registro {@code FILEPASS} o .doc con la marca {@code fEncrypted}. Un OLE2 que no se pueda leer
   * como tal queda como lo haya informado clamd. No cubre .ppt.
   */
  private static boolean isPasswordProtectedOffice(byte[] content) {
    try (POIFSFileSystem fs = new POIFSFileSystem(new ByteArrayInputStream(content))) {
      DirectoryNode root = fs.getRoot();
      if (root.hasEntry("EncryptedPackage")) {
        return true;
      }
      for (String workbook : new String[] {"Workbook", "Book"}) {
        if (root.hasEntry(workbook)) {
          try (InputStream in = root.createDocumentInputStream(workbook)) {
            return hasFilePassRecord(in);
          }
        }
      }
      if (root.hasEntry("WordDocument")) {
        try (InputStream in = root.createDocumentInputStream("WordDocument")) {
          // FibBase: los indicadores empiezan en el byte 10; fEncrypted es el bit 8.
          byte[] fib = in.readNBytes(12);
          return fib.length == 12 && (fib[11] & 0x01) != 0;
        }
      }
      return false;
    } catch (IOException | RuntimeException e) {
      log.debug("No se pudo leer un documento OLE2 de la evidencia: {}", e.getMessage());
      return false;
    }
  }

  // FILEPASS va entre los primeros registros del libro, antes del primer EOF.
  private static boolean hasFilePassRecord(InputStream in) throws IOException {
    for (int i = 0; i < MAX_BIFF_RECORDS; i++) {
      byte[] header = in.readNBytes(4);
      if (header.length < 4) {
        return false;
      }
      int type = uint16(header, 0);
      if (type == BIFF_FILEPASS) {
        return true;
      }
      if (type == BIFF_EOF) {
        return false;
      }
      in.skipNBytes(uint16(header, 2));
    }
    return false;
  }

  private static Optional<ScanResult> finding(String name) {
    return Optional.of(ScanResult.notAnalyzable("PRISMA." + name));
  }

  private static int uint16(byte[] data, int offset) {
    return (data[offset] & 0xFF) | (data[offset + 1] & 0xFF) << 8;
  }

  private static long uint32(byte[] data, int offset) {
    return uint16(data, offset) | (long) uint16(data, offset + 2) << 16;
  }

  private static boolean startsWith(byte[] data, byte[] prefix) {
    return data.length >= prefix.length
        && Arrays.equals(data, 0, prefix.length, prefix, 0, prefix.length);
  }
}
