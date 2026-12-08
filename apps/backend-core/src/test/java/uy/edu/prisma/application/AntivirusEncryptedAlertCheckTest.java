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
import uy.edu.prisma.infrastructure.ClamAvClient.AlertCheck;
import uy.edu.prisma.infrastructure.ClamAvClient.AlertState;

class AntivirusEncryptedAlertCheckTest {

  private final ClamAvClient clamAv = mock(ClamAvClient.class);
  private final EvidenceScanMetrics metrics = mock(EvidenceScanMetrics.class);
  private final Clock clock = mock(Clock.class);
  private final Instant start = Instant.parse("2026-12-05T12:00:00Z");
  private AntivirusEncryptedAlertCheck check;

  @BeforeEach
  void setUp() {
    check = new AntivirusEncryptedAlertCheck(clamAv, metrics, clock);
    when(clamAv.isAlive()).thenReturn(true);
    at(Duration.ZERO);
  }

  private void at(Duration sinceStart) {
    when(clock.instant()).thenReturn(start.plus(sinceStart));
  }

  private void clamdSays(AlertState state) {
    when(clamAv.checkEncryptedAlert()).thenReturn(new AlertCheck(state, "detalle"));
  }

  @Test
  void itSamplesTheEncryptedAlertAndPublishesItsOwnMetric() {
    clamdSays(AlertState.MISSING);
    check.check();

    verify(metrics).recordEncryptedAlert(AlertState.MISSING);
    verify(metrics, never()).recordLimitsAlert(AlertState.MISSING);
    verify(clamAv, never()).checkLimitsAlert();
  }

  @Test
  void anActiveAlertIsNotSampledAgainUntilTheRecheckTime() {
    clamdSays(AlertState.ACTIVE);
    check.check();
    at(AntivirusAlertCheck.ACTIVE_RECHECK.minusSeconds(1));
    check.check();

    verify(clamAv, times(1)).checkEncryptedAlert();

    at(AntivirusAlertCheck.ACTIVE_RECHECK);
    check.check();

    verify(clamAv, times(2)).checkEncryptedAlert();
  }

  @Test
  void anInconclusiveSampleIsRepeatedOnEveryRun() {
    clamdSays(AlertState.UNKNOWN);
    check.check();
    at(Duration.ofMinutes(1));
    check.check();
    at(AntivirusAlertCheck.LOG_REMINDER);
    check.check();

    verify(clamAv, times(3)).checkEncryptedAlert();
    verify(metrics, times(3)).recordEncryptedAlert(AlertState.UNKNOWN);
  }
}
