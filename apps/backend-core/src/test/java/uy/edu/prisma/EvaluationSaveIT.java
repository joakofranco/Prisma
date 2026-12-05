package uy.edu.prisma;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import uy.edu.prisma.application.*;
import uy.edu.prisma.domain.entity.AuditLog;
import uy.edu.prisma.domain.entity.CatalogControl;
import uy.edu.prisma.domain.entity.Organization;
import uy.edu.prisma.domain.entity.User;
import uy.edu.prisma.domain.repository.*;
import uy.edu.prisma.infrastructure.KeycloakAdminClient;
import uy.edu.prisma.web.dto.Dto.*;

/** Guardado por lote, bitácora, historial y gráfica de avance contra Postgres real. */
@Testcontainers
@SpringBootTest(classes = PrismaApplication.class)
@Transactional
class EvaluationSaveIT {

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

  private static final UUID BASICO_PROFILE_ID =
      UUID.fromString("e1000001-0000-0000-0000-000000000001");

  @Autowired private EvaluationService evaluationService;
  @Autowired private EvaluationSaveService saveService;
  @Autowired private EvaluationProgressService progressService;
  @Autowired private CommunityProfileRepository profileRepo;
  @Autowired private OrganizationRepository orgRepo;
  @Autowired private UserRepository userRepo;
  @Autowired private AuditLogRepository auditRepo;
  @Autowired private EvaluationResponseRepository responseRepo;
  @Autowired private EvaluationChangeRepository changeRepo;
  @PersistenceContext private EntityManager entityManager;

  @MockitoBean private CurrentUserService currentUser;
  @MockitoBean private KeycloakAdminClient keycloakAdmin;

  private EvaluationDto evaluation;
  private List<CatalogControl> controls;

  @BeforeEach
  void setUp() {
    User user =
        userRepo.save(
            User.builder()
                .email("guardado@prisma.uy")
                .firstName("Gabriela")
                .lastName("Guarda")
                .build());
    when(currentUser.currentUser()).thenReturn(Optional.of(user));
    when(currentUser.isPrismaAdmin()).thenReturn(true);
    when(currentUser.hasAllOrganizationsAccess()).thenReturn(true);
    Organization org =
        orgRepo.save(
            Organization.builder().name("Guardado").identifier("NIT-SAVE").sector("TECH").build());
    evaluation =
        evaluationService.create(
            new CreateEvaluationDto("Guardado", org.getId(), "5.0", BASICO_PROFILE_ID));
    controls =
        profileRepo.findById(BASICO_PROFILE_ID).orElseThrow().getControls().stream()
            .sorted(java.util.Comparator.comparing(CatalogControl::getCode))
            .toList();
  }

  private SaveProgressResultDto save(SaveMode mode, List<ResponseChangeDto> items) {
    SaveProgressResultDto result =
        saveService.save(evaluation.id(), new SaveProgressDto(mode, items, List.of()));
    entityManager.flush();
    return result;
  }

  private List<ResponseChangeDto> all(boolean compliant) {
    return controls.stream()
        .map(
            c ->
                new ResponseChangeDto(
                    c.getId(), compliant, "", List.of(new ResponseStateDto(false, false, null))))
        .toList();
  }

  private List<AuditLog> entries(String action) {
    return auditRepo.findByResourceAndActionInOrderByCreatedAtAsc(
        "evaluation:" + evaluation.id(), List.of(action));
  }

  @Test
  void saving165ResponsesLeavesOneEntryAndSavingAgainLeavesNone() throws Exception {
    assertEquals(165, controls.size());

    SaveProgressResultDto first = save(SaveMode.MANUAL, all(true));

    assertEquals(165, first.changed());
    assertEquals(1, entries("SAVE_PROGRESS").size());
    assertTrue(entries("SAVE_RESPONSE").isEmpty());
    JsonNode payload = new ObjectMapper().readTree(entries("SAVE_PROGRESS").get(0).getPayload());
    assertEquals(165, payload.get("controls").size());
    OffsetDateTime respondedAt =
        responseRepo
            .findByEvaluationIdAndControlId(evaluation.id(), controls.get(0).getId())
            .orElseThrow()
            .getRespondedAt();

    SaveProgressResultDto again = save(SaveMode.MANUAL, all(true));

    assertEquals(0, again.changed());
    assertTrue(again.conflicts().isEmpty());
    assertFalse(again.auditEntryRecorded());
    assertEquals(1, entries("SAVE_PROGRESS").size());
    assertEquals(
        respondedAt,
        responseRepo
            .findByEvaluationIdAndControlId(evaluation.id(), controls.get(0).getId())
            .orElseThrow()
            .getRespondedAt());
    var progress = progressService.progress(evaluation.id());
    assertEquals(165, progress.compliantControls());
    assertEquals(
        165, progress.periods().stream().mapToInt(ProgressPeriodDto::responseActivity).sum());
  }

