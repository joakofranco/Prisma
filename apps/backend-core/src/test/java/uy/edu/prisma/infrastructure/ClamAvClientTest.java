package uy.edu.prisma.infrastructure;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipException;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import uy.edu.prisma.config.ClamAvConfig.ClamAvProperties;
import uy.edu.prisma.domain.entity.Evidence;

class ClamAvClientTest {

  private ServerSocket server;
  private Thread serverThread;
  private final AtomicReference<byte[]> received = new AtomicReference<>();
  private final AtomicReference<String> command = new AtomicReference<>();

  @AfterEach
  void tearDown() throws IOException {
    if (server != null) {
      server.close();
    }
  }

  private ClamAvClient startFakeClamd(String reply) throws IOException {
    server = new ServerSocket(0);
    serverThread =
        new Thread(
            () -> {
              try (Socket socket = server.accept()) {
                DataInputStream in = new DataInputStream(socket.getInputStream());
                byte[] cmd = new byte[10];
                in.readFully(cmd);
                command.set(new String(cmd, StandardCharsets.US_ASCII));
                ByteArrayOutputStream body = new ByteArrayOutputStream();
                while (true) {
                  int length = in.readInt();
                  if (length == 0) {
                    break;
                  }
                  byte[] chunk = new byte[length];
                  in.readFully(chunk);
                  body.write(chunk);
                }
                received.set(body.toByteArray());
                socket.getOutputStream().write((reply + "\0").getBytes(StandardCharsets.UTF_8));
              } catch (IOException ignored) {
                received.set(null);
              }
            });
    serverThread.start();
    return new ClamAvClient(
        new ClamAvProperties("localhost", server.getLocalPort(), Duration.ofSeconds(5)));
  }

  @Test
  void aCleanReplyIsReportedAsClean() throws Exception {
    ClamAvClient client = startFakeClamd("stream: OK");

    ClamAvClient.ScanResult result = client.scan("hola".getBytes(StandardCharsets.UTF_8));
    serverThread.join();

    assertEquals(ClamAvClient.Status.CLEAN, result.status());
    assertNull(result.signature());
    assertEquals("zINSTREAM\0", command.get());
    assertArrayEquals("hola".getBytes(StandardCharsets.UTF_8), received.get());
  }

