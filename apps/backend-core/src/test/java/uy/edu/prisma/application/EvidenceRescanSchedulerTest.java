package uy.edu.prisma.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import uy.edu.prisma.domain.repository.EvidenceRepository;
import uy.edu.prisma.infrastructure.ClamAvClient;
import uy.edu.prisma.infrastructure.ClamAvClient.Status;

class EvidenceRescanSchedulerTest {

  private static final class TestClock extends Clock {
    private Instant now = Instant.parse("2026-12-04T10:00:00Z");

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }

    void advance(Duration d) {
      now = now.plus(d);
    }
  }

  private final EvidenceService service = mock(EvidenceService.class);
  private final ClamAvClient clamAv = mock(ClamAvClient.class);
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final TestClock clock = new TestClock();

  // Cuarentena simulada, de la más vieja a la más nueva, con lo que le pasa a cada una.
  private final Map<UUID, Supplier<Status>> quarantine = new LinkedHashMap<>();
  private final Map<UUID, Duration> scanTime = new HashMap<>();
  private final List<UUID> scanned = new ArrayList<>();

  private EvidenceRescanScheduler scheduler;

  @BeforeEach
  void setUp() {
    scheduler =
        new EvidenceRescanScheduler(
            service,
            clamAv,
            new EvidenceScanMetrics(registry, mock(EvidenceRepository.class)),
            clock);
    when(clamAv.isAlive()).thenReturn(true);
    when(service.quarantinedIds()).thenAnswer(inv -> List.copyOf(quarantine.keySet()));
    when(service.rescanQuarantined(any()))
        .thenAnswer(
            inv -> {
              UUID id = inv.getArgument(0);
              scanned.add(id);
              clock.advance(scanTime.getOrDefault(id, Duration.ZERO));
              Status status = quarantine.get(id).get();
              if (status != Status.ERROR && status != Status.NOT_ANALYZABLE) {
                quarantine.remove(id);
              }
              return status;
            });
  }

  private UUID file(Supplier<Status> behaviour) {
    UUID id = UUID.randomUUID();
    quarantine.put(id, behaviour);
    return id;
  }

  private UUID clean() {
    return file(() -> Status.CLEAN);
  }

  private UUID alwaysFails() {
    return file(() -> Status.ERROR);
  }

  private UUID missingObject() {
    return file(
        () -> {
          throw new EvidenceService.StoredObjectMissingException("evidence/x", null);
        });
  }

  private UUID storageError() {
    return file(
        () -> {
          throw new IllegalStateException("almacenamiento caído");
        });
  }

  private void pass() {
    scanned.clear();
    scheduler.rescanQuarantined();
  }

  private void nextPass() {
    clock.advance(Duration.ofMinutes(1));
    pass();
  }

  private double failures(String reason) {
    return registry.get("prisma.evidence.rescan.failures").tag("reason", reason).counter().count();
  }

  @Test
  void aFileThatAlwaysFailsDoesNotStopTheLaterOnes() {
    UUID bad = alwaysFails();
    UUID second = clean();
    UUID third = file(() -> Status.INFECTED);

    pass();

    assertEquals(List.of(bad, second, third), scanned);
    assertEquals(List.of(bad), List.copyOf(quarantine.keySet()));
    assertEquals(1, failures("scan_error"));
    assertEquals(0, failures("antivirus_unavailable"));
  }

  @Test
  void aMissingObjectDoesNotStopTheLaterOnes() {
    UUID missing = missingObject();
    UUID second = clean();

    pass();

    assertEquals(List.of(missing, second), scanned);
    assertEquals(1, failures("missing_object"));
  }

  @Test
  void withTheAntivirusDownNothingIsReadOrScanned() {
    clean();
    clean();
    when(clamAv.isAlive()).thenReturn(false);

    pass();

    verify(service, never()).rescanQuarantined(any());
    assertEquals(1, failures("antivirus_unavailable"));
  }

  @Test
  void anAntivirusThatDiesDuringThePassStopsIt() {
    UUID first = alwaysFails();
    clean();
    when(clamAv.isAlive()).thenReturn(true, false);

    pass();

    assertEquals(List.of(first), scanned);
    assertEquals(1, failures("antivirus_unavailable"));
  }

  @Test
  void aFileThatBringsTheAntivirusDownGoesToTheEndOfTheQueue() {
    UUID killer = alwaysFails();
    UUID healthy = clean();
    when(clamAv.isAlive()).thenReturn(true, false, true);

    pass();
    nextPass();

    assertEquals(List.of(healthy, killer), scanned);
  }

  @Test
  void aFailingFileIsRetriedLessAndLessOften() {
    UUID bad = alwaysFails();

    pass();
    assertEquals(List.of(bad), scanned);
    clock.advance(Duration.ofSeconds(30));
    pass();
    assertEquals(List.of(), scanned);
    clock.advance(Duration.ofSeconds(30));
    pass();
    assertEquals(List.of(bad), scanned);
    nextPass();
    assertEquals(List.of(), scanned);
    nextPass();
    assertEquals(List.of(bad), scanned);
    verify(service, times(3)).rescanQuarantined(bad);
  }

  @Test
  void theBackoffGrowsUpToOneHour() {
    assertEquals(Duration.ofMinutes(1), EvidenceRescanScheduler.backoffFor(1));
    assertEquals(Duration.ofMinutes(2), EvidenceRescanScheduler.backoffFor(2));
    assertEquals(Duration.ofMinutes(32), EvidenceRescanScheduler.backoffFor(6));
    assertEquals(Duration.ofHours(1), EvidenceRescanScheduler.backoffFor(7));
    assertEquals(Duration.ofHours(1), EvidenceRescanScheduler.backoffFor(10_000));
  }

  @Test
  void slowFailingFilesAtTheHeadDoNotStarveTheLaterOnes() {
    UUID slowOne = alwaysFails();
    UUID slowTwo = alwaysFails();
    UUID healthy = clean();
    scanTime.put(slowOne, Duration.ofSeconds(60));
    scanTime.put(slowTwo, Duration.ofSeconds(60));

    pass();
    assertEquals(List.of(slowOne), scanned);
    nextPass();
    assertEquals(List.of(slowTwo), scanned);
    nextPass();

    assertEquals(healthy, scanned.get(0));
  }

  @Test
  void aFewStorageErrorsInARowEndThePassAndTheRestGoFirstNextTime() {
    UUID one = storageError();
    UUID two = storageError();
    UUID three = storageError();
    UUID healthy = clean();

    pass();
    assertEquals(List.of(one, two, three), scanned);
    pass();

    assertEquals(List.of(healthy, one, two, three), scanned);
    assertEquals(6, failures("other"));
  }

  @Test
  void aFileDeletedMeanwhileIsForgotten() {
    UUID bad = alwaysFails();
    pass();

    quarantine.remove(bad);
    nextPass();
    quarantine.put(bad, () -> Status.CLEAN);
    pass();

    assertEquals(List.of(bad), scanned);
  }

  @Test
  void aFileOverTheLimitsDoesNotStopTheLaterOnesAndIsNotTreatedAsAnAntivirusFailure() {
    UUID tooBig = file(() -> Status.NOT_ANALYZABLE);
    UUID healthy = clean();

    pass();

    assertEquals(List.of(tooBig, healthy), scanned);
    assertEquals(List.of(tooBig), List.copyOf(quarantine.keySet()));
    assertEquals(1, failures("limits_exceeded"));
    assertEquals(0, failures("scan_error"));
    assertEquals(0, failures("antivirus_unavailable"));
    // Un solo PING, el del comienzo: clamd contestó el análisis.
    verify(clamAv, times(1)).isAlive();
  }

  @Test
  void aFileOverTheLimitsIsRetriedFromOneHourUpToOneDay() {
    UUID tooBig = file(() -> Status.NOT_ANALYZABLE);

    pass();
    clock.advance(Duration.ofMinutes(59));
    pass();
    assertEquals(List.of(), scanned);
    nextPass();
    assertEquals(List.of(tooBig), scanned);
    clock.advance(Duration.ofMinutes(119));
    pass();
    assertEquals(List.of(), scanned);
    nextPass();
    assertEquals(List.of(tooBig), scanned);

    assertEquals(
        Duration.ofDays(1),
        EvidenceRescanScheduler.backoffFor(
            10_000,
            EvidenceRescanScheduler.FIRST_LIMITS_BACKOFF,
            EvidenceRescanScheduler.MAX_LIMITS_BACKOFF));
  }

  @Test
  void withoutQuarantinedEvidenceTheAntivirusIsNotContacted() {
    pass();

    verify(clamAv, never()).isAlive();
  }
}
