package uy.edu.prisma.domain.entity;

import jakarta.persistence.*;
import java.time.OffsetDateTime;
import java.util.UUID;
import lombok.*;

@Entity
@Table(name = "evaluation_responses", schema = "prisma")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class EvaluationResponse {

  @Id
  @GeneratedValue(strategy = GenerationType.UUID)
  private UUID id;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "evaluation_id", nullable = false)
  private Evaluation evaluation;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "control_id", nullable = false)
  private CatalogControl control;

  /**
   * Cumple / no cumple este control puntual -- el catálogo real es un checklist por control, no una
   * autoevaluación de madurez 1-5 (ver EvaluationService.calculateMaturity: la madurez de una
   * subcategoría se deriva de forma acumulativa a partir de estos booleanos).
   */
  @Column(nullable = false)
  @Builder.Default
  private Boolean compliant = false;

  @Column(columnDefinition = "TEXT")
  private String observations;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "responded_by")
  private User respondedBy;

  @Column(name = "responded_at", nullable = false)
  @Builder.Default
  private OffsetDateTime respondedAt = OffsetDateTime.now();

  /**
   * «No cumple» puesto automáticamente porque el Requisito ya no puede alcanzar el nivel de este
   * control (RF-EVA-05). Los campos {@code own*} conservan lo que había respondido una persona.
   */
  @Column(nullable = false)
  private boolean automatic;

  /** Solo con {@link #automatic}; {@code null} = el control no tenía respuesta. */
  @Column(name = "own_compliant")
  private Boolean ownCompliant;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "own_responded_by")
  private User ownRespondedBy;

  @Column(name = "own_responded_at")
  private OffsetDateTime ownRespondedAt;

  /** Respuesta dada por una persona, sin marca automática. */
  public EvaluationResponse(
      UUID id,
      Evaluation evaluation,
      CatalogControl control,
      Boolean compliant,
      String observations,
      User respondedBy,
      OffsetDateTime respondedAt) {
    this(
        id,
        evaluation,
        control,
        compliant,
        observations,
        respondedBy,
        respondedAt,
        false,
        null,
        null,
        null);
  }
}
