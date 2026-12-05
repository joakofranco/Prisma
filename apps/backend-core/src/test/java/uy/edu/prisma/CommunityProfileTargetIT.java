package uy.edu.prisma;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import uy.edu.prisma.application.CurrentUserService;
import uy.edu.prisma.application.EvaluationSaveService;
import uy.edu.prisma.application.EvaluationService;
import uy.edu.prisma.domain.entity.CatalogControl;
import uy.edu.prisma.domain.entity.CommunityProfile;
import uy.edu.prisma.domain.entity.Organization;
import uy.edu.prisma.domain.repository.CatalogControlRepository;
import uy.edu.prisma.domain.repository.CatalogFunctionRepository;
import uy.edu.prisma.domain.repository.CatalogVersionRepository;
import uy.edu.prisma.domain.repository.CommunityProfileRepository;
import uy.edu.prisma.domain.repository.OrganizationRepository;
import uy.edu.prisma.infrastructure.KeycloakAdminClient;
import uy.edu.prisma.web.dto.Dto.CreateEvaluationDto;
import uy.edu.prisma.web.dto.Dto.MaturityResultDto;
import uy.edu.prisma.web.dto.Dto.SaveResponseDto;

/**
 * Nivel objetivo por perfil sobre los datos reales. Los perfiles comunitarios sembrados por las
 * migraciones se cotejan control por control con las planillas oficiales de Agesic ({@code
 * docs/mcu-5.0/Planilla MCU 5.0 *.xlsx}, solo lectura): columna «Línea Base» y ubicación de cada
 * control en las subcategorías. Después, el objetivo que informa la aplicación se compara
 * subcategoría por subcategoría con el que sale de la planilla, y cumpliendo exactamente la línea
 * base no queda ninguna brecha.
 */
@Testcontainers
@SpringBootTest(classes = PrismaApplication.class)
@Transactional
class CommunityProfileTargetIT {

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

  private static final String VERSION = "5.0";
  private static final Pattern CONTROL = Pattern.compile("^\\s*([A-Z]{2}\\.\\d+-\\d+)\\s*:");
  private static final Pattern SUBCATEGORY = Pattern.compile("^[A-Z]{2}\\.[A-Z]{2}-\\d+$");

  @Autowired private CatalogControlRepository controlRepo;
  @Autowired private CatalogFunctionRepository functionRepo;
  @Autowired private CatalogVersionRepository versionRepo;
  @Autowired private CommunityProfileRepository profileRepo;
  @Autowired private OrganizationRepository orgRepo;
  @Autowired private EvaluationService evaluationService;
  @Autowired private EvaluationSaveService saveService;

  @MockitoBean private CurrentUserService currentUser;
  @MockitoBean private KeycloakAdminClient keycloakAdmin;

