package uy.edu.prisma;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Migración V50 sobre una base con datos: cada {@code evidence.control_id} existente pasa a ser un
 * vínculo en {@code evidence_controls} sin perder ni duplicar evidencias.
 */
@Testcontainers
class EvidenceControlsMigrationIT {

  @Container
  static PostgreSQLContainer<?> postgres =
      new PostgreSQLContainer<>("postgres:17-alpine")
          .withDatabaseName("prisma_test")
          .withUsername("test")
          .withPassword("test")
          .withInitScript("db/init-test.sql");

  private static Flyway flyway(DriverManagerDataSource dataSource, String target) {
    return Flyway.configure()
        .dataSource(dataSource)
        .locations("classpath:db/migration")
        .encoding("UTF-8")
        .baselineOnMigrate(true)
        .target(MigrationVersion.fromVersion(target))
        .load();
  }

  @Test
  void existingEvidenceKeepsItsControlAsALink() {
    var dataSource =
        new DriverManagerDataSource(
            postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    // El estado anterior: todo lo previo a V50. La última versión se busca en vez de fijarla,
    // porque
    // depende de si ya están integradas las migraciones V48 y V49.
    MigrationVersion v50 = MigrationVersion.fromVersion("50");
    MigrationVersion previous =
        Arrays.stream(flyway(dataSource, "latest").info().all())
            .map(MigrationInfo::getVersion)
            .filter(v -> v != null && v.compareTo(v50) < 0)
            .max(Comparator.naturalOrder())
            .orElseThrow();
    flyway(dataSource, previous.getVersion()).migrate();
    JdbcTemplate jdbc = new JdbcTemplate(dataSource);

    UUID orgId = UUID.randomUUID();
    UUID evaluationId = UUID.randomUUID();
    List<UUID> controls =
        jdbc.queryForList("SELECT id FROM prisma.catalog_controls LIMIT 2", UUID.class);
    jdbc.update(
        "INSERT INTO prisma.organizations (id, name) VALUES (?, ?)", orgId, "PRUEBA-V50 " + orgId);
    jdbc.update(
        "INSERT INTO prisma.evaluations (id, name, organization_id) VALUES (?, ?, ?)",
        evaluationId,
        "PRUEBA-V50",
        orgId);
    UUID first = insertEvidence(jdbc, evaluationId, controls.get(0), "a.pdf");
    UUID second = insertEvidence(jdbc, evaluationId, controls.get(0), "b.pdf");
    UUID third = insertEvidence(jdbc, evaluationId, controls.get(1), "c.pdf");
    UUID global = insertEvidence(jdbc, evaluationId, null, "global.pdf");

    flyway(dataSource, "50").migrate();

    assertEquals(
        4,
        jdbc.queryForObject(
            "SELECT count(*) FROM prisma.evidence WHERE evaluation_id = ?",
            Integer.class,
            evaluationId));
    assertEquals(List.of(controls.get(0)), linksOf(jdbc, first));
    assertEquals(List.of(controls.get(0)), linksOf(jdbc, second));
    assertEquals(List.of(controls.get(1)), linksOf(jdbc, third));
    assertEquals(List.of(), linksOf(jdbc, global));
    assertEquals(
        3,
        jdbc.queryForObject(
            "SELECT count(*) FROM prisma.evidence_controls ec JOIN prisma.evidence e ON e.id ="
                + " ec.evidence_id WHERE ec.linked_at = e.uploaded_at",
            Integer.class));
    assertEquals(
        0,
        jdbc.queryForObject(
            "SELECT count(*) FROM information_schema.columns WHERE table_schema = 'prisma' AND"
                + " table_name = 'evidence' AND column_name = 'control_id'",
            Integer.class));

    // Borrar la evidencia se lleva sus vínculos.
    jdbc.update("DELETE FROM prisma.evidence WHERE id = ?", first);
    assertEquals(List.of(), linksOf(jdbc, first));
  }

  private static UUID insertEvidence(
      JdbcTemplate jdbc, UUID evaluationId, UUID controlId, String fileName) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO prisma.evidence (id, evaluation_id, control_id, file_name, storage_key,"
            + " uploaded_at) VALUES (?, ?, ?, ?, ?, now() - interval '3 days')",
        id,
        evaluationId,
        controlId,
        fileName,
        "evidence/" + id);
    return id;
  }

  private static List<UUID> linksOf(JdbcTemplate jdbc, UUID evidenceId) {
    return jdbc.queryForList(
        "SELECT control_id FROM prisma.evidence_controls WHERE evidence_id = ?",
        UUID.class,
        evidenceId);
  }
}
