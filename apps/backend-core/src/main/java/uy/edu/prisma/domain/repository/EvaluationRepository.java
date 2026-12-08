package uy.edu.prisma.domain.repository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import uy.edu.prisma.domain.entity.Evaluation;

public interface EvaluationRepository extends JpaRepository<Evaluation, UUID> {

  List<Evaluation> findAllByStatus(Evaluation.Status status);

  /**
   * La evaluación con la fila bloqueada hasta el fin de la transacción: serializa los guardados de
   * respuestas de una misma evaluación (ver EvaluationSaveService).
   */
  @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT e FROM Evaluation e WHERE e.id = :id")
  java.util.Optional<Evaluation> findByIdForUpdate(@Param("id") UUID id);

  /** Solo la organización de la evaluación, sin cargar la entidad ni sus relaciones. */
  @Query("SELECT e.organization.id FROM Evaluation e WHERE e.id = :id")
  java.util.Optional<UUID> findOrganizationId(@Param("id") UUID id);

  Page<Evaluation> findByOrganizationIdAndStatusOrderByCreatedAtDesc(
      UUID organizationId, Evaluation.Status status, Pageable pageable);

  Page<Evaluation> findByOrganizationIdOrderByCreatedAtDesc(UUID organizationId, Pageable pageable);

  Page<Evaluation> findByStatusOrderByCreatedAtDesc(Evaluation.Status status, Pageable pageable);

  Page<Evaluation> findAllByOrderByCreatedAtDesc(Pageable pageable);

  // Variantes "sin ese estado": el listado por defecto oculta las archivadas (ver
  // EvaluationService.list) -- se las consulta explícitamente filtrando por estado ARCHIVED.
  Page<Evaluation> findByStatusNotOrderByCreatedAtDesc(Evaluation.Status status, Pageable pageable);

  Page<Evaluation> findByOrganizationIdAndStatusNotOrderByCreatedAtDesc(
      UUID organizationId, Evaluation.Status status, Pageable pageable);

  Page<Evaluation> findByOrganizationIdInAndStatusNotOrderByCreatedAtDesc(
      Collection<UUID> organizationIds, Evaluation.Status status, Pageable pageable);

  // De estos ids, los que YA tienen algún dato colgando (respuestas, evidencias, observaciones,
  // planes o resultados de madurez): esas evaluaciones no se pueden borrar. Una sola consulta para
  // toda la página de la lista, en vez de cinco conteos por fila.
  @Query(
      "SELECT e.id FROM Evaluation e WHERE e.id IN :ids AND ("
          + "EXISTS (SELECT 1 FROM EvaluationResponse r WHERE r.evaluation.id = e.id) OR "
          + "EXISTS (SELECT 1 FROM Evidence v WHERE v.evaluation.id = e.id) OR "
          + "EXISTS (SELECT 1 FROM AuditObservation o WHERE o.evaluation.id = e.id) OR "
          + "EXISTS (SELECT 1 FROM ImprovementPlan p WHERE p.evaluation.id = e.id) OR "
          + "EXISTS (SELECT 1 FROM MaturityResult m WHERE m.evaluation.id = e.id))")
  List<UUID> findIdsWithData(@Param("ids") Collection<UUID> ids);

  // De estos ids, los que tienen comentarios que no escribió el usuario: del evaluador (por
  // subcategoría) o de otra persona como comentario del responsable. Quien no puede modificarlos
  // tampoco puede llevárselos borrando la evaluación.
  @Query(
      "SELECT e.id FROM Evaluation e WHERE e.id IN :ids AND ("
          + "EXISTS (SELECT 1 FROM EvaluationSubcategoryComment s WHERE s.evaluation.id = e.id) OR "
          + "EXISTS (SELECT 1 FROM EvaluationOrgComment g WHERE g.evaluation.id = e.id"
          + " AND (g.author IS NULL OR g.author.id <> :userId)))")
  List<UUID> findIdsWithCommentsOfOthers(
      @Param("ids") Collection<UUID> ids, @Param("userId") UUID userId);

