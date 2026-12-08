package uy.edu.prisma.application;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.DoubleSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import uy.edu.prisma.domain.entity.Evidence;
import uy.edu.prisma.domain.entity.Evidence.ScanStatus;
import uy.edu.prisma.domain.repository.EvidenceRepository;
import uy.edu.prisma.infrastructure.ClamAvClient.AlertState;

/**
 * Métricas del antivirus de evidencias, expuestas por /actuator/prometheus. Los indicadores de la
 * cuarentena se leen de la base, así que valen lo mismo en todas las réplicas.
 *
 * <p>Nombres (Prometheus): {@code prisma_evidence_quarantined}, {@code
 * prisma_evidence_quarantine_not_analyzable} (de las anteriores, las que el antivirus no puede
 * revisar enteras: límites, contenido cifrado o comprimido que no se abre), {@code
 * prisma_evidence_quarantine_oldest_age_seconds}, {@code
 * prisma_evidence_rescan_failures_total{reason}}, {@code
 * prisma_evidence_antivirus_limits_alert{state}} y {@code
 * prisma_evidence_antivirus_encrypted_alert{state}} (en las dos vale 1 el estado de la última
 * comprobación de {@link AntivirusLimitsAlertCheck} y {@link AntivirusEncryptedAlertCheck} en esta
 * réplica; antes de la primera, {@code unknown}).
 */
@Component
public class EvidenceScanMetrics {

  private static final Logger log = LoggerFactory.getLogger(EvidenceScanMetrics.class);

  public enum Reason {
    SCAN_ERROR,
    /** Todo lo no analizable, no solo los límites; el nombre se conserva por la métrica. */
    LIMITS_EXCEEDED,
    ANTIVIRUS_UNAVAILABLE,
    MISSING_OBJECT,
    OTHER
  }

  private final Map<Reason, Counter> failures = new EnumMap<>(Reason.class);
  private volatile AlertState limitsAlert = AlertState.UNKNOWN;
  private volatile AlertState encryptedAlert = AlertState.UNKNOWN;

  public EvidenceScanMetrics(MeterRegistry registry, EvidenceRepository repo) {
    Gauge.builder(
            "prisma.evidence.quarantined",
            () -> read(() -> repo.countByScanStatus(ScanStatus.QUARANTINED)))
        .description("Evidencias en cuarentena, a la espera del antivirus")
        .register(registry);
    Gauge.builder(
            "prisma.evidence.quarantine.not.analyzable",
            () ->
                read(
                    () ->
                        repo.countByScanStatusAndIndexErrorStartingWith(
                            ScanStatus.QUARANTINED, Evidence.NOT_ANALYZABLE_REASON)))
        .description("Evidencias en cuarentena que el antivirus no puede revisar enteras")
        .register(registry);
    Gauge.builder("prisma.evidence.quarantine.oldest.age", () -> read(() -> oldestAge(repo)))
        .description("Antigüedad de la evidencia más vieja en cuarentena")
        .baseUnit("seconds")
        .register(registry);
    for (Reason reason : Reason.values()) {
      failures.put(
          reason,
          Counter.builder("prisma.evidence.rescan.failures")
              .description("Reanálisis de evidencias en cuarentena que no se pudieron completar")
              .tag("reason", reason.name().toLowerCase(Locale.ROOT))
              .register(registry));
    }
    for (AlertState state : AlertState.values()) {
      Gauge.builder("prisma.evidence.antivirus.limits.alert", () -> limitsAlert == state ? 1 : 0)
          .description("Estado de la alerta de límites de clamd: 1 en el estado actual")
          .tag("state", state.name().toLowerCase(Locale.ROOT))
          .register(registry);
      Gauge.builder(
              "prisma.evidence.antivirus.encrypted.alert", () -> encryptedAlert == state ? 1 : 0)
          .description("Estado de la alerta de contenido cifrado de clamd: 1 en el estado actual")
          .tag("state", state.name().toLowerCase(Locale.ROOT))
          .register(registry);
    }
  }

  public void recordFailure(Reason reason) {
    failures.get(reason).increment();
  }

  public void recordLimitsAlert(AlertState state) {
    limitsAlert = state;
  }

  public void recordEncryptedAlert(AlertState state) {
    encryptedAlert = state;
  }

  private static double oldestAge(EvidenceRepository repo) {
    return repo.findFirstByScanStatusOrderByUploadedAtAsc(ScanStatus.QUARANTINED)
        .map(e -> (double) Duration.between(e.getUploadedAt(), OffsetDateTime.now()).toSeconds())
        .orElse(0d);
  }

  private static double read(DoubleSupplier query) {
    try {
      return query.getAsDouble();
    } catch (RuntimeException e) {
      log.debug("No se pudo medir la cuarentena de evidencias: {}", e.getMessage());
      return Double.NaN;
    }
  }
}
