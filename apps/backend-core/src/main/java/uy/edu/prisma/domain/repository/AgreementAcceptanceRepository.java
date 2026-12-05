package uy.edu.prisma.domain.repository;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import uy.edu.prisma.domain.entity.AgreementAcceptance;

public interface AgreementAcceptanceRepository extends JpaRepository<AgreementAcceptance, UUID> {

  Optional<AgreementAcceptance> findByUserIdAndVersion(UUID userId, String version);

  // Se ejecuta en cada petición de una cuenta activa (ver AgreementGateFilter).
  boolean existsByUserIdAndVersion(UUID userId, String version);

  /**
   * Inserta la aceptación si no existe y devuelve cuántas filas agregó. {@code ON CONFLICT}: dos
   * pestañas que aceptan a la vez no deben terminar en error ni en dos entradas de bitácora.
   */
  @Modifying
  @Query(
      value =
          "INSERT INTO prisma.agreement_acceptances (user_id, version, content_sha256) "
              + "VALUES (:userId, :version, :sha256) ON CONFLICT (user_id, version) DO NOTHING",
      nativeQuery = true)
  int insertIfAbsent(
      @Param("userId") UUID userId,
      @Param("version") String version,
      @Param("sha256") String sha256);
}
