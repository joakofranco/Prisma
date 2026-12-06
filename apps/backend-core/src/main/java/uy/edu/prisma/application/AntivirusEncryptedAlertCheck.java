package uy.edu.prisma.application;

import java.time.Clock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import uy.edu.prisma.infrastructure.ClamAvClient;
import uy.edu.prisma.infrastructure.ClamAvClient.AlertCheck;
import uy.edu.prisma.infrastructure.ClamAvClient.AlertState;

/**
 * Vigila que clamd avise cuando hay contenido cifrado que no puede abrir ({@code AlertEncrypted}).
 */
@Component
public class AntivirusEncryptedAlertCheck extends AntivirusAlertCheck {

  private final EvidenceScanMetrics metrics;

  @Autowired
  public AntivirusEncryptedAlertCheck(ClamAvClient clamAv, EvidenceScanMetrics metrics) {
    this(clamAv, metrics, Clock.systemUTC());
  }

  AntivirusEncryptedAlertCheck(ClamAvClient clamAv, EvidenceScanMetrics metrics, Clock clock) {
    super(clamAv, clock);
    this.metrics = metrics;
  }

  @Override
  AlertCheck sample(ClamAvClient client) {
    return client.checkEncryptedAlert();
  }

  @Override
  void record(AlertState result) {
    metrics.recordEncryptedAlert(result);
  }

  @Override
  void report(AlertCheck result) {
    switch (result.state()) {
      case ACTIVE -> log.info("Antivirus: clamd avisa cuando hay contenido cifrado");
      case MISSING ->
          log.error(
              "Antivirus: clamd dio por limpia una muestra con contenido cifrado. Falta"
                  + " AlertEncrypted (o ScanArchive está desactivado): un PDF o un comprimido"
                  + " protegido puede quedar como limpio. Recrear el contenedor clamav; ver el"
                  + " RUNBOOK");
      case UNKNOWN ->
          log.warn(
              "Antivirus: no se pudo comprobar la alerta de contenido cifrado de clamd: {}",
              result.detail());
    }
  }
}
