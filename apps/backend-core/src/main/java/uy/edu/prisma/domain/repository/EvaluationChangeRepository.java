package uy.edu.prisma.domain.repository;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import uy.edu.prisma.domain.entity.EvaluationChange;

public interface EvaluationChangeRepository extends JpaRepository<EvaluationChange, UUID> {

  /** Cambios de respuestas (no de comentarios) de una evaluación, en orden cronológico. */
  List<EvaluationChange> findByEvaluationIdAndControlIsNotNullOrderByChangedAtAsc(
      UUID evaluationId);

  /**
   * Cambios que todavía no figuran en la bitácora, en orden cronológico. Bloquea las filas: dos
   * guardados manuales simultáneos no registran dos veces lo mismo.
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query(
      "SELECT c FROM EvaluationChange c"
          + " WHERE c.evaluation.id = :evaluationId AND c.recordedAt IS NULL"
          + " ORDER BY c.changedAt")
  List<EvaluationChange> findPendingForUpdate(@Param("evaluationId") UUID evaluationId);
}
