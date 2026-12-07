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

  /** Por qué el antivirus no puede revisar un archivo entero: cambia el consejo que se da. */
  public enum NotAnalyzableCause {
    /** Supera los límites del análisis (tamaño al descomprimir, cantidad o anidamiento). */
    LIMITS,
    /** Tiene contenido cifrado o protegido con contraseña o restricciones de permisos. */
    ENCRYPTED,
    /** Tiene un comprimido que no se puede abrir (método de compresión no admitido o dañado). */
    UNREADABLE
  }

  /** Comienzo del motivo guardado cuando el antivirus no puede revisar el archivo entero. */
  public static final String NOT_ANALYZABLE_REASON =
      "En cuarentena: el antivirus no puede analizar el archivo entero";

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

  // Cómo sigue el motivo según la causa: de ahí se vuelve a leer (no hay columna propia).
  private static final String LIMITS_REASON = " (supera el límite ";
  private static final String ENCRYPTED_REASON = " (tiene contenido cifrado o protegido: ";
  private static final String UNREADABLE_REASON = " (tiene un comprimido que no se puede abrir: ";

  /**
   * En cuarentena porque el antivirus no puede revisarla entera (y no porque falte analizarla). Se
   * reconoce por el motivo guardado en {@code indexError}.
   */
  public boolean isNotAnalyzable() {
    return scanStatus == ScanStatus.QUARANTINED
        && indexError != null
        && indexError.startsWith(NOT_ANALYZABLE_REASON);
  }

  /** La causa guardada, o {@code null} si el antivirus no la declaró «no analizable». */
  public NotAnalyzableCause notAnalyzableCause() {
    if (!isNotAnalyzable()) {
      return null;
    }
    String rest = indexError.substring(NOT_ANALYZABLE_REASON.length());
    if (rest.startsWith(ENCRYPTED_REASON)) {
      return NotAnalyzableCause.ENCRYPTED;
    }
    return rest.startsWith(UNREADABLE_REASON)
        ? NotAnalyzableCause.UNREADABLE
        : NotAnalyzableCause.LIMITS;
  }

  /**
   * Deja registrado por qué el antivirus no puede revisar el archivo entero. {@code detail} es el
   * límite superado, el formato cifrado o lo que no se puede abrir. No cambia {@code scanStatus}.
   */
  public void markNotAnalyzable(NotAnalyzableCause cause, String detail) {
    indexStatus = IndexStatus.NOT_INDEXABLE;
    aiIndexed = false;
    String why =
        switch (cause) {
          case LIMITS -> LIMITS_REASON;
          case ENCRYPTED -> ENCRYPTED_REASON;
          case UNREADABLE -> UNREADABLE_REASON;
        };
    String advice =
        switch (cause) {
          case LIMITS -> "suba un archivo más chico o dividido en partes.";
          case ENCRYPTED ->
              "suba una copia sin contraseña ni cifrado (en un PDF, tampoco con restricciones de"
                  + " impresión, copia o edición).";
          case UNREADABLE ->
              "vuelva a comprimir los archivos en un ZIP común (método Deflate, sin ZIP64) y súbalos.";
        };
    indexError =
        NOT_ANALYZABLE_REASON + why + detail + "). No se puede usar: elimínela y " + advice;
  }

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
