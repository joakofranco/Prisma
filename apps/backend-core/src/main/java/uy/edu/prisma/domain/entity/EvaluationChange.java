package uy.edu.prisma.domain.entity;

import jakarta.persistence.*;
import java.time.OffsetDateTime;
import java.util.UUID;
import lombok.*;

/**
 * Un cambio real de la autoevaluación: la respuesta de un control o el comentario de una
 * subcategoría (exactamente uno de los dos). Alimenta la gráfica de avance y el detalle de la
 * bitácora de cada guardado manual.
 */
@Entity
@Table(name = "evaluation_change_history", schema = "prisma")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class EvaluationChange {

  @Id
  @GeneratedValue(strategy = GenerationType.UUID)
  private UUID id;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "evaluation_id", nullable = false)
  private Evaluation evaluation;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "control_id")
  private CatalogControl control;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "subcategory_id")
  private CatalogSubcategory subcategory;

  /** Solo para controles; {@code null} = el control no tenía respuesta (o dejó de tenerla). */
  @Column(name = "previous_compliant")
  private Boolean previousCompliant;

  private Boolean compliant;

  @Column(name = "previous_text", columnDefinition = "TEXT")
  private String previousText;

  @Column(name = "new_text", columnDefinition = "TEXT")
  private String newText;

  @Column(name = "previous_changed_by")
  private UUID previousChangedBy;

  @Column(name = "previous_changed_at")
  private OffsetDateTime previousChangedAt;

  @Column(name = "changed_by")
  private UUID changedBy;

  @Column(name = "changed_at", nullable = false)
  @Builder.Default
  private OffsetDateTime changedAt = OffsetDateTime.now();

  /** Lo produjo la marca automática por Requisito (RF-EVA-05). */
  @Column(nullable = false)
  private boolean automatic;

  /** {@code null} mientras el cambio no figura en ninguna entrada de la bitácora. */
  @Column(name = "recorded_at")
  private OffsetDateTime recordedAt;
}
