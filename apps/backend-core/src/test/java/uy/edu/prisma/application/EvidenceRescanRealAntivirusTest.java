package uy.edu.prisma.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import uy.edu.prisma.config.ClamAvConfig.ClamAvProperties;
import uy.edu.prisma.config.ObjectStorageConfig.StorageProperties;
import uy.edu.prisma.domain.entity.Evaluation;
import uy.edu.prisma.domain.entity.Evidence;
import uy.edu.prisma.domain.entity.Organization;
import uy.edu.prisma.domain.repository.CatalogControlRepository;
import uy.edu.prisma.domain.repository.EvaluationRepository;
import uy.edu.prisma.domain.repository.EvidenceRepository;
import uy.edu.prisma.infrastructure.AiEvidenceClient;
import uy.edu.prisma.infrastructure.ClamAvClient;

/**
 * Reanálisis contra un clamd real con {@code StreamMaxLength} chico: {@code CLAMAV_OVERSIZE_BYTES}
 * es un tamaño que supera ese límite, así que un archivo de ese tamaño falla siempre.
 */
@EnabledIfEnvironmentVariable(named = "CLAMAV_HOST", matches = ".+")
@EnabledIfEnvironmentVariable(named = "CLAMAV_OVERSIZE_BYTES", matches = "\\d+")
class EvidenceRescanRealAntivirusTest {

  private final EvidenceRepository evidenceRepo = mock(EvidenceRepository.class);
  private final S3Client s3Client = mock(S3Client.class);
  private final Map<String, byte[]> objects = new LinkedHashMap<>();
  private final Map<UUID, Evidence> evidences = new LinkedHashMap<>();

  private Evidence quarantined(String key, byte[] stored) {
    Evidence evidence =
        Evidence.builder()
            .id(UUID.randomUUID())
            .evaluation(
                Evaluation.builder()
                    .id(UUID.randomUUID())
                    .organization(Organization.builder().id(UUID.randomUUID()).build())
                    .build())
            .fileName(key)
            .storageKey(key)
            .scanStatus(Evidence.ScanStatus.QUARANTINED)
            .build();
    if (stored != null) {
      objects.put(key, stored);
    }
    evidences.put(evidence.getId(), evidence);
    when(evidenceRepo.findById(evidence.getId())).thenReturn(Optional.of(evidence));
    return evidence;
  }

  @Test
  void aFileOverTheClamdLimitAndAMissingObjectDoNotBlockTheOthers() {
    ClamAvClient clamAv =
        new ClamAvClient(
            new ClamAvProperties(
                System.getenv("CLAMAV_HOST"),
                Integer.parseInt(System.getenv().getOrDefault("CLAMAV_PORT", "3310")),
                Duration.ofMinutes(2)));
    Evidence tooBig =
        quarantined("grande", new byte[Integer.parseInt(System.getenv("CLAMAV_OVERSIZE_BYTES"))]);
    Evidence missing = quarantined("perdido", null);
    Evidence healthy = quarantined("sano", "hola".getBytes(StandardCharsets.US_ASCII));
    when(evidenceRepo.findByScanStatusOrderByUploadedAtAsc(Evidence.ScanStatus.QUARANTINED))
        .thenAnswer(
            inv ->
                evidences.values().stream()
                    .filter(e -> e.getScanStatus() == Evidence.ScanStatus.QUARANTINED)
                    .toList());
    when(s3Client.getObject(any(GetObjectRequest.class)))
        .thenAnswer(
            inv -> {
              byte[] content = objects.get(inv.<GetObjectRequest>getArgument(0).key());
              if (content == null) {
                throw NoSuchKeyException.builder().message("no existe").build();
              }
              return new ResponseInputStream<>(
                  GetObjectResponse.builder().build(),
                  AbortableInputStream.create(new ByteArrayInputStream(content)));
            });
    EvidenceService service =
        new EvidenceService(
            evidenceRepo,
            mock(EvaluationRepository.class),
            mock(CatalogControlRepository.class),
            s3Client,
            mock(S3Presigner.class),
            new StorageProperties(
                "http://rustfs:9000", "http://localhost:9001", "ak", "sk", "prisma-evidences"),
            mock(CurrentUserService.class),
            mock(AiEvidenceClient.class),
            EvidenceFileValidatorTest.validatorFor(EvidenceFileValidatorTest.DEFAULT_FORMATS),
            clamAv,
            mock(AuditLogService.class),
            mock(EvidenceIndexService.class),
            mock(EvidenceCitationStore.class),
            mock(uy.edu.prisma.domain.repository.EvaluationResponseRepository.class));
    SimpleMeterRegistry registry = new SimpleMeterRegistry();

    new EvidenceRescanScheduler(service, clamAv, new EvidenceScanMetrics(registry, evidenceRepo))
        .rescanQuarantined();

    assertEquals(Evidence.ScanStatus.QUARANTINED, tooBig.getScanStatus());
    assertEquals(Evidence.ScanStatus.QUARANTINED, missing.getScanStatus());
    assertEquals(Evidence.ScanStatus.CLEAN, healthy.getScanStatus());
    assertEquals(
        1,
        registry
            .get("prisma.evidence.rescan.failures")
            .tag("reason", "scan_error")
            .counter()
            .count());
    assertEquals(
        0,
        registry
            .get("prisma.evidence.rescan.failures")
            .tag("reason", "antivirus_unavailable")
            .counter()
            .count());
  }
}
