package uy.edu.prisma.application;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.Collator;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uy.edu.prisma.domain.entity.*;
import uy.edu.prisma.domain.exception.InvalidRequestException;
import uy.edu.prisma.domain.exception.ResourceNotFoundException;
import uy.edu.prisma.domain.repository.*;
import uy.edu.prisma.web.dto.Dto.DashboardStatsDto;
import uy.edu.prisma.web.dto.Dto.MaturityByFunctionDto;
import uy.edu.prisma.web.dto.Dto.MaturityByFunctionViewDto;
import uy.edu.prisma.web.dto.Dto.MaturityEvaluationOptionDto;
import uy.edu.prisma.web.dto.Dto.MaturityOrganizationOptionDto;

@Service
@Transactional(readOnly = true)
public class DashboardService {

  private final EvaluationRepository evalRepo;
  private final OrganizationRepository orgRepo;
  private final MaturityResultRepository matRepo;
  private final ImprovementPlanRepository planRepo;
  private final CatalogFunctionRepository functionRepo;
  private final CurrentUserService currentUser;

  public DashboardService(
      EvaluationRepository evalRepo,
      OrganizationRepository orgRepo,
      MaturityResultRepository matRepo,
      ImprovementPlanRepository planRepo,
      CatalogFunctionRepository functionRepo,
      CurrentUserService currentUser) {
    this.evalRepo = evalRepo;
    this.orgRepo = orgRepo;
    this.matRepo = matRepo;
    this.planRepo = planRepo;
    this.functionRepo = functionRepo;
    this.currentUser = currentUser;
  }

  // Para roles acotados a un tenant, TODAS las metricas se restringen a su propia organizacion.
  // Antes esto era global para cualquier usuario autenticado: un ORG_RESPONSIBLE veia conteos y
  // el widget de "Madurez por Funcion" de la evaluacion mas reciente de CUALQUIER organizacion,
  // no la propia (leak de datos entre tenants).
  //
  // orgIds == null: sin restriccion (PRISMA_ADMIN y el evaluador general). Un Set (con uno o mas
  // elementos): AUDITOR ve la union de las organizaciones que tiene asignadas (antes era global
  // igual que PRISMA_ADMIN -- veia metricas de TODAS las organizaciones sin importar cuales le
  // tocaba auditar); el resto de los roles ve exactamente su propio tenant (un set de un
  // elemento). Un Set vacio (auditor sin organizaciones asignadas, o usuario sin tenant) no
  // consulta nada: no hay "sin restriccion" implicito para ellos.
  private Set<UUID> scope() {
    return currentUser.hasAllOrganizationsAccess() ? null : currentUser.organizationIds();
  }

  public DashboardStatsDto getStats() {
    Set<UUID> orgIds = scope();
    if (orgIds != null && orgIds.isEmpty()) {
      return new DashboardStatsDto(0, 0, 0.0, 0, new LinkedHashMap<>());
    }

    // Las archivadas (descartadas / cerradas) no cuentan en el total ni en los promedios, igual que
    // se ocultan por defecto en la lista de evaluaciones.
    long archived =
        orgIds == null
            ? evalRepo.countByStatus(Evaluation.Status.ARCHIVED)
            : evalRepo.countByOrganizationIdInAndStatus(orgIds, Evaluation.Status.ARCHIVED);
    long totalEvals =
        (orgIds == null ? evalRepo.count() : evalRepo.countByOrganizationIdIn(orgIds)) - archived;
    long activeOrgs =
        orgIds == null ? orgRepo.countByEnabledTrue() : orgRepo.countByIdInAndEnabledTrue(orgIds);
    long pendingImprovements =
        orgIds == null
            ? planRepo.countByStatusNot(ImprovementPlan.PlanStatus.COMPLETED)
            : planRepo.countByEvaluation_Organization_IdInAndStatusNot(
                orgIds, ImprovementPlan.PlanStatus.COMPLETED);

    Map<String, Long> statusMap = new LinkedHashMap<>();
    for (Evaluation.Status s : Evaluation.Status.values()) {
      statusMap.put(
          s.name(),
          orgIds == null
              ? evalRepo.countByStatus(s)
              : evalRepo.countByOrganizationIdInAndStatus(orgIds, s));
    }

    // Get latest evaluations with maturity results to compute averages
    org.springframework.data.domain.Pageable recentPage =
        org.springframework.data.domain.PageRequest.of(
            0, 100, org.springframework.data.domain.Sort.by("createdAt").descending());
    List<Evaluation> recentEvals =
        (orgIds == null
                ? evalRepo.findAll(recentPage)
                : evalRepo.findByOrganizationIdInOrderByCreatedAtDesc(orgIds, recentPage))
            .getContent().stream()
                .filter(e -> e.getStatus() != Evaluation.Status.ARCHIVED)
                .toList();

    double avgMaturity =
        recentEvals.stream()
            .filter(e -> e.getGlobalMaturity() != null)
            .mapToInt(Evaluation::getGlobalMaturity)
            .average()
            .orElse(0.0);

    return new DashboardStatsDto(
        totalEvals, activeOrgs, avgMaturity, pendingImprovements, statusMap);
  }

