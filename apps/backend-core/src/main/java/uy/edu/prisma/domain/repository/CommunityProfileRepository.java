package uy.edu.prisma.domain.repository;

import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import uy.edu.prisma.domain.entity.CommunityProfile;
import uy.edu.prisma.domain.entity.Evaluation;

public interface CommunityProfileRepository extends JpaRepository<CommunityProfile, UUID> {

  List<CommunityProfile> findByCatalogVersionOrderByNameAsc(String catalogVersion);

  // Evaluaciones (de cualquier estado) que usan este perfil. Consulta propia en vez de un campo del
  // repositorio de evaluaciones para no acoplar CommunityProfileService a otro repositorio.
  @Query("SELECT COUNT(e) FROM Evaluation e WHERE e.communityProfile.id = :profileId")
  long countEvaluationsUsing(@Param("profileId") UUID profileId);

  // Cuáles de estos perfiles usa alguna evaluación, en cualquier estado.
  @Query(
      "SELECT DISTINCT e.communityProfile.id FROM Evaluation e WHERE e.communityProfile.id IN"
          + " :profileIds")
  List<UUID> findIdsInUse(@Param("profileIds") Collection<UUID> profileIds);

  // Evaluaciones cerradas (aprobadas o archivadas) que usan alguno de estos perfiles: son las
  // candidatas a bloquearlos. Cuáles bloquean lo decide ReportService.isReportable.
  @Query(
      "SELECT e FROM Evaluation e WHERE e.communityProfile.id IN :profileIds AND e.status IN"
          + " (uy.edu.prisma.domain.entity.Evaluation.Status.APPROVED,"
          + " uy.edu.prisma.domain.entity.Evaluation.Status.ARCHIVED)")
  List<Evaluation> findClosedEvaluationsUsing(@Param("profileIds") Collection<UUID> profileIds);

  // Bloqueos de fila que serializan la edición o el borrado de un perfil (escritura) con quien
  // empieza a usarlo (lectura): crear una evaluación con él, asignárselo o aprobarla. Sin ellos la
  // comprobación del cambio no ve la operación en curso y el cambio se aplica igual.
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT p FROM CommunityProfile p WHERE p.id = :id")
  Optional<CommunityProfile> findByIdForChange(@Param("id") UUID id);

  @Lock(LockModeType.PESSIMISTIC_READ)
  @Query("SELECT p FROM CommunityProfile p WHERE p.id = :id")
  Optional<CommunityProfile> findByIdForUse(@Param("id") UUID id);

  // Perfiles comunitarios armados sobre esa versión de catálogo (CommunityProfile.catalogVersion es
  // un string libre, no una FK, así que la integridad se valida a mano al borrar la versión).
  long countByCatalogVersion(String catalogVersion);
}
