package uy.edu.prisma.domain.entity;

import jakarta.persistence.*;
import java.time.OffsetDateTime;
import java.util.UUID;
import lombok.*;

/**
 * Comentario propio del Responsable de Organización sobre un control o una subcategoría de una
 * evaluación (exactamente uno de los dos). Es independiente de las observaciones y comentarios del
 * evaluador.
 */
@Entity
@Table(name = "evaluation_org_comments", schema = "prisma")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class EvaluationOrgComment {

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

  @Column(nullable = false, columnDefinition = "TEXT")
  private String comment;

  /** {@code null} si el usuario se eliminó; el nombre queda en {@link #authorName}. */
  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "author_id")
  private User author;

  @Column(name = "author_name", nullable = false)
  private String authorName;

  @Column(name = "created_at", nullable = false)
  @Builder.Default
  private OffsetDateTime createdAt = OffsetDateTime.now();

  /** {@code null} si nunca se editó. */
  @Column(name = "updated_at")
  private OffsetDateTime updatedAt;
}
