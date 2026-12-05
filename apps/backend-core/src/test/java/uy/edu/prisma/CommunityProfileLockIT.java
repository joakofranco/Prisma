package uy.edu.prisma;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import uy.edu.prisma.application.CatalogService;
import uy.edu.prisma.application.CommunityProfileService;
import uy.edu.prisma.application.CurrentUserService;
import uy.edu.prisma.application.EvaluationService;
import uy.edu.prisma.domain.entity.CatalogControl;
import uy.edu.prisma.domain.entity.Evaluation;
import uy.edu.prisma.domain.entity.Organization;
import uy.edu.prisma.domain.exception.ConflictException;
import uy.edu.prisma.domain.exception.InvalidRequestException;
import uy.edu.prisma.domain.repository.CatalogControlRepository;
import uy.edu.prisma.domain.repository.EvaluationRepository;
import uy.edu.prisma.domain.repository.OrganizationRepository;
import uy.edu.prisma.infrastructure.KeycloakAdminClient;
import uy.edu.prisma.web.dto.Dto.CatalogCategoryDto;
import uy.edu.prisma.web.dto.Dto.CatalogControlDto;
import uy.edu.prisma.web.dto.Dto.CatalogFunctionDto;
import uy.edu.prisma.web.dto.Dto.CatalogImportDto;
import uy.edu.prisma.web.dto.Dto.CatalogRequirementDto;
import uy.edu.prisma.web.dto.Dto.CatalogSubcategoryDto;
import uy.edu.prisma.web.dto.Dto.CommunityProfileDto;
import uy.edu.prisma.web.dto.Dto.CreateCommunityProfileDto;
import uy.edu.prisma.web.dto.Dto.CreateEvaluationDto;

/**
 * Restricciones de los perfiles en uso, sobre PostgreSQL: las consultas que las deciden y las
 * carreras entre la edición del perfil y la aprobación o la creación de una evaluación. Sin {@code
 * Transactional} de prueba, porque las carreras necesitan transacciones que confirmen de verdad.
 */
@Testcontainers
@SpringBootTest(classes = PrismaApplication.class)
class CommunityProfileLockIT {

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

  @Autowired private CommunityProfileService profileService;
  @Autowired private CatalogService catalogService;
  @Autowired private EvaluationService evaluationService;
  @Autowired private EvaluationRepository evalRepo;
  @Autowired private OrganizationRepository orgRepo;
  @Autowired private CatalogControlRepository controlRepo;
  @Autowired private PlatformTransactionManager transactionManager;

  @MockitoBean private CurrentUserService currentUser;
  @MockitoBean private KeycloakAdminClient keycloakAdmin;

  private final ExecutorService threads = Executors.newFixedThreadPool(2);
  private UUID first;
  private UUID second;

  @BeforeEach
  void setUp() {
    when(currentUser.isPrismaAdmin()).thenReturn(true);
    when(currentUser.isGlobalRole()).thenReturn(true);
    when(currentUser.hasAllOrganizationsAccess()).thenReturn(true);
    List<CatalogControl> controls = controlRepo.findByVersionOrdered(VERSION);
    first = controls.get(0).getId();
    second = controls.get(1).getId();
  }

  @AfterEach
  void tearDown() {
    threads.shutdownNow();
  }

  @Test
  void onlyApprovedOrArchivedAfterApprovalEvaluationsLockTheProfile() {
    UUID profile = newProfile();
    UUID evaluation = newEvaluation(profile, Evaluation.Status.IN_AUDIT);
    UUID discarded = newEvaluation(profile, Evaluation.Status.IN_PROGRESS);
    evaluationService.updateStatus(discarded, "ARCHIVED");

    assertFalse(profileService.getById(profile).locked());
    profileService.update(profile, change("Antes de aprobar", first, second));

    evaluationService.updateStatus(evaluation, "APPROVED");
    assertLocked(profile);

    evaluationService.updateStatus(evaluation, "ARCHIVED");
    assertLocked(profile);

    CommunityProfileDto described =
        profileService.update(
            profile,
            new CreateCommunityProfileDto(
                "Antes de aprobar", "Reemplazado", VERSION, Set.of(first, second)));
    assertEquals("Reemplazado", described.description());
    assertEquals(Set.of(first, second), described.controlIds());
  }

  @Test
  void anEditWaitsForAnApprovalInProgressAndIsThenRejected() throws Exception {
    UUID profile = newProfile();
    UUID evaluation = newEvaluation(profile, Evaluation.Status.IN_AUDIT);

    Future<?> edit =
        runWhileUncommitted(
            () -> evaluationService.updateStatus(evaluation, "APPROVED"),
            () -> profileService.update(profile, change("Cambiado", second)));

    ExecutionException failure =
        assertThrows(ExecutionException.class, () -> edit.get(20, TimeUnit.SECONDS));
    assertInstanceOf(ConflictException.class, failure.getCause());
    assertEquals(Set.of(first), profileService.getById(profile).controlIds());
  }

  @Test
  void anApprovalWaitsForAnEditInProgress() throws Exception {
    UUID profile = newProfile();
    UUID evaluation = newEvaluation(profile, Evaluation.Status.IN_AUDIT);

    Future<?> approval =
        runWhileUncommitted(
            () -> profileService.update(profile, change("Cambiado", second)),
            () -> evaluationService.updateStatus(evaluation, "APPROVED"));

    approval.get(20, TimeUnit.SECONDS);
    CommunityProfileDto result = profileService.getById(profile);
    assertTrue(result.locked());
    assertEquals(Set.of(second), result.controlIds());
  }

