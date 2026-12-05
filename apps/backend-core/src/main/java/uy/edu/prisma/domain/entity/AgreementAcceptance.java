package uy.edu.prisma.domain.entity;

import jakarta.persistence.*;
import java.time.OffsetDateTime;
import java.util.UUID;
import lombok.*;

/**
 * Constancia de que un usuario aceptó una versión de los términos de uso y la política de
 * privacidad. {@code userId} no es una relación: la fila sobrevive a la eliminación del usuario
 * (ver V54).
 */
@Entity
@Table(name = "agreement_acceptances", schema = "prisma")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AgreementAcceptance {

  @Id
  @GeneratedValue(strategy = GenerationType.UUID)
  private UUID id;

  @Column(name = "user_id", nullable = false)
  private UUID userId;

  @Column(nullable = false, length = 20)
  private String version;

  @Column(name = "content_sha256", nullable = false, length = 64)
  private String contentSha256;

  @Column(name = "accepted_at", nullable = false, updatable = false)
  @Builder.Default
  private OffsetDateTime acceptedAt = OffsetDateTime.now();
}
