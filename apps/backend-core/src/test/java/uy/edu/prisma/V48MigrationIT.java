package uy.edu.prisma;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * V48 contra Postgres real: corrige las variantes de sector y tamaño y la redacción del catálogo, y
 * no toca el resto. Flyway ya la aplicó sobre la base vacía; acá además se vuelve a ejecutar sobre
 * datos cargados por la prueba (es idempotente).
 */
@Testcontainers
@SpringBootTest(classes = PrismaApplication.class)
@Transactional
class V48MigrationIT {

  @Container
  static PostgreSQLContainer<?> postgres =
      new PostgreSQLContainer<>("postgres:17-alpine")
          .withDatabaseName("prisma_test")
          .withUsername("test")
          .withPassword("test")
          .withInitScript("db/init-test.sql");

  @DynamicPropertySource
  static void datasourceProperties(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", postgres::getJdbcUrl);
    registry.add("spring.datasource.username", postgres::getUsername);
    registry.add("spring.datasource.password", postgres::getPassword);
    registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> "");
  }

  @Autowired private JdbcTemplate jdbc;

  private UUID org(String sector, String size) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO prisma.organizations (id, name, sector, size) VALUES (?, ?, ?, ?)",
        id,
        "Org " + id,
        sector,
        size);
    return id;
  }

  private void migrate() throws IOException {
    jdbc.execute(
        new ClassPathResource("db/migration/V48__sector_size_and_text_fixes.sql")
            .getContentAsString(StandardCharsets.UTF_8));
  }

  private void assertStored(UUID id, String sector, String size) {
    Map<String, Object> row =
        jdbc.queryForMap("SELECT sector, size FROM prisma.organizations WHERE id = ?", id);
    assertEquals(sector, row.get("sector"));
    assertEquals(size, row.get("size"));
  }

  @Test
  void corrigeLasVariantesDeLosValoresDeLaLista() throws IOException {
    UUID sinTildes = org("Tecnologia", "Pequena");
    UUID mayusculas = org("  EDUCACION ", "PEQUEÑA");
    UUID minusculas = org("público", "mediana");
    UUID descompuesto = org(Normalizer.normalize("Tecnología", Normalizer.Form.NFD), "GRANDE");

    migrate();

    assertStored(sinTildes, "Tecnología", "Pequeña");
    assertStored(mayusculas, "Educación", "Pequeña");
    assertStored(minusculas, "Público", "Mediana");
    assertStored(descompuesto, "Tecnología", "Grande");
  }

  @Test
  void noTocaLosValoresQueNoCoinciden() throws IOException {
    UUID desconocido = org("Tecnlogocia", "SMALL");
    UUID conTexto = org("Sector Público", "Pequeña (10-49 empleados)");
    UUID vacio = org(null, "");
    UUID correcto = org("Salud", "Micro");

    migrate();

    assertStored(desconocido, "Tecnlogocia", "SMALL");
    assertStored(conTexto, "Sector Público", "Pequeña (10-49 empleados)");
    assertStored(vacio, null, "");
    assertStored(correcto, "Salud", "Micro");
  }

  private String controlText(String code) {
    return jdbc.queryForObject(
        "SELECT c.description FROM prisma.catalog_controls c"
            + " JOIN prisma.catalog_requirements r ON r.id = c.requirement_id"
            + " JOIN prisma.catalog_versions v ON v.id = r.version_id"
            + " WHERE v.version = '5.0' AND c.code = ?",
        String.class,
        code);
  }

  private String subcategoryName(String code) {
    return jdbc.queryForObject(
        "SELECT s.name FROM prisma.catalog_subcategories s"
            + " JOIN prisma.catalog_categories c ON c.id = s.category_id"
            + " JOIN prisma.catalog_functions f ON f.id = c.function_id"
            + " JOIN prisma.catalog_versions v ON v.id = f.version_id"
            + " WHERE v.version = '5.0' AND s.code = ?",
        String.class,
        code);
  }

  @Test
  void corrigeLaRedaccionDelCatalogo() {
    assertEquals("Está definida una política de control de acceso remoto.", controlText("OR.6-8"));
    assertEquals(
        "Está definido cuándo una serie de eventos o una notificación conforman un incidente.",
        controlText("GI.2-3"));
    assertTrue(controlText("SF.4-7").contains("manejo cuando los equipos estén sin supervisión"));
    assertTrue(subcategoryName("PR.AA-01").contains("usuarios, servicios"));
    assertEquals(
        1,
        jdbc.queryForObject(
            "SELECT count(*) FROM prisma.catalog_requirements"
                + " WHERE code = 'GH.3' AND description LIKE '%personal que desempeña funciones%'",
            Integer.class));
    assertTrue(controlText("PD.6-5").startsWith("Están definidas y documentadas las conductas"));
    assertTrue(controlText("CO.4-11").contains("lecciones aprendidas, que sirven para"));
    assertEquals(
        0,
        jdbc.queryForObject(
            "SELECT count(*) FROM prisma.catalog_controls WHERE description LIKE ANY (ARRAY["
                + "'%Esta definida%', '%Esta formalmente%', '%anonimizaciónes%',"
                + " '%cláusulas confidencialidad%', '%al menos de que%',"
                + " '%medios de almacenamientos%', '%que pueda corresponder%'])",
            Integer.class));
  }

  private UUID maturityResult(String status, String subcategoryName) {
    UUID organization = org("Salud", "Micro");
    UUID evaluation = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO prisma.evaluations (id, name, organization_id, status) VALUES (?, ?, ?, ?)",
        evaluation,
        "Eval " + evaluation,
        organization,
        status);
    UUID result = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO prisma.maturity_results (id, evaluation_id, function_id, function_name,"
            + " category_id, category_name, subcategory_id, subcategory_name, current_level,"
            + " target_level) VALUES (?, ?, ?, 'F', ?, 'C', ?, ?, 0, 1)",
        result,
        evaluation,
        UUID.randomUUID(),
        UUID.randomUUID(),
        UUID.randomUUID(),
        subcategoryName);
    return result;
  }

  private String storedSubcategoryName(UUID result) {
    return jdbc.queryForObject(
        "SELECT subcategory_name FROM prisma.maturity_results WHERE id = ?", String.class, result);
  }

  @Test
  void actualizaLaCopiaDelNombreSoloEnEvaluacionesNoCerradas() throws IOException {
    String corrected = subcategoryName("PR.AA-01");
    String old = corrected.replace("usuarios, servicios", "usuarios,servicios");
    UUID enCurso = maturityResult("IN_PROGRESS", old);
    UUID aprobada = maturityResult("APPROVED", old);
    UUID archivada = maturityResult("ARCHIVED", old);

    migrate();

    assertEquals(corrected, storedSubcategoryName(enCurso));
    assertEquals(old, storedSubcategoryName(aprobada));
    assertEquals(old, storedSubcategoryName(archivada));
  }
}
