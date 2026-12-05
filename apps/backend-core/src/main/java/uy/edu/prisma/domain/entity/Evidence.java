package uy.edu.prisma.domain.entity;

import jakarta.persistence.*;
import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import lombok.*;

@Entity
@Table(name = "evidence", schema = "prisma")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Evidence {

  public enum ScanStatus {
    CLEAN,
    QUARANTINED,
    INFECTED
  }

  /**
   * Estado de la indexación para el asistente de IA (C7): en cola, indexando, indexada, con error
   * (se puede reintentar) o no indexable (ZIP, imágenes, en cuarentena, infectada).
   */
  public enum IndexStatus {
    QUEUED,
    INDEXING,
    INDEXED,
    ERROR,
    NOT_INDEXABLE
  }

  @Id
  @GeneratedValue(strategy = GenerationType.UUID)
  private UUID id;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "evaluation_id", nullable = false)
  private Evaluation evaluation;

  /**
   * Controles que respalda el archivo (el archivo se guarda una sola vez). Vacío = evidencia sin
   * control asignado (global). Los controles se comparan por id: ver {@link #isLinkedTo}.
   */
  @ManyToMany(fetch = FetchType.LAZY)
  @JoinTable(
      name = "evidence_controls",
      schema = "prisma",
      joinColumns = @JoinColumn(name = "evidence_id"),
      inverseJoinColumns = @JoinColumn(name = "control_id"))
  @Builder.Default
  private Set<CatalogControl> controls = new HashSet<>();

  @Column(name = "file_name", nullable = false, length = 255)
  private String fileName;

  @Column(name = "file_size", nullable = false)
  @Builder.Default
  private Long fileSize = 0L;

  @Column(name = "file_type", length = 100)
  private String fileType;

  @Column(name = "storage_key", nullable = false, length = 500)
  private String storageKey;

  @Column(name = "file_hash", length = 64)
  private String fileHash;

  @ManyToOne(fetch = FetchType.LAZY)
  @JoinColumn(name = "uploaded_by")
  private User uploadedBy;

  @Column(name = "uploaded_at", nullable = false, updatable = false)
  @Builder.Default
  private OffsetDateTime uploadedAt = OffsetDateTime.now();

  @Column(columnDefinition = "TEXT")
  private String description;

  @Enumerated(EnumType.STRING)
  @Column(name = "scan_status", nullable = false, length = 20)
  @Builder.Default
  private ScanStatus scanStatus = ScanStatus.CLEAN;

  @Column(name = "ai_indexed", nullable = false)
  @Builder.Default
  private boolean aiIndexed = false;

  @Enumerated(EnumType.STRING)
  @Column(name = "index_status", nullable = false, length = 20)
  @Builder.Default
  private IndexStatus indexStatus = IndexStatus.NOT_INDEXABLE;

  /** Por qué falló o por qué no se indexa (para mostrarlo en pantalla). */
  @Column(name = "index_error", columnDefinition = "TEXT")
  private String indexError;

  @Column(name = "indexed_at")
  private OffsetDateTime indexedAt;

  /** Sin ningún control asignado: sus fragmentos entran en las citas de cualquier control. */
  public boolean isUnassigned() {
    return controls.isEmpty();
  }

  public boolean isLinkedTo(UUID controlId) {
    return controls.stream().anyMatch(c -> c.getId().equals(controlId));
  }

  /**
   * Controles que el archivo respalda hoy. Los vínculos de una evidencia en cuarentena quedan
   * pendientes (se guardan y toman efecto si el antivirus la libera) y los de una rechazada no
   * tienen efecto.
   */
  public Set<CatalogControl> supportedControls() {
    return scanStatus == ScanStatus.CLEAN ? Collections.unmodifiableSet(controls) : Set.of();
  }

  /** Controles vinculados, ordenados por código (para listados y reportes). */
  public List<CatalogControl> controlsByCode() {
    return controls.stream()
        .sorted(
            Comparator.comparing(CatalogControl::getCode, Comparator.nullsLast(String::compareTo)))
        .toList();
  }
}
