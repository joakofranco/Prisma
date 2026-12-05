package uy.edu.prisma.domain.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import uy.edu.prisma.domain.entity.Evidence;

public interface EvidenceRepository extends JpaRepository<Evidence, UUID> {

  List<Evidence> findByEvaluationIdOrderByUploadedAtDesc(UUID evaluationId);

  List<Evidence> findByScanStatusOrderByUploadedAtAsc(Evidence.ScanStatus scanStatus);

  long countByScanStatus(Evidence.ScanStatus scanStatus);

  long countByScanStatusAndIndexErrorStartingWith(Evidence.ScanStatus scanStatus, String reason);

  Optional<Evidence> findFirstByScanStatusOrderByUploadedAtAsc(Evidence.ScanStatus scanStatus);

  void deleteByEvaluationId(UUID evaluationId);

  /** Controles de la evaluación que tienen evidencia ya indexada (para precalcular sus citas). */
  @Query(
      "SELECT DISTINCT c.id FROM Evidence e JOIN e.controls c WHERE e.evaluation.id = :evaluationId"
          + " AND e.indexStatus = uy.edu.prisma.domain.entity.Evidence.IndexStatus.INDEXED")
  List<UUID> findIndexedControlIds(@Param("evaluationId") UUID evaluationId);

  /** Evidencias de la evaluación vinculadas al control. */
  @Query(
      "SELECT e.id FROM Evidence e JOIN e.controls c WHERE e.evaluation.id = :evaluationId AND c.id"
          + " = :controlId")
  List<UUID> findIdsLinkedToControl(
      @Param("evaluationId") UUID evaluationId, @Param("controlId") UUID controlId);

  /** Evidencias de la evaluación sin ningún control asignado (globales). */
  @Query(
      "SELECT e.id FROM Evidence e WHERE e.evaluation.id = :evaluationId AND e.controls IS EMPTY")
  List<UUID> findUnassignedIds(@Param("evaluationId") UUID evaluationId);
}
