package uy.edu.prisma.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import uy.edu.prisma.infrastructure.ClamAvClient;
import uy.edu.prisma.infrastructure.ClamAvClient.LimitsAlert;
import uy.edu.prisma.infrastructure.ClamAvClient.LimitsAlertCheck;

/**
 * Vigila que clamd avise cuando no revisa un archivo entero ({@code AlertExceedsMax}). Sin la
 * alerta, por ejemplo si el contenedor no se recreó al desplegarla, lo que supera los límites
 * vuelve a informarse limpio. Solo avisa por log y métrica: no bloquea las subidas ni el arranque.
 *
 * <p>Corre en segundo plano, a los 30 s de arrancar y después cada minuto. Mientras la alerta está
 * activa la muestra se repite cada 5 minutos, o antes si clamd deja de contestar el {@code PING}
 * (por ejemplo, porque se reinicia); en los otros estados, cada minuto. Sin bloqueo entre réplicas:
 * cada una expone su propia métrica.
 */
@Component
public class AntivirusLimitsAlertCheck {

  private static final Logger log = LoggerFactory.getLogger(AntivirusLimitsAlertCheck.class);

  static final Duration ACTIVE_RECHECK = Duration.ofMinutes(5);
  // Cada cuánto se repite en el log un estado que sigue sin ser el esperado.
  static final Duration LOG_REMINDER = Duration.ofMinutes(15);

  private final ClamAvClient clamAv;
  private final EvidenceScanMetrics metrics;
  private final Clock clock;
  private LimitsAlert state;
  private Instant lastCheck = Instant.MIN;
  private Instant lastLog = Instant.MIN;

  @Autowired
  public AntivirusLimitsAlertCheck(ClamAvClient clamAv, EvidenceScanMetrics metrics) {
    this(clamAv, metrics, Clock.systemUTC());
  }

  AntivirusLimitsAlertCheck(ClamAvClient clamAv, EvidenceScanMetrics metrics, Clock clock) {
    this.clamAv = clamAv;
    this.metrics = metrics;
    this.clock = clock;
  }

  @Scheduled(fixedDelayString = "PT1M", initialDelayString = "PT30S")
  public void check() {
    Instant now = clock.instant();
    if (state == LimitsAlert.ACTIVE
        && now.isBefore(lastCheck.plus(ACTIVE_RECHECK))
        && clamAv.isAlive()) {
      return;
    }
    LimitsAlertCheck result = clamAv.checkLimitsAlert();
    lastCheck = now;
    metrics.recordLimitsAlert(result.state());
    boolean changed = result.state() != state;
    state = result.state();
    if (changed || (state != LimitsAlert.ACTIVE && !now.isBefore(lastLog.plus(LOG_REMINDER)))) {
      lastLog = now;
      report(result);
    }
  }

  private static void report(LimitsAlertCheck result) {
    switch (result.state()) {
      case ACTIVE -> log.info("Antivirus: clamd avisa cuando se superan sus límites");
      case MISSING ->
          log.error(
              "Antivirus: clamd dio por limpia una muestra que supera sus límites. Falta"
                  + " AlertExceedsMax (o ScanMail está desactivado): un archivo que no se revise"
                  + " entero puede quedar como limpio. Recrear el contenedor clamav; ver el RUNBOOK");
      case UNKNOWN ->
          log.warn(
              "Antivirus: no se pudo comprobar la alerta de límites de clamd: {}", result.detail());
    }
  }
}
