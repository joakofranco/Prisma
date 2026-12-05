package uy.edu.prisma.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import uy.edu.prisma.config.ClamAvConfig.ClamAvProperties;
import uy.edu.prisma.config.ObjectStorageConfig.StorageProperties;
import uy.edu.prisma.domain.entity.Evaluation;
import uy.edu.prisma.domain.entity.Evidence;
import uy.edu.prisma.domain.entity.Organization;
import uy.edu.prisma.domain.exception.MalwareDetectedException;
import uy.edu.prisma.domain.repository.CatalogControlRepository;
import uy.edu.prisma.domain.repository.EvaluationRepository;
import uy.edu.prisma.domain.repository.EvidenceRepository;
import uy.edu.prisma.infrastructure.AiEvidenceClient;
import uy.edu.prisma.infrastructure.ClamAvClient;
import uy.edu.prisma.web.dto.Dto.UploadEvidenceResponseDto;

/**
 * Subida y reanálisis contra un clamd real con límites chicos y la misma relación entre ellos que
 * en docker-compose.yml: {@code StreamMaxLength=10M}, {@code MaxScanSize=4M}, {@code
 * MaxFileSize=5M}, {@code MaxFiles=20}, {@code MaxRecursion=5} y {@code AlertExceedsMax=yes}. Se
 * activa con {@code CLAMAV_HOST} y {@code CLAMAV_SMALL_LIMITS=true}.
 */
@EnabledIfEnvironmentVariable(named = "CLAMAV_HOST", matches = ".+")
@EnabledIfEnvironmentVariable(named = "CLAMAV_SMALL_LIMITS", matches = "true")
class EvidenceAntivirusLimitsRealTest {

  private static final String EICAR =
      "X5O!P%@AP[4\\PZX54(P^)7CC)7}$EICAR-STANDARD-ANTIVIRUS-TEST-FILE!$H+H*";
  private static final int MB = 1024 * 1024;

  private final EvidenceRepository evidenceRepo = mock(EvidenceRepository.class);
  private final EvaluationRepository evaluationRepo = mock(EvaluationRepository.class);
  private final S3Client s3Client = mock(S3Client.class);
  private final AuditLogService auditLog = mock(AuditLogService.class);
  private final CurrentUserService currentUser = mock(CurrentUserService.class);
  private final Map<String, byte[]> objects = new LinkedHashMap<>();
  private final Map<UUID, Evidence> evidences = new LinkedHashMap<>();
  private Evaluation eval;

  private final ClamAvClient clamAv =
      new ClamAvClient(
          new ClamAvProperties(
              System.getenv("CLAMAV_HOST"),
              Integer.parseInt(System.getenv().getOrDefault("CLAMAV_PORT", "3310")),
              Duration.ofMinutes(2)));

  @BeforeEach
  void setUp() {
    when(currentUser.hasAllOrganizationsAccess()).thenReturn(true);
    eval =
        Evaluation.builder()
            .id(UUID.randomUUID())
            .name("E")
            .organization(Organization.builder().id(UUID.randomUUID()).build())
            .catalogVersion("5.0")
            .status(Evaluation.Status.IN_PROGRESS)
            .build();
    when(evaluationRepo.findById(eval.getId())).thenReturn(Optional.of(eval));
  }

