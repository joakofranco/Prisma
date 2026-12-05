package uy.edu.prisma.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.OffsetDateTime;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import uy.edu.prisma.domain.entity.Evidence;
import uy.edu.prisma.domain.repository.EvidenceRepository;
import uy.edu.prisma.infrastructure.ClamAvClient.AlertState;

class EvidenceScanMetricsTest {

  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final EvidenceRepository repo = mock(EvidenceRepository.class);

  private double gauge(String name) {
    return registry.get(name).gauge().value();
  }

  @Test
  void theGaugesDescribeTheQuarantine() {
    when(repo.countByScanStatus(Evidence.ScanStatus.QUARANTINED)).thenReturn(2L);
    when(repo.findFirstByScanStatusOrderByUploadedAtAsc(Evidence.ScanStatus.QUARANTINED))
        .thenReturn(
            Optional.of(Evidence.builder().uploadedAt(OffsetDateTime.now().minusHours(2)).build()));

    when(repo.countByScanStatusAndIndexErrorStartingWith(
            Evidence.ScanStatus.QUARANTINED, Evidence.NOT_ANALYZABLE_REASON))
        .thenReturn(1L);

    new EvidenceScanMetrics(registry, repo);

    assertEquals(2, gauge("prisma.evidence.quarantined"));
    assertEquals(1, gauge("prisma.evidence.quarantine.not.analyzable"));
    assertTrue(gauge("prisma.evidence.quarantine.oldest.age") >= 7200);
  }

  @Test
  void theLimitsAlertStateStartsUnknownAndOnlyOneStateIsSet() {
    EvidenceScanMetrics metrics = new EvidenceScanMetrics(registry, repo);

    assertEquals(1, limitsAlert("unknown"));
    assertEquals(0, limitsAlert("active"));
    assertEquals(0, limitsAlert("missing"));

    metrics.recordLimitsAlert(AlertState.MISSING);

    assertEquals(0, limitsAlert("unknown"));
    assertEquals(0, limitsAlert("active"));
    assertEquals(1, limitsAlert("missing"));
    assertEquals(1, encryptedAlert("unknown"));
  }

  @Test
  void theEncryptedAlertHasItsOwnState() {
    EvidenceScanMetrics metrics = new EvidenceScanMetrics(registry, repo);

    assertEquals(1, encryptedAlert("unknown"));

    metrics.recordEncryptedAlert(AlertState.ACTIVE);

    assertEquals(0, encryptedAlert("unknown"));
    assertEquals(1, encryptedAlert("active"));
    assertEquals(0, encryptedAlert("missing"));
    assertEquals(1, limitsAlert("unknown"));
  }

  private double limitsAlert(String state) {
    return alert("prisma.evidence.antivirus.limits.alert", state);
  }

  private double encryptedAlert(String state) {
    return alert("prisma.evidence.antivirus.encrypted.alert", state);
  }

  private double alert(String name, String state) {
    return registry.get(name).tag("state", state).gauge().value();
  }

  @Test
  void anEmptyQuarantineHasNoAge() {
    when(repo.findFirstByScanStatusOrderByUploadedAtAsc(Evidence.ScanStatus.QUARANTINED))
        .thenReturn(Optional.empty());

    new EvidenceScanMetrics(registry, repo);

    assertEquals(0, gauge("prisma.evidence.quarantine.oldest.age"));
  }

  @Test
  void aDatabaseFailureDoesNotBreakTheScrape() {
    when(repo.countByScanStatus(Evidence.ScanStatus.QUARANTINED))
        .thenThrow(new IllegalStateException("base caída"));

    new EvidenceScanMetrics(registry, repo);

    assertTrue(Double.isNaN(gauge("prisma.evidence.quarantined")));
  }
}