  @Test
  void aFoundReplyReportsTheSignature() throws Exception {
    ClamAvClient client = startFakeClamd("stream: Win.Test.EICAR_HDB-1 FOUND");

    ClamAvClient.ScanResult result = client.scan(new byte[] {1, 2, 3});

    assertEquals(ClamAvClient.Status.INFECTED, result.status());
    assertEquals("Win.Test.EICAR_HDB-1", result.signature());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "MaxScanSize",
        "MaxFileSize",
        "MaxFiles",
        "MaxRecursion",
        "MaxScanTime",
        "EmailHeaderBytes",
        "EmailHeaders",
        "EmailLineFoldCnt",
        "EmailMIMEArguments",
        "EmailMIMEPartsPerMessage"
      })
  void aLimitsAlertMeansTheFileCouldNotBeAnalyzed(String limit) throws Exception {
    ClamAvClient client = startFakeClamd("stream: Heuristics.Limits.Exceeded." + limit + " FOUND");

    ClamAvClient.ScanResult result = client.scan(new byte[] {1});

    assertEquals(ClamAvClient.Status.NOT_ANALYZABLE, result.status());
    assertEquals("Heuristics.Limits.Exceeded." + limit, result.signature());
    assertEquals(limit, result.detail());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "Eicar-Test-Signature",
        "heuristics.encrypted.zip",
        "Heuristics.Broken.Executable",
        "Heuristics.Limits.Exceeded.MaxScanSize.UNOFFICIAL",
        "Win.Trojan.Heuristics.Limits.Exceeded.MaxScanSize",
        "Heuristics.Limits.ExceededX.MaxScanSize",
        "Heuristics.Limits.Exceeded.Max-Dropper",
        "heuristics.limits.exceeded.maxscansize",
        "Win.Test.Limits.Exceeded-1"
      })
  void anyOtherSignatureIsStillAnInfection(String signature) {
    ClamAvClient.ScanResult result = ClamAvClient.parse("stream: " + signature + " FOUND");

    assertEquals(ClamAvClient.Status.INFECTED, result.status());
    assertEquals(signature, result.signature());
  }

  @ParameterizedTest
  @ValueSource(strings = {"Zip", "7Zip", "RAR", "PDF"})
  void anEncryptedContentAlertMeansTheFileCouldNotBeAnalyzed(String format) throws Exception {
    ClamAvClient client = startFakeClamd("stream: Heuristics.Encrypted." + format + " FOUND");

    ClamAvClient.ScanResult result = client.scan("x".getBytes(StandardCharsets.UTF_8));
    serverThread.join();

    assertEquals(ClamAvClient.Status.NOT_ANALYZABLE, result.status());
    assertEquals(format, result.detail());
    assertEquals(Evidence.NotAnalyzableCause.ENCRYPTED, result.cause());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "Heuristics.Encrypted.PDF.UNOFFICIAL",
        "Win.Trojan.Heuristics.Encrypted.Zip",
        "Heuristics.EncryptedX.Zip",
        "Heuristics.Encrypted.Zip-Dropper"
      })
  void aSignatureThatOnlyLooksLikeTheEncryptedAlertIsAnInfection(String signature)
      throws Exception {
    ClamAvClient client = startFakeClamd("stream: " + signature + " FOUND");

    ClamAvClient.ScanResult result = client.scan("x".getBytes(StandardCharsets.UTF_8));
    serverThread.join();

    assertEquals(ClamAvClient.Status.INFECTED, result.status());
  }

  @Test
  void eachNotAnalyzableSignatureHasItsCause() {
    assertEquals(
        Evidence.NotAnalyzableCause.LIMITS,
        ClamAvClient.ScanResult.notAnalyzable("Heuristics.Limits.Exceeded.MaxFiles").cause());
    assertEquals(
        Evidence.NotAnalyzableCause.LIMITS,
        ClamAvClient.ScanResult.notAnalyzable("PRISMA.Limits.ZipDepth").cause());
    assertEquals(
        Evidence.NotAnalyzableCause.ENCRYPTED,
        ClamAvClient.ScanResult.notAnalyzable("PRISMA.Encrypted.Office").cause());
    assertEquals(
        Evidence.NotAnalyzableCause.UNREADABLE,
        ClamAvClient.ScanResult.notAnalyzable("PRISMA.Unreadable.ZipMethod14").cause());
  }

  @Test
  void contentLargerThanOneChunkIsSentIntact() throws Exception {
    byte[] big = new byte[200_000];
    for (int i = 0; i < big.length; i++) {
      big[i] = (byte) (i % 251);
    }
    ClamAvClient client = startFakeClamd("stream: OK");

    client.scan(big);
    serverThread.join();

    assertArrayEquals(big, received.get());
  }

  @Test
  void anErrorReplyIsReportedAsError() throws Exception {
    ClamAvClient client = startFakeClamd("INSTREAM size limit exceeded. ERROR");

    ClamAvClient.ScanResult result = client.scan(new byte[] {1});

    assertEquals(ClamAvClient.Status.ERROR, result.status());
    assertTrue(result.detail().contains("size limit"));
  }

  @Test
  void aServerThatIsNotListeningIsReportedAsError() throws Exception {
    int closedPort;
    try (ServerSocket probe = new ServerSocket(0)) {
      closedPort = probe.getLocalPort();
    }
    ClamAvClient client =
        new ClamAvClient(new ClamAvProperties("localhost", closedPort, Duration.ofSeconds(1)));

    ClamAvClient.ScanResult result = client.scan(new byte[] {1});

    assertEquals(ClamAvClient.Status.ERROR, result.status());
  }

  private ClamAvClient startFakePingClamd(String reply) throws IOException {
    server = new ServerSocket(0);
    serverThread =
        new Thread(
            () -> {
              try (Socket socket = server.accept()) {
                byte[] cmd = new byte[6];
                new DataInputStream(socket.getInputStream()).readFully(cmd);
                command.set(new String(cmd, StandardCharsets.US_ASCII));
                socket.getOutputStream().write((reply + "\0").getBytes(StandardCharsets.UTF_8));
              } catch (IOException ignored) {
                command.set(null);
              }
            });
    serverThread.start();
    return new ClamAvClient(
        new ClamAvProperties("localhost", server.getLocalPort(), Duration.ofSeconds(5)));
  }

  @Test
  void aPongMeansTheAntivirusIsAlive() throws Exception {
    assertTrue(startFakePingClamd("PONG").isAlive());
    serverThread.join();

    assertEquals("zPING\0", command.get());
  }

  @Test
  void anyOtherReplyToPingMeansItIsNotAlive() throws Exception {
    assertFalse(startFakePingClamd("UNKNOWN COMMAND").isAlive());
  }

  @Test
  void aServerThatIsNotListeningIsNotAlive() throws Exception {
    int closedPort;
    try (ServerSocket probe = new ServerSocket(0)) {
      closedPort = probe.getLocalPort();
    }

    assertFalse(
        new ClamAvClient(new ClamAvProperties("localhost", closedPort, Duration.ofSeconds(1)))
            .isAlive());
  }

  @Test
  void aLimitsAlertForTheSampleMeansTheAlertIsActive() throws Exception {
    ClamAvClient client =
        startFakeClamd("stream: Heuristics.Limits.Exceeded.EmailMIMEArguments FOUND");

    ClamAvClient.AlertCheck check = client.checkLimitsAlert();
    serverThread.join();

    assertEquals(ClamAvClient.AlertState.ACTIVE, check.state());
    assertEquals("zINSTREAM\0", command.get());
    assertTrue(received.get().length < 16 * 1024);
  }

  @Test
  void aCleanReplyToTheSampleMeansTheAlertIsMissing() throws Exception {
    assertEquals(
        ClamAvClient.AlertState.MISSING, startFakeClamd("stream: OK").checkLimitsAlert().state());
  }

  // Que no se pueda analizar por otro motivo no dice nada sobre la alerta de límites.
  @Test
  void anEncryptedAlertForTheLimitsSampleIsInconclusive() throws Exception {
    ClamAvClient.AlertCheck check =
        startFakeClamd("stream: Heuristics.Encrypted.Zip FOUND").checkLimitsAlert();

    assertEquals(ClamAvClient.AlertState.UNKNOWN, check.state());
    assertTrue(check.detail().contains("Heuristics.Encrypted.Zip"));
  }

  @Test
  void anEncryptedAlertForTheEncryptedSampleMeansTheAlertIsActive() throws Exception {
    ClamAvClient client = startFakeClamd("stream: Heuristics.Encrypted.Zip FOUND");

    ClamAvClient.AlertCheck check = client.checkEncryptedAlert();
    serverThread.join();

    assertEquals(ClamAvClient.AlertState.ACTIVE, check.state());
    assertEquals("zINSTREAM\0", command.get());
    assertTrue(received.get().length < 1024);
  }

  @Test
  void aCleanReplyToTheEncryptedSampleMeansTheAlertIsMissing() throws Exception {
    assertEquals(
        ClamAvClient.AlertState.MISSING,
        startFakeClamd("stream: OK").checkEncryptedAlert().state());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "stream: Heuristics.Limits.Exceeded.MaxFiles FOUND",
        "stream: Win.Test.Other-1 FOUND",
        "INSTREAM size limit exceeded. ERROR",
        ""
      })
  void anyOtherReplyToTheEncryptedSampleIsInconclusive(String reply) throws Exception {
    ClamAvClient.AlertCheck check = startFakeClamd(reply).checkEncryptedAlert();

    assertEquals(ClamAvClient.AlertState.UNKNOWN, check.state());
    assertNotNull(check.detail());
  }

  @Test
  void theEncryptedSampleIsAZipWithItsOnlyEntryMarkedAsEncrypted() throws Exception {
    byte[] sample = ClamAvClient.encryptedAlertSample();

    // Cabecera local y directorio central, con el bit 0 de los indicadores.
    assertEquals(1, sample[6] & 1);
    int central = indexOfCentralDirectory(sample);
    assertEquals(1, sample[central + 8] & 1);
    try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(sample))) {
      assertThrows(ZipException.class, zip::getNextEntry);
    }
    assertFalse(Arrays.equals(sample, ClamAvClient.encryptedAlertSample()));
  }

  private static int indexOfCentralDirectory(byte[] zip) {
    for (int i = 0; i + 3 < zip.length; i++) {
      if (zip[i] == 'P' && zip[i + 1] == 'K' && zip[i + 2] == 1 && zip[i + 3] == 2) {
        return i;
      }
    }
    throw new AssertionError("sin directorio central");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "stream: Win.Test.Other-1 FOUND",
        "INSTREAM size limit exceeded. ERROR",
        "UNKNOWN COMMAND",
        ""
      })
  void anyOtherReplyToTheSampleIsInconclusive(String reply) throws Exception {
    ClamAvClient.AlertCheck check = startFakeClamd(reply).checkLimitsAlert();

    assertEquals(ClamAvClient.AlertState.UNKNOWN, check.state());
    assertNotNull(check.detail());
  }

  @Test
  void theAlertCannotBeCheckedWithoutAnAntivirus() throws Exception {
    int closedPort;
    try (ServerSocket probe = new ServerSocket(0)) {
      closedPort = probe.getLocalPort();
    }

    assertEquals(
        ClamAvClient.AlertState.UNKNOWN,
        new ClamAvClient(new ClamAvProperties("localhost", closedPort, Duration.ofSeconds(1)))
            .checkLimitsAlert()
            .state());
  }

  @Test
  void theAlertCannotBeCheckedIfTheAntivirusDoesNotAnswer() throws Exception {
    // Acepta la conexión (queda en la cola) pero nunca contesta.
    server = new ServerSocket(0);

    assertEquals(
        ClamAvClient.AlertState.UNKNOWN,
        new ClamAvClient(
                new ClamAvProperties("localhost", server.getLocalPort(), Duration.ofMillis(300)))
            .checkLimitsAlert()
            .state());
  }

  @Test
  void eachSampleIsDifferentSoTheAntivirusCannotAnswerFromItsCache() {
    assertFalse(Arrays.equals(ClamAvClient.limitsAlertSample(), ClamAvClient.limitsAlertSample()));
  }

  @Test
  void anEmptyReplyIsReportedAsError() {
    assertEquals(ClamAvClient.Status.ERROR, ClamAvClient.parse("").status());
  }
}