  @Test
  void autosaveStaysOutOfTheAuditLogUntilAManualSaveOrAStatusChange() {
    save(SaveMode.AUTO, all(true).subList(0, 3));
    assertTrue(entries("SAVE_PROGRESS").isEmpty());

    assertTrue(save(SaveMode.MANUAL, List.of()).auditEntryRecorded());
    assertEquals(1, entries("SAVE_PROGRESS").size());

    save(
        SaveMode.AUTO,
        List.of(new ResponseChangeDto(controls.get(0).getId(), false, "revisado", null)));
    evaluationService.updateStatus(evaluation.id(), "IN_PROGRESS");
    entityManager.flush();

    assertEquals(2, entries("SAVE_PROGRESS").size());
    assertTrue(changeRepo.findPendingForUpdate(evaluation.id()).isEmpty());
  }

  @Test
  void theAutomaticMarkIsPersistedAndRevertedByTheAutosave() {
    CatalogControl low =
        controls.stream()
            .filter(
                c ->
                    controls.stream()
                        .anyMatch(
                            o ->
                                o.getRequirement().getId().equals(c.getRequirement().getId())
                                    && o.getTargetLevel() > c.getTargetLevel()))
            .findFirst()
            .orElseThrow();
    List<UUID> higher =
        controls.stream()
            .filter(
                c ->
                    c.getRequirement().getId().equals(low.getRequirement().getId())
                        && c.getTargetLevel() > low.getTargetLevel())
            .map(CatalogControl::getId)
            .toList();
    save(SaveMode.AUTO, List.of(new ResponseChangeDto(higher.get(0), true, "propia", null)));
    entityManager.clear();

    save(SaveMode.AUTO, List.of(new ResponseChangeDto(low.getId(), false, "", null)));
    entityManager.clear();

    var marked =
        responseRepo.findByEvaluationIdAndControlId(evaluation.id(), higher.get(0)).orElseThrow();
    assertTrue(marked.isAutomatic());
    assertFalse(marked.getCompliant());
    assertEquals(1 + higher.size(), responseRepo.findByEvaluationId(evaluation.id()).size());
    assertTrue(entries("SAVE_PROGRESS").isEmpty());
    entityManager.clear();

    save(SaveMode.MANUAL, List.of(new ResponseChangeDto(low.getId(), true, "", null)));
    entityManager.clear();

    var restored =
        responseRepo.findByEvaluationIdAndControlId(evaluation.id(), higher.get(0)).orElseThrow();
    assertFalse(restored.isAutomatic());
    assertTrue(restored.getCompliant());
    // Los demás no tenían respuesta: vuelven a no tenerla.
    assertEquals(2, responseRepo.findByEvaluationId(evaluation.id()).size());
    assertEquals(1, entries("SAVE_PROGRESS").size());
    var progress = progressService.progress(evaluation.id());
    assertEquals(2, progress.answeredControls());
    assertEquals(2, progress.compliantControls());
  }

  @Test
  void commentsAreSavedInTheSameBatchAndSurviveTheDeletionInTheAuditLog() {
    UUID subcategoryId = controls.get(0).effectiveSubcategories().iterator().next().getId();
    saveService.save(
        evaluation.id(),
        new SaveProgressDto(
            SaveMode.AUTO,
            List.of(),
            List.of(new SubcategoryCommentChangeDto(subcategoryId, "nota", List.of("")))));
    entityManager.flush();
    assertEquals(
        "nota", evaluationService.getSubcategoryComments(evaluation.id()).get(0).comment());

    // La eliminación llega en otra petición: nada de lo guardado sigue cargado en la sesión.
    entityManager.clear();
    evaluationService.delete(evaluation.id());
    entityManager.flush();

    assertEquals(1, entries("SAVE_PROGRESS").size());
    assertEquals(1, entries("DELETE").size());
  }
}