  @Test
  void aProfileUsedByAnyEvaluationKeepsItsCatalogVersion() {
    UUID profile = newProfile();
    OtherVersion other = importOtherVersion();
    assertFalse(profileService.getById(profile).inUse());
    newEvaluation(profile, Evaluation.Status.DRAFT);

    assertTrue(profileService.getById(profile).inUse());
    assertTrue(
        profileService.listByVersion(VERSION).stream()
            .anyMatch(p -> p.id().equals(profile) && p.inUse() && !p.locked()));
    assertThrows(ConflictException.class, () -> profileService.update(profile, other.change()));
    assertEquals(VERSION, profileService.getById(profile).catalogVersion());
  }

  @Test
  void aVersionChangeWaitsForAnEvaluationBeingCreatedAndIsThenRejected() throws Exception {
    UUID profile = newProfile();
    OtherVersion other = importOtherVersion();
    UUID organization = newOrganization();

    Future<?> edit =
        runWhileUncommitted(
            () -> createEvaluation(organization, profile),
            () -> profileService.update(profile, other.change()));

    ExecutionException failure =
        assertThrows(ExecutionException.class, () -> edit.get(20, TimeUnit.SECONDS));
    assertInstanceOf(ConflictException.class, failure.getCause());
    assertEquals(VERSION, profileService.getById(profile).catalogVersion());
  }

  @Test
  void anEvaluationBeingCreatedWaitsForAVersionChangeAndIsThenRejected() throws Exception {
    UUID profile = newProfile();
    OtherVersion other = importOtherVersion();
    UUID organization = newOrganization();

    Future<?> creation =
        runWhileUncommitted(
            () -> profileService.update(profile, other.change()),
            () -> createEvaluation(organization, profile));

    ExecutionException failure =
        assertThrows(ExecutionException.class, () -> creation.get(20, TimeUnit.SECONDS));
    assertInstanceOf(InvalidRequestException.class, failure.getCause());
    assertFalse(profileService.getById(profile).inUse());
  }

  /** Otra versión de catálogo, con un único control, y el cambio que movería un perfil a ella. */
  private record OtherVersion(String version, UUID control) {

    CreateCommunityProfileDto change() {
      return new CreateCommunityProfileDto("Otra versión", null, version, Set.of(control));
    }
  }

  private OtherVersion importOtherVersion() {
    String version = "t-" + UUID.randomUUID().toString().substring(0, 8);
    var control = new CatalogControlDto(null, "XX.1-1", "Control", 1);
    var requirement = new CatalogRequirementDto(null, "XX.1", "Requisito", List.of(control));
    var subcategory =
        new CatalogSubcategoryDto(null, "XX.AA-01", "Subcategoría", null, List.of(requirement));
    var category = new CatalogCategoryDto(null, "XX.AA", "Categoría", null, List.of(subcategory));
    var function = new CatalogFunctionDto(null, "XX", "Función", null, List.of(category));
    catalogService.importCatalog(new CatalogImportDto(version, "Prueba", List.of(function)));
    return new OtherVersion(version, controlRepo.findByVersionOrdered(version).get(0).getId());
  }

  /**
   * Ejecuta {@code holder} en una transacción que queda sin confirmar, lanza {@code contender} en
   * otro hilo, comprueba que queda esperando y recién entonces confirma la primera.
   */
  private Future<?> runWhileUncommitted(Runnable holder, Runnable contender) throws Exception {
    CountDownLatch done = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    CompletableFuture<Void> holding =
        CompletableFuture.runAsync(
            () ->
                new TransactionTemplate(transactionManager)
                    .executeWithoutResult(
                        status -> {
                          holder.run();
                          done.countDown();
                          await(release);
                        }),
            threads);
    assertTrue(done.await(20, TimeUnit.SECONDS), "la primera operación no terminó");
    Future<?> waiting = threads.submit(contender);
    try {
      assertThrows(TimeoutException.class, () -> waiting.get(2, TimeUnit.SECONDS));
    } finally {
      release.countDown();
    }
    holding.get(20, TimeUnit.SECONDS);
    return waiting;
  }

  private static void await(CountDownLatch latch) {
    try {
      if (!latch.await(30, TimeUnit.SECONDS)) {
        throw new IllegalStateException("No se liberó la transacción");
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  private void assertLocked(UUID profile) {
    assertTrue(profileService.getById(profile).locked());
    assertTrue(
        profileService.listByVersion(VERSION).stream()
            .anyMatch(p -> p.id().equals(profile) && p.locked()));
    String name = profileService.getById(profile).name();
    assertThrows(
        ConflictException.class, () -> profileService.update(profile, change(name, second)));
    assertThrows(ConflictException.class, () -> profileService.delete(profile));
  }

  private UUID newProfile() {
    return profileService.create(change("Perfil " + UUID.randomUUID(), first)).id();
  }

  private static CreateCommunityProfileDto change(String name, UUID... controls) {
    return new CreateCommunityProfileDto(name, null, VERSION, Set.of(controls));
  }

  private UUID newOrganization() {
    return orgRepo
        .save(
            Organization.builder()
                .name("Bloqueo " + UUID.randomUUID())
                .identifier(UUID.randomUUID().toString().substring(0, 20))
                .sector("GOV")
                .build())
        .getId();
  }

  private UUID createEvaluation(UUID organization, UUID profile) {
    return evaluationService
        .create(new CreateEvaluationDto("Bloqueo", organization, VERSION, profile))
        .id();
  }

  private UUID newEvaluation(UUID profile, Evaluation.Status status) {
    UUID id = createEvaluation(newOrganization(), profile);
    Evaluation evaluation = evalRepo.findById(id).orElseThrow();
    evaluation.setStatus(status);
    evalRepo.save(evaluation);
    return id;
  }
}