  @ParameterizedTest(name = "{1}")
  @CsvSource({
    "e1000001-0000-0000-0000-000000000001, Básico, 165, 3, 0, 80, 20, 0",
    "e1000001-0000-0000-0000-000000000002, Estándar, 234, 0, 0, 32, 71, 0",
    "e1000001-0000-0000-0000-000000000003, Avanzado, 309, 0, 0, 1, 98, 4"
  })
  void seededProfileMatchesSpreadsheetAndExpectedTargets(
      UUID profileId,
      String name,
      int controlCount,
      int notRequired,
      int atZero,
      int atOne,
      int atTwo,
      int atThree)
      throws IOException {
    asAdmin();

    List<CatalogControl> controls = controlRepo.findByVersionOrdered(VERSION);
    Set<UUID> profileIds =
        profileRepo.findById(profileId).orElseThrow().getControls().stream()
            .map(CatalogControl::getId)
            .collect(Collectors.toSet());
    Set<String> inProfile =
        controls.stream()
            .filter(c -> profileIds.contains(c.getId()))
            .map(CatalogControl::getCode)
            .collect(Collectors.toCollection(TreeSet::new));
    Map<UUID, String> subcategoryCodes = subcategoryCodes();
    Set<String> databasePairs = new TreeSet<>();
    controls.forEach(
        c ->
            c.effectiveSubcategories()
                .forEach(
                    s ->
                        databasePairs.add(
                            subcategoryCodes.get(s.getId())
                                + " "
                                + c.getTargetLevel()
                                + " "
                                + c.getCode())));

    Spreadsheet sheet = read(name);

    assertEquals(controlCount, inProfile.size(), "controles del perfil en la base");
    assertEquals(
        List.of(), minus(sheet.baseline(), inProfile), "«Línea Base» que falta en la base");
    assertEquals(
        List.of(),
        minus(inProfile, sheet.baseline()),
        "controles de la base fuera de «Línea Base»");
    assertEquals(List.of(), minus(sheet.pairs(), databasePairs), "ubicaciones que faltan");
    assertEquals(List.of(), minus(databasePairs, sheet.pairs()), "ubicaciones que sobran");

    // Regla del objetivo aplicada a la planilla: nivel acumulativo alcanzable cumpliendo solo la
    // línea base.
    Map<String, TreeMap<Integer, List<String>>> bySubcategory = new HashMap<>();
    for (String pair : sheet.pairs()) {
      String[] parts = pair.split(" ");
      bySubcategory
          .computeIfAbsent(parts[0], k -> new TreeMap<>())
          .computeIfAbsent(Integer.parseInt(parts[1]), k -> new ArrayList<>())
          .add(parts[2]);
    }
    int excluded = 0;
    int[] distribution = new int[5];
    Map<String, Integer> expected = new TreeMap<>();
    for (Map.Entry<String, TreeMap<Integer, List<String>>> entry : bySubcategory.entrySet()) {
      TreeMap<Integer, List<String>> levels = entry.getValue();
      if (levels.values().stream().flatMap(List::stream).noneMatch(inProfile::contains)) {
        excluded++;
        expected.put(entry.getKey(), null);
        continue;
      }
      int reached = 0;
      for (Map.Entry<Integer, List<String>> level : levels.entrySet()) {
        if (!inProfile.containsAll(level.getValue())) {
          break;
        }
        reached = level.getKey();
      }
      distribution[reached]++;
      expected.put(entry.getKey(), reached);
    }
    assertEquals(103, bySubcategory.size(), "subcategorías de la planilla");
    assertEquals(notRequired, excluded, "subcategorías no exigidas");
    assertEquals(
        List.of(atZero, atOne, atTwo, atThree, 0),
        List.of(
            distribution[0], distribution[1], distribution[2], distribution[3], distribution[4]),
        "subcategorías exigidas por nivel objetivo 0 a 4");

    List<MaturityResultDto> results = evaluate(profileId, profileIds);

    Map<String, Integer> actual = new TreeMap<>();
    results.forEach(r -> actual.put(subcategoryCodes.get(r.subcategoryId()), r.targetLevel()));
    assertEquals(expected, actual, "objetivo informado por la aplicación");
    for (MaturityResultDto r : results) {
      String code = subcategoryCodes.get(r.subcategoryId());
      if (r.targetLevel() == null) {
        assertNull(r.gap(), code);
      } else {
        assertEquals(r.targetLevel(), r.currentLevel(), "nivel con la línea base cumplida " + code);
        assertEquals(0, r.gap(), code);
      }
      assertNull(r.nextLevel(), code);
    }
  }

  @Test
  void aProfileWithTheWholeCatalogTargetsTheSameAsNoProfile() {
    asAdmin();
    Set<CatalogControl> all = new HashSet<>(controlRepo.findByVersionOrdered(VERSION));
    CommunityProfile whole =
        profileRepo.save(
            CommunityProfile.builder()
                .name("Catálogo entero")
                .catalogVersion(VERSION)
                .controls(all)
                .build());

    Map<UUID, Integer> withoutProfile = targets(evaluate(null, Set.of()));
    Map<UUID, Integer> withProfile = targets(evaluate(whole.getId(), Set.of()));

    assertEquals(103, withoutProfile.size());
    assertEquals(withoutProfile, withProfile);
  }

