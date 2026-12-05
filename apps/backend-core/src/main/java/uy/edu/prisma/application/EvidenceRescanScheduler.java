package uy.edu.prisma.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import uy.edu.prisma.infrastructure.ClamAvClient;

/**
 * Reanaliza las evidencias en cuarentena. Un archivo que no se puede analizar no frena a los demás:
 * pasa al final de la fila y se reintenta cada vez más espaciado. Si el antivirus no contesta, la
 * pasada se corta. El que el antivirus no puede revisar entero (límites, contenido cifrado o
 * comprimido que no se abre) se reintenta mucho más espaciado (de 1 h a 1 día): solo cambia si
 * cambia la configuración.
 *
 * <p>El historial de intentos vive en memoria de cada réplica: al reiniciar, o si la pasada la toma
 * otra réplica, se empieza de cero. Solo cambia el orden y la frecuencia de los reintentos, nunca
 * el estado de una evidencia, que sale de la cuarentena únicamente con un análisis completo.
 */
@Component
public class EvidenceRescanScheduler {

  private static final Logger log = LoggerFactory.getLogger(EvidenceRescanScheduler.class);

  // Las tareas programadas comparten un solo hilo (entre ellas, el sondeo de la cola de IA): pasado
  // este tiempo no se empieza otro archivo y el resto queda para la pasada siguiente.
  static final Duration PASS_BUDGET = Duration.ofSeconds(30);
  static final Duration FIRST_BACKOFF = Duration.ofMinutes(1);
  static final Duration MAX_BACKOFF = Duration.ofHours(1);
  static final Duration FIRST_LIMITS_BACKOFF = Duration.ofHours(1);
  static final Duration MAX_LIMITS_BACKOFF = Duration.ofDays(1);
  // Errores seguidos ajenos al antivirus (almacenamiento o base) tras los que se deja la pasada.
  static final int MAX_CONSECUTIVE_ERRORS = 3;

  private record Attempt(int failures, Instant lastAttempt, Instant notBefore) {
    static final Attempt NONE = new Attempt(0, Instant.MIN, Instant.MIN);
  }

  private final EvidenceService evidenceService;
  private final ClamAvClient clamAv;
  private final EvidenceScanMetrics metrics;
  private final Clock clock;
  private final Map<UUID, Attempt> attempts = new ConcurrentHashMap<>();

  @Autowired
  public EvidenceRescanScheduler(
      EvidenceService evidenceService, ClamAvClient clamAv, EvidenceScanMetrics metrics) {
    this(evidenceService, clamAv, metrics, Clock.systemUTC());
  }

  EvidenceRescanScheduler(
      EvidenceService evidenceService,
      ClamAvClient clamAv,
      EvidenceScanMetrics metrics,
      Clock clock) {
    this.evidenceService = evidenceService;
    this.clamAv = clamAv;
    this.metrics = metrics;
    this.clock = clock;
  }

  @Scheduled(
      fixedDelayString = "${prisma.clamav.rescan-interval-ms:60000}",
      initialDelayString = "${prisma.clamav.rescan-interval-ms:60000}")
  @SchedulerLock(name = "evidenceRescan", lockAtMostFor = "PT10M", lockAtLeastFor = "PT10S")
  public void rescanQuarantined() {
    List<UUID> quarantined = evidenceService.quarantinedIds();
    attempts.keySet().retainAll(new HashSet<>(quarantined));
    Instant start = clock.instant();
    // Primero las que nunca fallaron (de la más vieja a la más nueva, como llegan) y después las
    // que fallaron, empezando por la que hace más que no se intenta.
    List<UUID> due =
        quarantined.stream()
            .filter(id -> !start.isBefore(attemptOf(id).notBefore()))
            .sorted(Comparator.comparing((UUID id) -> attemptOf(id).lastAttempt()))
            .toList();
    if (due.isEmpty()) {
      return;
    }
    // Con el antivirus caído no tiene sentido traer archivos del almacenamiento.
    if (!clamAv.isAlive()) {
      metrics.recordFailure(EvidenceScanMetrics.Reason.ANTIVIRUS_UNAVAILABLE);
      log.warn("ClamAV no responde: {} evidencias siguen en cuarentena", quarantined.size());
      return;
    }
    Instant deadline = start.plus(PASS_BUDGET);
    int consecutiveErrors = 0;
    for (UUID id : due) {
      if (!clock.instant().isBefore(deadline)) {
        return;
      }
      try {
        ClamAvClient.Status status = evidenceService.rescanQuarantined(id);
        if (status == ClamAvClient.Status.NOT_ANALYZABLE) {
          // clamd contestó: no está caído. El archivo no se puede revisar entero.
          backOff(
              id,
              EvidenceScanMetrics.Reason.LIMITS_EXCEEDED,
              FIRST_LIMITS_BACKOFF,
              MAX_LIMITS_BACKOFF);
        } else if (status != ClamAvClient.Status.ERROR) {
          attempts.remove(id);
        } else {
          // También se espacia si el antivirus dejó de contestar: contestaba justo antes, así que
          // puede ser este archivo el que lo tira abajo.
          backOff(id, EvidenceScanMetrics.Reason.SCAN_ERROR, FIRST_BACKOFF, MAX_BACKOFF);
          if (!clamAv.isAlive()) {
            metrics.recordFailure(EvidenceScanMetrics.Reason.ANTIVIRUS_UNAVAILABLE);
            log.warn("ClamAV dejó de responder: se interrumpe el reanálisis hasta que vuelva");
            return;
          }
        }
        consecutiveErrors = 0;
      } catch (EvidenceService.StoredObjectMissingException e) {
        log.error("La evidencia {} no se puede reanalizar: {}", id, e.getMessage());
        backOff(id, EvidenceScanMetrics.Reason.MISSING_OBJECT, FIRST_BACKOFF, MAX_BACKOFF);
        consecutiveErrors = 0;
      } catch (Exception e) {
        // Puede ser una caída pasajera del almacenamiento o de la base: pasa al final de la fila,
        // sin espaciar los reintentos.
        log.warn("No se pudo reanalizar la evidencia {}: {}", id, e.getMessage());
        Attempt previous = attemptOf(id);
        attempts.put(id, new Attempt(previous.failures(), clock.instant(), Instant.MIN));
        metrics.recordFailure(EvidenceScanMetrics.Reason.OTHER);
        if (++consecutiveErrors >= MAX_CONSECUTIVE_ERRORS) {
          return;
        }
      }
    }
  }

  private Attempt attemptOf(UUID id) {
    return attempts.getOrDefault(id, Attempt.NONE);
  }

  private void backOff(UUID id, EvidenceScanMetrics.Reason reason, Duration first, Duration max) {
    int failures = attemptOf(id).failures() + 1;
    Duration wait = backoffFor(failures, first, max);
    Instant now = clock.instant();
    attempts.put(id, new Attempt(failures, now, now.plus(wait)));
    metrics.recordFailure(reason);
    log.warn(
        "La evidencia {} sigue en cuarentena tras {} intentos fallidos; próximo intento en {} min",
        id,
        failures,
        wait.toMinutes());
  }

  static Duration backoffFor(int failures) {
    return backoffFor(failures, FIRST_BACKOFF, MAX_BACKOFF);
  }

  static Duration backoffFor(int failures, Duration first, Duration max) {
    // El desplazamiento se acota para que no desborde con miles de intentos.
    Duration wait = first.multipliedBy(1L << Math.min(failures - 1, 20));
    return wait.compareTo(max) < 0 ? wait : max;
  }
}
