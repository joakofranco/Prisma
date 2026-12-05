package uy.edu.prisma.application;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.AccessDeniedException;
import uy.edu.prisma.domain.entity.CatalogFunction;
import uy.edu.prisma.domain.entity.Evaluation;
import uy.edu.prisma.domain.entity.MaturityResult;
import uy.edu.prisma.domain.exception.InvalidRequestException;
import uy.edu.prisma.domain.exception.ResourceNotFoundException;
import uy.edu.prisma.domain.repository.CatalogFunctionRepository;
import uy.edu.prisma.domain.repository.EvaluationRepository;
import uy.edu.prisma.domain.repository.EvaluationWithResults;
import uy.edu.prisma.domain.repository.ImprovementPlanRepository;
import uy.edu.prisma.domain.repository.MaturityResultRepository;
import uy.edu.prisma.domain.repository.OrganizationRepository;
import uy.edu.prisma.web.dto.Dto.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DashboardServiceTest {

  @Mock private EvaluationRepository evalRepo;
  @Mock private OrganizationRepository orgRepo;
  @Mock private MaturityResultRepository matRepo;
  @Mock private ImprovementPlanRepository planRepo;
  @Mock private CatalogFunctionRepository functionRepo;
  @Mock private CurrentUserService currentUser;

  private DashboardService service;

  @BeforeEach
  void setUp() {
    // PRISMA_ADMIN: estos tests cubren las metricas sin acotar por organizacion. El aislamiento
    // por tenant y por auditor se prueba aparte, mas abajo.
    when(currentUser.isPrismaAdmin()).thenReturn(true);
    when(currentUser.hasAllOrganizationsAccess()).thenReturn(true);
    service = new DashboardService(evalRepo, orgRepo, matRepo, planRepo, functionRepo, currentUser);
  }

  @Test
  void getStatsWithEmptyData() {
    when(evalRepo.count()).thenReturn(0L);
    when(orgRepo.countByEnabledTrue()).thenReturn(0L);
    when(evalRepo.countByStatus(any())).thenReturn(0L);
    when(planRepo.countByStatusNot(any())).thenReturn(0L);
    when(evalRepo.findAll(any(PageRequest.class)))
        .thenReturn(
            new PageImpl<>(
                List.of(), PageRequest.of(0, 100, Sort.by("createdAt").descending()), 0));

    DashboardStatsDto stats = service.getStats();

    assertEquals(0L, stats.totalEvaluations());
    assertEquals(0L, stats.activeOrganizations());
    assertEquals(0.0, stats.avgMaturityLevel());
    assertEquals(0L, stats.pendingImprovements());
    assertEquals(Evaluation.Status.values().length, stats.evaluationsByStatus().size());
  }

  @Test
  void getStatsComputesAverages() {
    Evaluation eval =
        Evaluation.builder().id(UUID.randomUUID()).name("E").globalMaturity(3).build();
    PageRequest pr = PageRequest.of(0, 100, Sort.by("createdAt").descending());

    when(evalRepo.count()).thenReturn(2L);
    when(orgRepo.countByEnabledTrue()).thenReturn(1L);
    when(evalRepo.countByStatus(any())).thenReturn(0L);
    when(evalRepo.countByStatus(Evaluation.Status.DRAFT)).thenReturn(2L);
    when(planRepo.countByStatusNot(any())).thenReturn(5L);
    when(evalRepo.findAll(any(PageRequest.class))).thenReturn(new PageImpl<>(List.of(eval), pr, 1));

    DashboardStatsDto stats = service.getStats();

    assertEquals(2L, stats.totalEvaluations());
    assertEquals(1L, stats.activeOrganizations());
    assertEquals(3.0, stats.avgMaturityLevel());
    assertEquals(5L, stats.pendingImprovements());
    assertEquals(2L, stats.evaluationsByStatus().get("DRAFT"));
  }

  @Test
  void getStatsSkipsEvaluationsWithoutMaturity() {
    Evaluation noMaturity = Evaluation.builder().id(UUID.randomUUID()).name("E").build();
    PageRequest pr = PageRequest.of(0, 100, Sort.by("createdAt").descending());

    when(evalRepo.count()).thenReturn(1L);
    when(orgRepo.countByEnabledTrue()).thenReturn(0L);
    when(evalRepo.countByStatus(any())).thenReturn(0L);
    when(evalRepo.findAll(any(PageRequest.class)))
        .thenReturn(new PageImpl<>(List.of(noMaturity), pr, 1));

    DashboardStatsDto stats = service.getStats();

    assertEquals(0.0, stats.avgMaturityLevel());
  }

  // ---- Madurez por Función ----

  private final UUID orgA = UUID.randomUUID();
  private final UUID orgB = UUID.randomUUID();

  private static OffsetDateTime day(int day) {
    return OffsetDateTime.of(2026, 11, day, 12, 0, 0, 0, ZoneOffset.UTC);
  }

  private static EvaluationWithResults candidate(
      UUID id, String name, int day, UUID organizationId, String organizationName) {
    return new EvaluationWithResults(
        id, name, Evaluation.Status.IN_PROGRESS, day(day), null, organizationId, organizationName);
  }

  private EvaluationWithResults archived(UUID id, int day, OffsetDateTime approvedAt) {
    return new EvaluationWithResults(
        id, "Archivada", Evaluation.Status.ARCHIVED, day(day), approvedAt, orgA, "A");
  }

  private static MaturityResult result(UUID function, String name, UUID category, int level) {
    return MaturityResult.builder()
        .id(UUID.randomUUID())
        .functionId(function)
        .functionName(name)
        .categoryId(category)
        .subcategoryId(UUID.randomUUID())
        .currentLevel(level)
        .build();
  }

  private static List<MaturityResult> category(UUID function, String name, int... levels) {
    UUID category = UUID.randomUUID();
    return Arrays.stream(levels).mapToObj(l -> result(function, name, category, l)).toList();
  }

  @SafeVarargs
  private static List<MaturityResult> join(List<MaturityResult>... groups) {
    return Arrays.stream(groups).flatMap(List::stream).toList();
  }

  @Test
  void functionLevelIsTheDirectAverageOfItsSubcategoriesLikeTheSpreadsheet() {
    UUID evalId = UUID.randomUUID();
    UUID function = UUID.randomUUID();
    when(evalRepo.findWithMaturityResults())
        .thenReturn(List.of(candidate(evalId, "E", 1, orgA, "Org A")));
    // Categorías de distinto tamaño: (4 + 0 + 0 + 1) / 4 = 1,25. Promediar categorías daría 2,2.
    when(matRepo.findByEvaluationId(evalId))
        .thenReturn(
            join(category(function, "Proteger", 4), category(function, "Proteger", 0, 0, 1)));

    MaturityByFunctionViewDto view = service.getMaturityByFunction(null, null);

    assertEquals(1, view.functions().size());
    assertEquals(1.3, view.functions().get(0).level());
  }

  @Test
  void functionLevelRoundsHalfUpToOneDecimal() {
    UUID evalId = UUID.randomUUID();
    UUID function = UUID.randomUUID();
    when(evalRepo.findWithMaturityResults())
        .thenReturn(List.of(candidate(evalId, "E", 1, orgA, "Org A")));
    // 29 / 20 = 1,45.
    int[] levels = new int[20];
    java.util.Arrays.fill(levels, 1);
    java.util.Arrays.fill(levels, 0, 9, 2);
    when(matRepo.findByEvaluationId(evalId)).thenReturn(category(function, "Proteger", levels));

    assertEquals(1.5, service.getMaturityByFunction(null, null).functions().get(0).level());
  }

  @Test
  void archivedEvaluationsCountOnlyIfTheyWereApprovedBefore() {
    UUID discarded = UUID.randomUUID();
    UUID certified = UUID.randomUUID();
    when(evalRepo.findWithMaturityResults())
        .thenReturn(List.of(archived(discarded, 20, null), archived(certified, 10, day(15))));
    when(evalRepo.findOrganizationId(discarded)).thenReturn(Optional.of(orgA));

    MaturityByFunctionViewDto view = service.getMaturityByFunction(null, null);

    assertEquals(certified, view.evaluationId());
    assertEquals(
        List.of(certified),
        view.evaluations().stream().map(MaturityEvaluationOptionDto::id).toList());
    assertThrows(
        InvalidRequestException.class, () -> service.getMaturityByFunction(null, discarded));
  }

  @Test
  void functionsAtZeroAreReportedAndFollowTheCatalogOrder() {
    UUID evalId = UUID.randomUUID();
    UUID govern = UUID.randomUUID();
    UUID protect = UUID.randomUUID();
    when(evalRepo.findWithMaturityResults())
        .thenReturn(List.of(candidate(evalId, "E", 1, orgA, "Org A")));
    when(matRepo.findByEvaluationId(evalId))
        .thenReturn(join(category(protect, "Proteger", 0), category(govern, "Gobernar", 0)));
    when(functionRepo.findAllById(any()))
        .thenReturn(
            List.of(
                CatalogFunction.builder().id(protect).code("PR").name("P").sortOrder(3).build(),
                CatalogFunction.builder().id(govern).code("GV").name("G").sortOrder(1).build()));

    MaturityByFunctionViewDto view = service.getMaturityByFunction(null, null);

    assertEquals(
        List.of("GV", "PR"), view.functions().stream().map(MaturityByFunctionDto::code).toList());
    assertEquals(
        List.of(0.0, 0.0), view.functions().stream().map(MaturityByFunctionDto::level).toList());
  }

  @Test
  void defaultsToTheLatestEvaluationWithResultsAndOffersTheSelectors() {
    UUID latest = UUID.randomUUID();
    UUID older = UUID.randomUUID();
    UUID other = UUID.randomUUID();
    when(evalRepo.findWithMaturityResults())
        .thenReturn(
            List.of(
                candidate(latest, "Nueva", 20, orgB, "Zeta"),
                candidate(other, "Otra", 10, orgA, "Ábaco"),
                candidate(older, "Vieja", 5, orgB, "Zeta")));

    MaturityByFunctionViewDto view = service.getMaturityByFunction(null, null);

    assertEquals(latest, view.evaluationId());
    assertEquals("Nueva", view.evaluationName());
    assertEquals(orgB, view.organizationId());
    assertEquals("Zeta", view.organizationName());
    assertEquals(
        List.of("Ábaco", "Zeta"),
        view.organizations().stream().map(MaturityOrganizationOptionDto::name).toList());
    assertEquals(
        List.of(latest, older),
        view.evaluations().stream().map(MaturityEvaluationOptionDto::id).toList());
    verify(matRepo).findByEvaluationId(latest);
    // El panel nunca debe volver a tomar «la última creada», tenga o no resultados.
    verify(evalRepo, never()).findAll(any(PageRequest.class));
  }

  @Test
  void selectsTheLatestOfTheRequestedOrganizationOrTheRequestedEvaluation() {
    UUID latest = UUID.randomUUID();
    UUID ofA = UUID.randomUUID();
    UUID olderOfA = UUID.randomUUID();
    when(evalRepo.findWithMaturityResults())
        .thenReturn(
            List.of(
                candidate(latest, "Nueva", 20, orgB, "B"),
                candidate(ofA, "De A", 10, orgA, "A"),
                candidate(olderOfA, "Vieja de A", 5, orgA, "A")));
    when(evalRepo.findOrganizationId(olderOfA)).thenReturn(Optional.of(orgA));

    assertEquals(ofA, service.getMaturityByFunction(orgA, null).evaluationId());
    assertEquals(olderOfA, service.getMaturityByFunction(null, olderOfA).evaluationId());
    assertEquals(orgA, service.getMaturityByFunction(orgA, olderOfA).organizationId());
  }

  @Test
  void isEmptyWhenNoEvaluationHasResults() {
    when(evalRepo.findWithMaturityResults()).thenReturn(List.of());

    MaturityByFunctionViewDto view = service.getMaturityByFunction(null, null);

    assertNull(view.evaluationId());
    assertTrue(view.organizations().isEmpty());
    assertTrue(view.evaluations().isEmpty());
    assertTrue(view.functions().isEmpty());
    verifyNoInteractions(matRepo);
  }

  @Test
  void rejectsARequestedEvaluationWithoutResultsOrOfAnotherOrganization() {
    UUID evalId = UUID.randomUUID();
    when(evalRepo.findOrganizationId(evalId)).thenReturn(Optional.of(orgA));
    when(evalRepo.findWithMaturityResults()).thenReturn(List.of());

    assertThrows(InvalidRequestException.class, () -> service.getMaturityByFunction(null, evalId));
    assertThrows(InvalidRequestException.class, () -> service.getMaturityByFunction(orgB, evalId));
    assertThrows(
        ResourceNotFoundException.class,
        () -> service.getMaturityByFunction(null, UUID.randomUUID()));
    verifyNoInteractions(matRepo);
  }

  @Test
  void maturityByFunctionOnlyQueriesTheOrganizationsInScope() {
    when(currentUser.hasAllOrganizationsAccess()).thenReturn(false);
    when(currentUser.organizationIds()).thenReturn(Set.of(orgA));
    when(evalRepo.findWithMaturityResultsByOrganizationIds(Set.of(orgA)))
        .thenReturn(List.of(candidate(UUID.randomUUID(), "E", 1, orgA, "A")));

    assertEquals(orgA, service.getMaturityByFunction(null, null).organizationId());
    verify(evalRepo, never()).findWithMaturityResults();
  }

  @Test
  void maturityByFunctionIsEmptyWithoutOrganizations() {
    when(currentUser.hasAllOrganizationsAccess()).thenReturn(false);
    when(currentUser.organizationIds()).thenReturn(Set.of());

    assertTrue(service.getMaturityByFunction(null, null).organizations().isEmpty());
    verifyNoInteractions(evalRepo, matRepo);
  }

  @Test
  void maturityByFunctionRejectsAForeignOrganizationOrEvaluation() {
    UUID foreignEval = UUID.randomUUID();
    when(evalRepo.findOrganizationId(foreignEval)).thenReturn(Optional.of(orgB));
    doThrow(new AccessDeniedException("no")).when(currentUser).assertOrganizationAccess(orgB);

    assertThrows(AccessDeniedException.class, () -> service.getMaturityByFunction(orgB, null));
    assertThrows(
        AccessDeniedException.class, () -> service.getMaturityByFunction(null, foreignEval));
    // Pasar la propia organización junto a una evaluación ajena tampoco abre la puerta.
    assertThrows(
        AccessDeniedException.class, () -> service.getMaturityByFunction(orgA, foreignEval));
    verifyNoInteractions(matRepo);
  }

  // ---- Aislamiento por tenant / por organizaciones asignadas a un auditor ----

  @Test
  void getStatsScopesToOwnTenantForNonGlobalRole() {
    when(currentUser.isPrismaAdmin()).thenReturn(false);
    when(currentUser.hasAllOrganizationsAccess()).thenReturn(false);
    when(currentUser.isAuditor()).thenReturn(false);
    UUID tenantId = UUID.randomUUID();
    when(currentUser.organizationIds()).thenReturn(Set.of(tenantId));
    Set<UUID> ids = Set.of(tenantId);
    PageRequest pr = PageRequest.of(0, 100, Sort.by("createdAt").descending());

    when(evalRepo.countByOrganizationIdIn(ids)).thenReturn(3L);
    when(orgRepo.countByIdInAndEnabledTrue(ids)).thenReturn(1L);
    when(planRepo.countByEvaluation_Organization_IdInAndStatusNot(eq(ids), any())).thenReturn(2L);
    when(evalRepo.countByOrganizationIdInAndStatus(eq(ids), any())).thenReturn(0L);
    when(evalRepo.findByOrganizationIdInOrderByCreatedAtDesc(eq(ids), any(PageRequest.class)))
        .thenReturn(new PageImpl<>(List.of(), pr, 0));

    DashboardStatsDto stats = service.getStats();

    assertEquals(3L, stats.totalEvaluations());
    assertEquals(1L, stats.activeOrganizations());
    assertEquals(2L, stats.pendingImprovements());
    // Nunca debe caer a las variantes sin filtro (fuga de datos entre tenants).
    verify(evalRepo, never()).count();
    verify(orgRepo, never()).countByEnabledTrue();
    verify(evalRepo, never()).findAll(any(PageRequest.class));
  }

  @Test
  void getStatsScopesToUnionOfAuditorOrganizations() {
    when(currentUser.isPrismaAdmin()).thenReturn(false);
    when(currentUser.hasAllOrganizationsAccess()).thenReturn(false);
    when(currentUser.isAuditor()).thenReturn(true);
    UUID org1 = UUID.randomUUID();
    UUID org2 = UUID.randomUUID();
    Set<UUID> ids = Set.of(org1, org2);
    when(currentUser.organizationIds()).thenReturn(ids);
    PageRequest pr = PageRequest.of(0, 100, Sort.by("createdAt").descending());

    when(evalRepo.countByOrganizationIdIn(ids)).thenReturn(7L);
    when(orgRepo.countByIdInAndEnabledTrue(ids)).thenReturn(2L);
    when(planRepo.countByEvaluation_Organization_IdInAndStatusNot(eq(ids), any())).thenReturn(4L);
    when(evalRepo.countByOrganizationIdInAndStatus(eq(ids), any())).thenReturn(0L);
    when(evalRepo.findByOrganizationIdInOrderByCreatedAtDesc(eq(ids), any(PageRequest.class)))
        .thenReturn(new PageImpl<>(List.of(), pr, 0));

    DashboardStatsDto stats = service.getStats();

    assertEquals(7L, stats.totalEvaluations());
    assertEquals(2L, stats.activeOrganizations());
    assertEquals(4L, stats.pendingImprovements());
  }

  @Test
  void getStatsEmptyWhenAuditorHasNoOrganizationsAssigned() {
    when(currentUser.isPrismaAdmin()).thenReturn(false);
    when(currentUser.hasAllOrganizationsAccess()).thenReturn(false);
    when(currentUser.isAuditor()).thenReturn(true);
    when(currentUser.organizationIds()).thenReturn(Set.of());

    DashboardStatsDto stats = service.getStats();

    assertEquals(0L, stats.totalEvaluations());
    assertEquals(0L, stats.activeOrganizations());
    verifyNoInteractions(evalRepo, orgRepo, matRepo, planRepo);
  }
}