  private static Map<UUID, Integer> targets(List<MaturityResultDto> results) {
    Map<UUID, Integer> targets = new HashMap<>();
    results.forEach(r -> targets.put(r.subcategoryId(), r.targetLevel()));
    return targets;
  }

  /** Crea una evaluación con el perfil, marca «cumple» los controles dados y calcula. */
  private List<MaturityResultDto> evaluate(UUID profileId, Set<UUID> compliant) {
    Organization org =
        orgRepo.save(
            Organization.builder()
                .name("Objetivo " + UUID.randomUUID())
                .identifier(UUID.randomUUID().toString().substring(0, 20))
                .sector("GOV")
                .build());
    UUID id =
        evaluationService
            .create(new CreateEvaluationDto("Objetivo", org.getId(), VERSION, profileId))
            .id();
    compliant.forEach(c -> saveService.saveResponse(id, new SaveResponseDto(c, true, null)));
    evaluationService.calculateMaturity(id);
    return evaluationService.getResults(id);
  }

  private void asAdmin() {
    when(currentUser.isPrismaAdmin()).thenReturn(true);
    when(currentUser.isGlobalRole()).thenReturn(true);
  }

  private static List<String> minus(Set<String> a, Set<String> b) {
    return a.stream().filter(x -> !b.contains(x)).sorted().toList();
  }

  private Map<UUID, String> subcategoryCodes() {
    UUID versionId = versionRepo.findByVersion(VERSION).orElseThrow().getId();
    Map<UUID, String> out = new HashMap<>();
    functionRepo
        .findByVersionIdOrderBySortOrder(versionId)
        .forEach(
            f ->
                f.getCategories()
                    .forEach(
                        c -> c.getSubcategories().forEach(s -> out.put(s.getId(), s.getCode()))));
    return out;
  }

  /** Códigos de «Línea Base» y ubicaciones «subcategoría nivel control». */
  private record Spreadsheet(Set<String> baseline, Set<String> pairs) {}

  private static Spreadsheet read(String profile) throws IOException {
    Path file = Path.of("..", "..", "docs", "mcu-5.0", "Planilla MCU 5.0 " + profile + ".xlsx");
    DataFormatter text = new DataFormatter();
    Set<String> baseline = new TreeSet<>();
    Set<String> pairs = new TreeSet<>();
    try (InputStream in = Files.newInputStream(file);
        XSSFWorkbook workbook = new XSSFWorkbook(in)) {
      // Pestaña «Cumplimiento»: col B = «COD: texto», col D = «Si» si está en la línea base.
      for (Row row : workbook.getSheetAt(1)) {
        Matcher m = CONTROL.matcher(text.formatCellValue(row.getCell(1)));
        if (m.find() && "si".equalsIgnoreCase(text.formatCellValue(row.getCell(3)).strip())) {
          baseline.add(m.group(1));
        }
      }
      // Pestaña «Madurez Subcategoría»: col D = subcategoría, cols H a K = niveles 1 a 4.
      Sheet maturity = workbook.getSheetAt(2);
      String subcategory = null;
      for (Row row : maturity) {
        String id = text.formatCellValue(row.getCell(3)).strip();
        if (SUBCATEGORY.matcher(id).matches()) {
          subcategory = id;
        }
        if (subcategory == null) {
          continue;
        }
        for (int level = 1; level <= 4; level++) {
          Matcher m = CONTROL.matcher(text.formatCellValue(row.getCell(6 + level)));
          if (m.find()) {
            pairs.add(subcategory + " " + level + " " + m.group(1));
          }
        }
      }
    }
    return new Spreadsheet(baseline, pairs);
  }
}
