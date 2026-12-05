package uy.edu.prisma.application;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import uy.edu.prisma.infrastructure.ClamAvClient;
import uy.edu.prisma.infrastructure.ClamAvClient.LimitsAlert;
import uy.edu.prisma.infrastructure.ClamAvClient.LimitsAlertCheck;

class AntivirusLimitsAlertCheckTest {

  private final ClamAvClient clamAv = mock(ClamAvClient.class);
  private final EvidenceScanMetrics metrics = mock(EvidenceScanMetrics.class);
  private final Clock clock = mock(Clock.class);
  private final Instant start = Instant.parse("2026-12-05T12:00:00Z");
  private AntivirusLimitsAlertCheck check;

  @BeforeEach
  void setUp() {
    check = new AntivirusLimitsAlertCheck(clamAv, metrics, clock);
    when(clamAv.isAlive()).thenReturn(true);
    at(Duration.ZERO);
  }

  private void at(Duration sinceStart) {
    when(clock.instant()).thenReturn(start.plus(sinceStart));
  }

  private void clamdSays(LimitsAlert state) {
    when(clamAv.checkLimitsAlert()).thenReturn(new LimitsAlertCheck(state, "detalle"));
  }

  @Test
  void anActiveAlertIsNotSampledAgainUntilTheRecheckTime() {
    clamdSays(LimitsAlert.ACTIVE);
    check.check();
    at(AntivirusLimitsAlertCheck.ACTIVE_RECHECK.minusSeconds(1));
    check.check();

    verify(clamAv, times(1)).checkLimitsAlert();

    at(AntivirusLimitsAlertCheck.ACTIVE_RECHECK);
    check.check();

    verify(clamAv, times(2)).checkLimitsAlert();
  }

  @Test
  void anAntivirusThatStopsAnsweringIsNoLongerReportedAsActive() {
    clamdSays(LimitsAlert.ACTIVE);
    check.check();
    when(clamAv.isAlive()).thenReturn(false);
    clamdSays(LimitsAlert.UNKNOWN);
    at(Duration.ofMinutes(1));
    check.check();

    verify(metrics).recordLimitsAlert(LimitsAlert.UNKNOWN);

    // Al volver, recreado sin la alerta, se detecta en la pasada siguiente.
    when(clamAv.isAlive()).thenReturn(true);
    clamdSays(LimitsAlert.MISSING);
    at(Duration.ofMinutes(2));
    check.check();

    verify(metrics).recordLimitsAlert(LimitsAlert.MISSING);
  }

  @Test
  void aMissingAlertIsSampledOnEveryRunUntilItIsFixed() {
    clamdSays(LimitsAlert.MISSING);
    check.check();
    at(Duration.ofMinutes(1));
    check.check();
    clamdSays(LimitsAlert.ACTIVE);
    at(Duration.ofMinutes(2));
    check.check();

    verify(clamAv, times(3)).checkLimitsAlert();
    verify(clamAv, never()).isAlive();
    verify(metrics, times(2)).recordLimitsAlert(LimitsAlert.MISSING);
    verify(metrics).recordLimitsAlert(LimitsAlert.ACTIVE);
  }
}