  private static byte[] zip(Map<String, byte[]> entries) throws IOException {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
      for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
        zip.putNextEntry(new ZipEntry(entry.getKey()));
        zip.write(entry.getValue());
        zip.closeEntry();
      }
    }
    return bytes.toByteArray();
  }

  private static byte[] filler(int seed, int size) {
    byte[] content = new byte[size];
    Arrays.fill(content, (byte) seed);
    return content;
  }

  private static byte[] eicar() {
    return EICAR.getBytes(StandardCharsets.US_ASCII);
  }

  private static byte[] overScanSize() throws IOException {
    Map<String, byte[]> entries = new LinkedHashMap<>();
    for (int i = 1; i <= 4; i++) {
      entries.put("relleno" + i + ".bin", filler(i, 3 * MB / 2));
    }
    entries.put("eicar.txt", eicar());
    return zip(entries);
  }

  private static byte[] oneEntryOverFileSize() throws IOException {
    return zip(Map.of("grande.bin", filler(7, 6 * MB)));
  }

  private static byte[] tooManyFiles() throws IOException {
    Map<String, byte[]> entries = new LinkedHashMap<>();
    for (int i = 0; i < 60; i++) {
      entries.put("archivo" + i + ".txt", ("archivo " + i).getBytes(StandardCharsets.US_ASCII));
    }
    entries.put("eicar.txt", eicar());
    return zip(entries);
  }

  private static byte[] tooDeep() throws IOException {
    byte[] content = eicar();
    String name = "eicar.txt";
    for (int level = 0; level < 12; level++) {
      content = zip(Map.of(name, content));
      name = "nivel" + level + ".zip";
    }
    return content;
  }

  private void assertNotAnalyzable(String limit, byte[] content) {
    // Dos veces: la caché de clamd no puede convertir en «limpio» lo que no revisó entero.
    for (int attempt = 0; attempt < 2; attempt++) {
      ClamAvClient.ScanResult result = clamAv.scan(content);
      assertEquals(ClamAvClient.Status.NOT_ANALYZABLE, result.status(), result.toString());
      assertEquals(limit, result.detail());
    }
  }

  @Test
  void everyWayOfExceedingALimitIsReportedAsNotAnalyzable() throws Exception {
    assertNotAnalyzable("MaxScanSize", overScanSize());
    assertNotAnalyzable("MaxScanSize", oneEntryOverFileSize());
    assertNotAnalyzable("MaxFileSize", filler(3, 6 * MB));
    assertNotAnalyzable("MaxFiles", tooManyFiles());
    assertNotAnalyzable("MaxRecursion", tooDeep());
  }

  @Test
  void aRealDetectionIsStillAnInfectionAndACleanFileIsClean() throws Exception {
    Map<String, byte[]> detectedFirst = new LinkedHashMap<>();
    detectedFirst.put("eicar.txt", eicar());
    detectedFirst.put("grande.bin", filler(9, 6 * MB));

    assertEquals(ClamAvClient.Status.INFECTED, clamAv.scan(eicar()).status());
    assertEquals(ClamAvClient.Status.INFECTED, clamAv.scan(zip(detectedFirst)).status());
    assertEquals(
        ClamAvClient.Status.CLEAN,
        clamAv.scan(zip(Map.of("a.txt", "hola".getBytes(StandardCharsets.US_ASCII)))).status());
  }

  private EvidenceService service() {
    when(evidenceRepo.save(any(Evidence.class)))
        .thenAnswer(
            inv -> {
              Evidence e = inv.getArgument(0);
              e.setId(UUID.randomUUID());
              evidences.put(e.getId(), e);
              when(evidenceRepo.findById(e.getId())).thenReturn(Optional.of(e));
              return e;
            });
    when(evidenceRepo.findByScanStatusOrderByUploadedAtAsc(Evidence.ScanStatus.QUARANTINED))
        .thenAnswer(
            inv ->
                evidences.values().stream()
                    .filter(e -> e.getScanStatus() == Evidence.ScanStatus.QUARANTINED)
                    .toList());
    when(s3Client.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
        .thenAnswer(
            inv -> {
              objects.put(
                  inv.<PutObjectRequest>getArgument(0).key(),
                  inv.<RequestBody>getArgument(1)
                      .contentStreamProvider()
                      .newStream()
                      .readAllBytes());
              return null;
            });
    when(s3Client.getObject(any(GetObjectRequest.class)))
        .thenAnswer(
            inv ->
                new ResponseInputStream<>(
                    GetObjectResponse.builder().build(),
                    AbortableInputStream.create(
                        new ByteArrayInputStream(
                            objects.get(inv.<GetObjectRequest>getArgument(0).key())))));
    return new EvidenceService(
        evidenceRepo,
        evaluationRepo,
        mock(CatalogControlRepository.class),
        s3Client,
        mock(S3Presigner.class),
        new StorageProperties(
            "http://rustfs:9000", "http://localhost:9001", "ak", "sk", "prisma-evidences"),
        currentUser,
        mock(AiEvidenceClient.class),
        EvidenceFileValidatorTest.validatorFor(EvidenceFileValidatorTest.DEFAULT_FORMATS),
        clamAv,
        auditLog,
        mock(EvidenceIndexService.class),
        mock(EvidenceCitationStore.class),
        mock(uy.edu.prisma.domain.repository.EvaluationResponseRepository.class));
  }

  private static MockMultipartFile upload(String name, byte[] content) {
    return new MockMultipartFile("file", name, "application/zip", content);
  }

  @Test
  void aFileOverTheLimitsStaysQuarantinedThroughUploadAndRescan() throws Exception {
    EvidenceService service = service();

    UploadEvidenceResponseDto result =
        service.upload(eval.getId(), null, null, upload("grande.zip", oneEntryOverFileSize()));

    assertEquals("QUARANTINED", result.scanStatus());
    assertTrue(result.notAnalyzable());
    Evidence tooBig = evidences.get(result.id());
    // Un archivo sano que quedó en cuarentena después: no lo tiene que trabar el anterior.
    Evidence healthy =
        Evidence.builder()
            .id(UUID.randomUUID())
            .evaluation(eval)
            .fileName("sano.zip")
            .storageKey("sano")
            .scanStatus(Evidence.ScanStatus.QUARANTINED)
            .build();
    objects.put("sano", zip(Map.of("a.txt", "hola".getBytes(StandardCharsets.US_ASCII))));
    evidences.put(healthy.getId(), healthy);
    when(evidenceRepo.findById(healthy.getId())).thenReturn(Optional.of(healthy));
    SimpleMeterRegistry registry = new SimpleMeterRegistry();

    new EvidenceRescanScheduler(service, clamAv, new EvidenceScanMetrics(registry, evidenceRepo))
        .rescanQuarantined();

    assertEquals(Evidence.ScanStatus.QUARANTINED, tooBig.getScanStatus());
    assertTrue(tooBig.isNotAnalyzable());
    assertEquals(Evidence.ScanStatus.CLEAN, healthy.getScanStatus());
    assertEquals(
        1,
        registry
            .get("prisma.evidence.rescan.failures")
            .tag("reason", "limits_exceeded")
            .counter()
            .count());
    verify(s3Client, never()).deleteObject(any(DeleteObjectRequest.class));
  }

  @Test
  void aQuarantinedFileOverTheLimitsIsNotDeletedButAQuarantinedEicarIs() throws Exception {
    EvidenceService service = service();
    UUID overLimits =
        service.upload(eval.getId(), null, null, upload("anidado.zip", tooDeep())).id();
    assertThrows(
        MalwareDetectedException.class,
        () ->
            service.upload(
                eval.getId(), null, null, upload("virus.zip", zip(Map.of("e.txt", eicar())))));
    ArgumentCaptor<PutObjectRequest> stored = ArgumentCaptor.forClass(PutObjectRequest.class);
    verify(s3Client, times(1)).putObject(stored.capture(), any(RequestBody.class));
    Evidence infected =
        Evidence.builder()
            .id(UUID.randomUUID())
            .evaluation(eval)
            .fileName("virus.zip")
            .storageKey("virus")
            .scanStatus(Evidence.ScanStatus.QUARANTINED)
            .build();
    objects.put("virus", zip(Map.of("e.txt", eicar())));
    when(evidenceRepo.findById(infected.getId())).thenReturn(Optional.of(infected));

    assertEquals(ClamAvClient.Status.NOT_ANALYZABLE, service.rescanQuarantined(overLimits));
    verify(s3Client, never()).deleteObject(any(DeleteObjectRequest.class));
    assertEquals(ClamAvClient.Status.INFECTED, service.rescanQuarantined(infected.getId()));

    assertEquals(Evidence.ScanStatus.QUARANTINED, evidences.get(overLimits).getScanStatus());
    assertEquals(Evidence.ScanStatus.INFECTED, infected.getScanStatus());
    ArgumentCaptor<DeleteObjectRequest> deleted =
        ArgumentCaptor.forClass(DeleteObjectRequest.class);
    verify(s3Client, times(1)).deleteObject(deleted.capture());
    assertEquals("virus", deleted.getValue().key());
  }
}
