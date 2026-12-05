package uy.edu.prisma.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import uy.edu.prisma.infrastructure.ClamAvClient;
import uy.edu.prisma.infrastructure.ClamAvClient.AlertCheck;
import uy.edu.prisma.infrastructure.ClamAvClient.AlertState;

/**
 * Vigila una de las alertas con las que clamd avisa que no revisó un archivo. Sin ellas, por
 * ejemplo si el contenedor no se recreó al desplegarlas, lo que clamd no revisa vuelve a informarse
 * limpio. Solo avisa por log y métrica: no bloquea las subidas ni el arranque.
 *
 * <p>Corre en segundo plano, a los 30 s de arrancar y después cada minuto. Mientras la alerta está
 * activa la muestra se repite cada 5 minutos, o antes si clamd deja de contestar el {@code PING}
 * (por ejemplo, porque se reinicia); en los otros estados, cada minuto. Sin bloqueo entre réplicas:
 * cada una expone su propia métrica.
 */
public abstract class AntivirusAlertCheck {

  static final Duration ACTIVE_RECHECK = Duration.ofMinutes(5);
  // Cada cuánto se repite en el log un estado que sigue sin ser el esperado.
  static final Duration LOG_REMINDER = Duration.ofMinutes(15);

  protected final Logger log = LoggerFactory.getLogger(getClass());
  private final ClamAvClient clamAv;
  private final Clock clock;
  private AlertState state;
  private Instant lastCheck = Instant.MIN;
  private Instant lastLog = Instant.MIN;

  AntivirusAlertCheck(ClamAvClient clamAv, Clock clock) {
    this.clamAv = clamAv;
    this.clock = clock;
  }

  @Scheduled(fixedDelayString = "PT1M", initialDelayString = "PT30S")
  public void check() {
    Instant now = clock.instant();
    if (state == AlertState.ACTIVE
        && now.isBefore(lastCheck.plus(ACTIVE_RECHECK))
        && clamAv.isAlive()) {
      return;
    }
    AlertCheck result = sample(clamAv);
    lastCheck = now;
    record(result.state());
    boolean changed = result.state() != state;
    state = result.state();
    if (changed || (state != AlertState.ACTIVE && !now.isBefore(lastLog.plus(LOG_REMINDER)))) {
      lastLog = now;
      report(result);
    }
  }

  /** Le manda a clamd la muestra de esta alerta. */
  abstract AlertCheck sample(ClamAvClient client);

  /** Publica el estado en la métrica de esta alerta. */
  abstract void record(AlertState result);

  /** Escribe en el log qué significa el resultado. */
  abstract void report(AlertCheck result);
}