  /**
   * Tarjeta «Madurez por Función». Sin parámetros muestra la evaluación más reciente (por fecha de
   * creación) que tiene resultados calculados dentro del alcance del usuario; con {@code
   * organizationId}, la más reciente de esa organización; con {@code evaluationId}, esa. Pedir
   * datos de una organización fuera del alcance responde 403.
   */
  public MaturityByFunctionViewDto getMaturityByFunction(UUID organizationId, UUID evaluationId) {
    if (organizationId != null) {
      currentUser.assertOrganizationAccess(organizationId);
    }
    if (evaluationId != null) {
      assertRequestedEvaluation(organizationId, evaluationId);
    }

    List<EvaluationWithResults> candidates = candidates(scope());

    EvaluationWithResults selected;
    if (evaluationId != null) {
      selected =
          candidates.stream()
              .filter(c -> c.id().equals(evaluationId))
              .findFirst()
              .orElseThrow(
                  () ->
                      new InvalidRequestException(
                          "La evaluación no tiene resultados de madurez para mostrar"));
    } else {
      selected =
          candidates.stream()
              .filter(c -> organizationId == null || c.organizationId().equals(organizationId))
              .findFirst()
              .orElse(null);
    }

    List<MaturityOrganizationOptionDto> organizations = organizationOptions(candidates);
    if (selected == null) {
      return new MaturityByFunctionViewDto(
          null, null, null, null, organizations, List.of(), List.of());
    }
    UUID selectedOrganization = selected.organizationId();
    List<MaturityEvaluationOptionDto> evaluations =
        candidates.stream()
            .filter(c -> c.organizationId().equals(selectedOrganization))
            .map(
                c ->
                    new MaturityEvaluationOptionDto(
                        c.id(), c.name(), c.status().name(), c.createdAt()))
            .toList();
    return new MaturityByFunctionViewDto(
        selectedOrganization,
        selected.organizationName(),
        selected.id(),
        selected.name(),
        organizations,
        evaluations,
        maturityByFunction(matRepo.findByEvaluationId(selected.id())));
  }

  /**
   * Evaluaciones con resultados dentro del alcance, de la más nueva a la más vieja. De las
   * archivadas solo cuentan las que se aprobaron antes, con el mismo criterio que los reportes.
   */
  private List<EvaluationWithResults> candidates(Set<UUID> orgIds) {
    if (orgIds != null && orgIds.isEmpty()) {
      return List.of();
    }
    List<EvaluationWithResults> withResults =
        orgIds == null
            ? evalRepo.findWithMaturityResults()
            : evalRepo.findWithMaturityResultsByOrganizationIds(orgIds);
    return withResults.stream()
        .filter(
            c ->
                c.status() != Evaluation.Status.ARCHIVED
                    || ReportService.isReportable(c.status(), c.approvedAt()))
        .toList();
  }

  private void assertRequestedEvaluation(UUID organizationId, UUID evaluationId) {
    UUID owner =
        evalRepo
            .findOrganizationId(evaluationId)
            .orElseThrow(() -> new ResourceNotFoundException("Evaluación", evaluationId));
    currentUser.assertOrganizationAccess(owner);
    if (organizationId != null && !organizationId.equals(owner)) {
      throw new InvalidRequestException("La evaluación no pertenece a la organización indicada");
    }
  }

  private static List<MaturityOrganizationOptionDto> organizationOptions(
      List<EvaluationWithResults> candidates) {
    Map<UUID, String> names = new LinkedHashMap<>();
    candidates.forEach(c -> names.putIfAbsent(c.organizationId(), c.organizationName()));
    Collator collator = Collator.getInstance(Locale.forLanguageTag("es-UY"));
    return names.entrySet().stream()
        .map(e -> new MaturityOrganizationOptionDto(e.getKey(), e.getValue()))
        .sorted(Comparator.comparing(MaturityOrganizationOptionDto::name, collator::compare))
        .toList();
  }

  /**
   * Madurez de cada función como la calculan la planilla de AGESIC, el detalle de la evaluación,
   * los reportes y el comparativo: promedio directo de los niveles de sus subcategorías.
   */
  private List<MaturityByFunctionDto> maturityByFunction(List<MaturityResult> results) {
    Map<UUID, List<MaturityResult>> byFunction =
        results.stream().collect(Collectors.groupingBy(MaturityResult::getFunctionId));
    Map<UUID, CatalogFunction> catalog =
        functionRepo.findAllById(byFunction.keySet()).stream()
            .collect(Collectors.toMap(CatalogFunction::getId, Function.identity()));

    // Orden del catálogo (GV, ID, PR, ...); si una función ya no está, va al final.
    Comparator<MaturityByFunctionDto> catalogOrder =
        Comparator.comparing(
            (MaturityByFunctionDto f) -> {
              CatalogFunction function = catalog.get(f.functionId());
              return function != null ? function.getSortOrder() : Integer.MAX_VALUE;
            });
    return byFunction.entrySet().stream()
        .map(
            e -> {
              CatalogFunction function = catalog.get(e.getKey());
              return new MaturityByFunctionDto(
                  e.getKey(),
                  function != null ? function.getCode() : null,
                  e.getValue().get(0).getFunctionName(),
                  averageLevel(e.getValue()));
            })
        .sorted(catalogOrder.thenComparing(MaturityByFunctionDto::name))
        .toList();
  }

  private static double averageLevel(List<MaturityResult> subcategories) {
    long sum = subcategories.stream().mapToInt(MaturityResult::getCurrentLevel).sum();
    return BigDecimal.valueOf(sum)
        .divide(BigDecimal.valueOf(subcategories.size()), 1, RoundingMode.HALF_UP)
        .doubleValue();
  }
}
