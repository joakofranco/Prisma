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
