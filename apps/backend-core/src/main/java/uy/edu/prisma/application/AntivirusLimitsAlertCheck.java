package uy.edu.prisma.application;

import java.time.Clock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import uy.edu.prisma.infrastructure.ClamAvClient;
import uy.edu.prisma.infrastructure.ClamAvClient.AlertCheck;
import uy.edu.prisma.infrastructure.ClamAvClient.AlertState;

/** Vigila que clamd avise cuando se superan sus límites ({@code AlertExceedsMax}). */
@Component
public class AntivirusLimitsAlertCheck extends AntivirusAlertCheck {

  private final EvidenceScanMetrics metrics;

  @Autowired
  public AntivirusLimitsAlertCheck(ClamAvClient clamAv, EvidenceScanMetrics metrics) {
    this(clamAv, metrics, Clock.systemUTC());
  }

  AntivirusLimitsAlertCheck(ClamAvClient clamAv, EvidenceScanMetrics metrics, Clock clock) {
    super(clamAv, clock);
    this.metrics = metrics;
  }

  @Override
  AlertCheck sample(ClamAvClient client) {
    return client.checkLimitsAlert();
  }

  @Override
  void record(AlertState result) {
    metrics.recordLimitsAlert(result);
  }

  @Override
  void report(AlertCheck result) {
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