  // RF-VIZ-07 (PRI-321): evaluaciones de UNA organizacion en ciertos estados (la tendencia usa
  // las aprobadas y archivadas; MaturityTrendService descarta las archivadas sin aprobar).
  List<Evaluation> findByOrganizationIdAndStatusIn(
      UUID organizationId, Collection<Evaluation.Status> statuses);

  long countByStatus(Evaluation.Status status);

  long countByOrganizationId(UUID organizationId);

  long countByOrganizationIdAndStatus(UUID organizationId, Evaluation.Status status);

  // Variantes "In" para AUDITOR: a diferencia de los roles acotados a un único tenant, un auditor
  // puede tener varias organizaciones asignadas a la vez (ver CurrentUserService), así que listar
  // "todo lo que puede ver" sin un organizationId puntual necesita filtrar por el conjunto entero.
  Page<Evaluation> findByOrganizationIdInOrderByCreatedAtDesc(
      Collection<UUID> organizationIds, Pageable pageable);

  Page<Evaluation> findByOrganizationIdInAndStatusOrderByCreatedAtDesc(
      Collection<UUID> organizationIds, Evaluation.Status status, Pageable pageable);

  long countByOrganizationIdIn(Collection<UUID> organizationIds);

  long countByOrganizationIdInAndStatus(Collection<UUID> organizationIds, Evaluation.Status status);

  // Usado por CatalogService.deleteVersion para no dejar evaluaciones huérfanas apuntando a una
  // versión de catálogo que ya no existe: Evaluation.catalogVersion es un string libre, no una FK
  // hacia CatalogVersion, así que la integridad referencial hay que garantizarla acá a mano -- la
  // base no la impone.
  // Datos que cuelgan de una evaluación con ON DELETE CASCADE: borrarla los destruiría en silencio
  // (y dejaría archivos huérfanos en el almacenamiento), así que EvaluationService.delete solo la
  // permite
  // cuando todos estos conteos son 0.
  @Query("SELECT COUNT(r) FROM EvaluationResponse r WHERE r.evaluation.id = :evaluationId")
  long countResponses(@Param("evaluationId") UUID evaluationId);

  @Query("SELECT COUNT(e) FROM Evidence e WHERE e.evaluation.id = :evaluationId")
  long countEvidence(@Param("evaluationId") UUID evaluationId);

  @Query("SELECT COUNT(o) FROM AuditObservation o WHERE o.evaluation.id = :evaluationId")
  long countAuditObservations(@Param("evaluationId") UUID evaluationId);

  @Query("SELECT COUNT(p) FROM ImprovementPlan p WHERE p.evaluation.id = :evaluationId")
  long countImprovementPlans(@Param("evaluationId") UUID evaluationId);

  @Query("SELECT COUNT(m) FROM MaturityResult m WHERE m.evaluation.id = :evaluationId")
  long countMaturityResults(@Param("evaluationId") UUID evaluationId);

  boolean existsByCatalogVersion(String catalogVersion);

  // Panel, «Madurez por Función»: solo las evaluaciones con resultados calculados. Calcular sin
  // ninguna respuesta deja las filas en 0 y globalMaturity en null: eso no es un resultado. Qué
  // archivadas cuentan lo decide DashboardService.
  String WITH_MATURITY_RESULTS =
      "SELECT new uy.edu.prisma.domain.repository.EvaluationWithResults("
          + "e.id, e.name, e.status, e.createdAt, e.approvedAt, o.id, o.name) "
          + "FROM Evaluation e JOIN e.organization o "
          + "WHERE e.globalMaturity IS NOT NULL "
          + "AND EXISTS (SELECT 1 FROM MaturityResult m WHERE m.evaluation.id = e.id)";

  String NEWEST_FIRST = " ORDER BY e.createdAt DESC, e.id";

  @Query(WITH_MATURITY_RESULTS + NEWEST_FIRST)
  List<EvaluationWithResults> findWithMaturityResults();

  @Query(WITH_MATURITY_RESULTS + " AND o.id IN :organizationIds" + NEWEST_FIRST)
  List<EvaluationWithResults> findWithMaturityResultsByOrganizationIds(
      @Param("organizationIds") Collection<UUID> organizationIds);
}
