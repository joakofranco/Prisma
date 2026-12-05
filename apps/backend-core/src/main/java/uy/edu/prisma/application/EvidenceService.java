package uy.edu.prisma.application;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import uy.edu.prisma.config.ObjectStorageConfig.StorageProperties;
import uy.edu.prisma.domain.entity.CatalogControl;
import uy.edu.prisma.domain.entity.Evaluation;
import uy.edu.prisma.domain.entity.Evidence;
import uy.edu.prisma.domain.entity.UserRole;
import uy.edu.prisma.domain.exception.AiUnavailableException;
import uy.edu.prisma.domain.exception.ConflictException;
import uy.edu.prisma.domain.exception.InvalidRequestException;
import uy.edu.prisma.domain.exception.MalwareDetectedException;
import uy.edu.prisma.domain.exception.ResourceNotFoundException;
import uy.edu.prisma.domain.repository.CatalogControlRepository;
import uy.edu.prisma.domain.repository.EvaluationRepository;
import uy.edu.prisma.domain.repository.EvaluationResponseRepository;
import uy.edu.prisma.domain.repository.EvidenceRepository;
import uy.edu.prisma.infrastructure.AiEvidenceClient;
import uy.edu.prisma.infrastructure.ClamAvClient;
import uy.edu.prisma.web.dto.Dto.EvidenceCitationDto;
import uy.edu.prisma.web.dto.Dto.EvidenceControlDto;
import uy.edu.prisma.web.dto.Dto.EvidenceDto;
import uy.edu.prisma.web.dto.Dto.UploadEvidenceResponseDto;

@Service
@Transactional
public class EvidenceService {

  private static final Logger log = LoggerFactory.getLogger(EvidenceService.class);
  private static final Duration PRESIGNED_EXPIRY = Duration.ofSeconds(900);

  private final EvidenceRepository evidenceRepo;
  private final EvaluationRepository evaluationRepo;
  private final CatalogControlRepository controlRepo;
  private final S3Client s3Client;
  private final S3Presigner internalPresigner;
  private final StorageProperties storageProperties;
  private final CurrentUserService currentUser;
  private final AiEvidenceClient aiClient;
  private final EvidenceFileValidator fileValidator;
  private final ClamAvClient clamAv;
  private final AuditLogService auditLog;
  private final EvidenceIndexService indexService;
  private final EvidenceCitationStore citationStore;
  private final EvaluationResponseRepository responseRepo;

  public EvidenceService(
      EvidenceRepository evidenceRepo,
      EvaluationRepository evaluationRepo,
      CatalogControlRepository controlRepo,
      S3Client s3Client,
      @Qualifier("internalPresigner") S3Presigner internalPresigner,
      StorageProperties storageProperties,
      CurrentUserService currentUser,
      AiEvidenceClient aiClient,
      EvidenceFileValidator fileValidator,
      ClamAvClient clamAv,
      AuditLogService auditLog,
      EvidenceIndexService indexService,
      EvidenceCitationStore citationStore,
      EvaluationResponseRepository responseRepo) {
    this.evidenceRepo = evidenceRepo;
    this.evaluationRepo = evaluationRepo;
    this.controlRepo = controlRepo;
    this.s3Client = s3Client;
    this.internalPresigner = internalPresigner;
    this.storageProperties = storageProperties;
    this.currentUser = currentUser;
    this.aiClient = aiClient;
    this.fileValidator = fileValidator;
    this.clamAv = clamAv;
    this.auditLog = auditLog;
    this.indexService = indexService;
    this.citationStore = citationStore;
    this.responseRepo = responseRepo;
  }

  @Transactional(readOnly = true)
  public List<EvidenceDto> listByEvaluation(UUID evaluationId) {
    Evaluation eval =
        evaluationRepo
            .findById(evaluationId)
            .orElseThrow(() -> new ResourceNotFoundException("Evaluación", evaluationId));
    currentUser.assertOrganizationAccess(eval.getOrganization().getId());
    // El listado no entrega enlaces de descarga: el archivo solo sale por download(), que valida
    // el JWT, la organización y el rol en cada descarga (PRI-286).
    Predicate<Evidence> deletable = deletableByCurrentUser();
    return evidenceRepo.findByEvaluationIdOrderByUploadedAtDesc(evaluationId).stream()
        .map(e -> toDto(e, deletable.test(e)))
        .toList();
  }

  /** Extensiones de archivo que acepta la carga de evidencias (RF-EVI-02), sin punto. */
  public List<String> allowedExtensions() {
    return fileValidator.allowedExtensions();
  }

  /** Tamaño máximo de una evidencia, en bytes (RF-EVI-04). */
  public long maxSizeBytes() {
    return fileValidator.maxSizeBytes();
  }

  /** Roles que pueden descargar evidencias: PRISMA_ADMIN, ORG_RESPONSIBLE y AUDITOR (PRI-286). */
  private boolean canDownload() {
    return currentUser.hasRole(UserRole.PRISMA_ADMIN)
        || currentUser.hasRole(UserRole.ORG_RESPONSIBLE)
        || currentUser.hasRole(UserRole.AUDITOR);
  }

  public UploadEvidenceResponseDto upload(
      UUID evaluationId, UUID controlId, String description, MultipartFile file) {
    if (file == null || file.isEmpty()) {
      throw new IllegalArgumentException("El archivo es obligatorio");
    }
    Evaluation eval =
        evaluationRepo
            .findById(evaluationId)
            .orElseThrow(() -> new ResourceNotFoundException("Evaluación", evaluationId));
    currentUser.assertOrganizationAccess(eval.getOrganization().getId());
    assertSelfAssessmentEditable(eval, "subir evidencia");
    CatalogControl control = controlId != null ? findControl(controlId) : null;
    if (control != null) {
      assertControlInScope(eval, control);
      assertControlCompliant(eval, control);
    }
    // RF-EVI-04: el tamaño se mira primero, antes de leer el contenido (un ZIP grande tarda en
    // recorrerse) y antes de tocar el almacenamiento.
    fileValidator.assertWithinSizeLimit(file);
    // RF-EVI-03: antes de tocar el almacenamiento, se valida que la firma binaria real coincida
    // con la extensión declarada; se persiste el tipo detectado, no el Content-Type del cliente.
    String detectedType = fileValidator.validate(file);

    // Solo para la storage key en el bucket -- no se asigna como @Id de la entidad: Evidence usa
    // @GeneratedValue(strategy = GenerationType.UUID), y si se le asigna manualmente un id antes
    // de la primera persistencia, Spring Data JPA decide (via isNew()) llamar a
    // entityManager.merge() en vez de persist() para el primer save(), lo cual revienta con
    // StaleObjectStateException porque Hibernate trata la fila (inexistente) como "detached".
    String storageKey = "evidence/" + UUID.randomUUID();
    ensureBucket();
    byte[] content;
    try {
      content = file.getBytes();
    } catch (IOException e) {
      throw new RuntimeException("No se pudo leer el archivo de evidencia", e);
    }
    // RF-EVI-05: hash SHA-256 del contenido real recibido, no de metadata declarada por el
    // cliente, para poder detectar alteraciones posteriores del archivo en el almacenamiento.
    String fileHash = sha256Hex(content);
    ClamAvClient.ScanResult scan = scanForMalware(eval, file, fileHash, content);
    boolean quarantined = scan.status() != ClamAvClient.Status.CLEAN;
    try {
      s3Client.putObject(
          PutObjectRequest.builder()
              .bucket(storageProperties.bucket())
              .key(storageKey)
              .contentType(detectedType)
              .build(),
          RequestBody.fromBytes(content));
    } catch (Exception e) {
      throw new RuntimeException("No se pudo guardar el archivo de evidencia", e);
    }

    Evidence evidence =
        Evidence.builder()
            .evaluation(eval)
            .fileName(file.getOriginalFilename() != null ? file.getOriginalFilename() : "evidence")
            .fileSize(file.getSize())
            .fileType(detectedType)
            .storageKey(storageKey)
            .fileHash(fileHash)
            .scanStatus(quarantined ? Evidence.ScanStatus.QUARANTINED : Evidence.ScanStatus.CLEAN)
            .uploadedBy(currentUser.currentUser().orElse(null))
            .description(description)
            .build();
    // Si quedó en cuarentena, el control pedido se guarda igual pero como vínculo pendiente: no
    // tiene
    // efecto hasta que el antivirus libere el archivo (Evidence#supportedControls).
    if (control != null) {
      evidence.getControls().add(control);
    }
    if (scan.status() == ClamAvClient.Status.NOT_ANALYZABLE) {
      evidence.markNotAnalyzable(scan.cause(), scan.detail());
    }
    Evidence saved = evidenceRepo.save(evidence);

    // Best-effort: la evidencia ya quedó guardada aunque esto falle o backend-ai esté caído.
    // No se llama a evidenceRepo.save(saved) de nuevo: `saved` ya es la instancia administrada
    // por el EntityManager de esta transacción (Evidence no tiene @Version), así que un segundo
    // merge() sobre el mismo id revienta con StaleObjectStateException. El dirty-checking de JPA
    // ya persiste este cambio al hacer commit.
    // La indexación es un trabajo de la cola (C7): la subida ya no espera a backend-ai. ZIP e
    // imágenes, y lo que está en cuarentena, quedan NOT_INDEXABLE (con el motivo).
    indexService.enqueue(saved);

    return new UploadEvidenceResponseDto(
        saved.getId(),
        saved.getFileName(),
        saved.getFileSize(),
        saved.getScanStatus().name(),
        saved.isNotAnalyzable(),
        causeName(saved));
  }

  /** Registra el resultado del antivirus; un archivo infectado se rechaza acá. */
  private ClamAvClient.ScanResult scanForMalware(
      Evaluation eval, MultipartFile file, String fileHash, byte[] content) {
    ClamAvClient.ScanResult result = analyze(content);
    String resource = "evaluation:" + eval.getId();
    switch (result.status()) {
      case CLEAN ->
          auditLog.recordIndependently(
              "EVIDENCE_SCAN_CLEAN", resource, scanPayload(file, fileHash, null, null));
      case INFECTED -> {
        auditLog.recordIndependently(
            "EVIDENCE_SCAN_INFECTED",
            resource,
            scanPayload(file, fileHash, result.signature(), null));
        throw new MalwareDetectedException(result.signature());
      }
      case NOT_ANALYZABLE ->
          auditLog.recordIndependently(
              "EVIDENCE_QUARANTINED",
              resource,
              scanPayload(file, fileHash, null, notAnalyzableDetail(result)));
      default ->
          auditLog.recordIndependently(
              "EVIDENCE_QUARANTINED", resource, scanPayload(file, fileHash, null, result.detail()));
    }
    return result;
  }

  // Lo que clamd da por limpio se vuelve a mirar: hay comprimidos que no abre y no lo avisa. Una
  // infección, una alerta o un error de clamd quedan como están.
  private ClamAvClient.ScanResult analyze(byte[] content) {
    ClamAvClient.ScanResult result = clamAv.scan(content);
    if (result.status() != ClamAvClient.Status.CLEAN) {
      return result;
    }
    return UnscannableContentInspector.inspect(content).orElse(result);
  }

  private static String causeName(Evidence evidence) {
    Evidence.NotAnalyzableCause cause = evidence.notAnalyzableCause();
    return cause != null ? cause.name() : null;
  }

  // Va como «detail» y no como «signature»: en la bitácora no se tiene que leer como una detección.
  private static String notAnalyzableDetail(ClamAvClient.ScanResult result) {
    return "No analizable entero: " + result.signature();
  }

  public List<UUID> quarantinedIds() {
    return evidenceRepo
        .findByScanStatusOrderByUploadedAtAsc(Evidence.ScanStatus.QUARANTINED)
        .stream()
        .map(Evidence::getId)
        .toList();
  }

  public ClamAvClient.Status rescanQuarantined(UUID id) {
    Evidence evidence = evidenceRepo.findById(id).orElse(null);
    if (evidence == null || evidence.getScanStatus() != Evidence.ScanStatus.QUARANTINED) {
      return null;
    }
    ClamAvClient.ScanResult result = analyze(readStoredContent(evidence));
    UUID organizationId = evidence.getEvaluation().getOrganization().getId();
    UUID uploaderId = evidence.getUploadedBy() != null ? evidence.getUploadedBy().getId() : null;
    String resource = "evaluation:" + evidence.getEvaluation().getId();
    String payload =
        "{\"fileName\":"
            + jsonString(evidence.getFileName())
            + ",\"sha256\":"
            + jsonString(evidence.getFileHash())
            + (result.status() == ClamAvClient.Status.INFECTED
                ? ",\"signature\":" + jsonString(result.signature())
                : "")
            + (result.status() == ClamAvClient.Status.NOT_ANALYZABLE
                ? ",\"detail\":" + jsonString(notAnalyzableDetail(result))
                : "")
            + "}";
    switch (result.status()) {
      case CLEAN -> {
        evidence.setScanStatus(Evidence.ScanStatus.CLEAN);
        indexService.enqueue(evidence);
        auditLog.recordSystemEvent(
            "EVIDENCE_QUARANTINE_RELEASED", resource, payload, uploaderId, organizationId);
      }
      case INFECTED -> {
        evidence.setScanStatus(Evidence.ScanStatus.INFECTED);
        indexService.enqueue(evidence);
        deleteStoredObject(evidence);
        auditLog.recordSystemEvent(
            "EVIDENCE_QUARANTINE_INFECTED", resource, payload, uploaderId, organizationId);
      }
      case NOT_ANALYZABLE -> {
        // Sigue en cuarentena y el archivo se conserva. A la bitácora va solo la primera vez, no en
        // cada reintento.
        boolean alreadyKnown = evidence.isNotAnalyzable();
        evidence.markNotAnalyzable(result.cause(), result.detail());
        if (!alreadyKnown) {
          auditLog.recordSystemEvent(
              "EVIDENCE_QUARANTINED", resource, payload, uploaderId, organizationId);
        }
        log.warn(
            "ClamAV no puede analizar entera la evidencia {}, que sigue en cuarentena: {}",
            id,
            result.signature());
      }
      default ->
          log.warn(
              "ClamAV no pudo analizar la evidencia {}, que sigue en cuarentena: {}",
              id,
              result.detail());
    }
    return result.status();
  }

  /** El registro existe pero su archivo no está en el almacenamiento: no hay nada que analizar. */
  public static class StoredObjectMissingException extends RuntimeException {
    public StoredObjectMissingException(String storageKey, Throwable cause) {
      super("No existe el objeto " + storageKey + " en el almacenamiento", cause);
    }
  }

  private byte[] readStoredContent(Evidence evidence) {
    try (ResponseInputStream<GetObjectResponse> object =
        s3Client.getObject(
            GetObjectRequest.builder()
                .bucket(storageProperties.bucket())
                .key(evidence.getStorageKey())
                .build())) {
      return object.readAllBytes();
    } catch (NoSuchKeyException e) {
      throw new StoredObjectMissingException(evidence.getStorageKey(), e);
    } catch (Exception e) {
      throw new RuntimeException("No se pudo leer la evidencia en cuarentena", e);
    }
  }

  private void deleteStoredObject(Evidence evidence) {
    try {
      s3Client.deleteObject(
          DeleteObjectRequest.builder()
              .bucket(storageProperties.bucket())
              .key(evidence.getStorageKey())
              .build());
    } catch (Exception e) {
      log.warn("No se pudo borrar el archivo infectado {}: {}", evidence.getId(), e.getMessage());
    }
  }

  private static void assertAvailable(Evidence evidence) {
    if (evidence.isNotAnalyzable()) {
      throw new ConflictException(evidence.getIndexError());
    }
    if (evidence.getScanStatus() == Evidence.ScanStatus.QUARANTINED) {
      throw new ConflictException(
          "La evidencia está en cuarentena: se podrá usar cuando el antivirus la analice.");
    }
    if (evidence.getScanStatus() == Evidence.ScanStatus.INFECTED) {
      throw new ConflictException(
          "La evidencia fue rechazada por el antivirus: contenía contenido malicioso.");
    }
  }

  private static String scanPayload(
      MultipartFile file, String fileHash, String signature, String detail) {
    StringBuilder json = new StringBuilder("{");
    json.append("\"fileName\":").append(jsonString(file.getOriginalFilename()));
    json.append(",\"size\":").append(file.getSize());
    json.append(",\"sha256\":").append(jsonString(fileHash));
    if (signature != null) {
      json.append(",\"signature\":").append(jsonString(signature));
    }
    if (detail != null) {
      json.append(",\"detail\":").append(jsonString(detail));
    }
    return json.append('}').toString();
  }

  private static String jsonString(String value) {
    if (value == null) {
      return "null";
    }
    StringBuilder out = new StringBuilder("\"");
    for (char c : value.toCharArray()) {
      switch (c) {
        case '"' -> out.append("\\\"");
        case '\\' -> out.append("\\\\");
        case '\n' -> out.append("\\n");
        case '\r' -> out.append("\\r");
        case '\t' -> out.append("\\t");
        default -> {
          if (c < 0x20) {
            out.append(String.format("\\u%04x", (int) c));
          } else {
            out.append(c);
          }
        }
      }
    }
    return out.append('"').toString();
  }

  /** Reintenta la indexación en backend-ai de una evidencia ya subida (idempotente). */
  public EvidenceDto reindex(UUID id) {
    Evidence evidence =
        evidenceRepo.findById(id).orElseThrow(() -> new ResourceNotFoundException("Evidencia", id));
    currentUser.assertOrganizationAccess(evidence.getEvaluation().getOrganization().getId());
    assertSelfAssessmentEditable(evidence.getEvaluation(), "reindexar evidencia");
    assertAvailable(evidence);
    // `evidence` ya está administrada (viene de findById en esta misma transacción): alcanza con
    // mutarla, sin volver a llamar a save() -- ver comentario en upload().
    // Un formato que backend-ai no indexa (ZIP, imágenes) no tiene nada que reintentar.
    if (!EvidenceFileValidator.isIndexable(evidence.getFileType())) {
      return toDto(evidence, deletableByCurrentUser().test(evidence));
    }
    // Reintentar vuelve a encolar el trabajo (la respuesta ya trae el estado QUEUED).
    indexService.enqueue(evidence);
    return toDto(evidence, deletableByCurrentUser().test(evidence));
  }

  /**
   * Vincula un control a una evidencia ya cargada (el archivo no se duplica). Idempotente: si el
   * vínculo existe no cambia nada. La evidencia pertenece a una sola evaluación, así que solo
   * admite controles del catálogo (y del perfil comunitario, si lo tiene) de esa evaluación.
   */
  public EvidenceDto linkControl(UUID id, UUID controlId) {
    Evidence evidence = editableEvidence(id, "vincular controles a la evidencia");
    // Solo un archivo analizado y limpio se puede vincular: ni en cuarentena ni rechazado.
    if (evidence.getScanStatus() == Evidence.ScanStatus.QUARANTINED
        && !evidence.isNotAnalyzable()) {
      throw new ConflictException(
          "La evidencia está en cuarentena: se puede vincular a un control cuando el antivirus la"
              + " libere.");
    }
    assertAvailable(evidence);
    CatalogControl control = findControl(controlId);
    assertControlInScope(evidence.getEvaluation(), control);
    if (evidence.isLinkedTo(controlId)) {
      return toDto(evidence);
    }
    assertControlCompliant(evidence.getEvaluation(), control);
    boolean wasUnassigned = evidence.isUnassigned();
    evidence.getControls().add(control);
    indexService.linksChanged(evidence, controlId, wasUnassigned);
    recordLinkChange("EVIDENCE_LINKED", evidence, control);
    return toDto(evidence);
  }

  /**
   * Quita el vínculo entre una evidencia y un control. Nunca borra el archivo: sin ningún control
   * queda como evidencia sin control asignado. Idempotente.
   */
  public EvidenceDto unlinkControl(UUID id, UUID controlId) {
    Evidence evidence = editableEvidence(id, "quitar el vínculo de la evidencia");
    CatalogControl linked =
        evidence.getControls().stream()
            .filter(c -> c.getId().equals(controlId))
            .findFirst()
            .orElse(null);
    if (linked == null) {
      return toDto(evidence);
    }
    evidence.getControls().remove(linked);
    indexService.linksChanged(evidence, controlId, evidence.isUnassigned());
    recordLinkChange("EVIDENCE_UNLINKED", evidence, linked);
    return toDto(evidence);
  }

  private Evidence editableEvidence(UUID id, String action) {
    Evidence evidence =
        evidenceRepo.findById(id).orElseThrow(() -> new ResourceNotFoundException("Evidencia", id));
    currentUser.assertOrganizationAccess(evidence.getEvaluation().getOrganization().getId());
    assertSelfAssessmentEditable(evidence.getEvaluation(), action);
    return evidence;
  }

  private CatalogControl findControl(UUID controlId) {
    return controlRepo
        .findById(controlId)
        .orElseThrow(() -> new ResourceNotFoundException("Control", controlId));
  }

  // Un control de otro catálogo o fuera del perfil no se evalúa en esta evaluación: la evidencia no
  // puede respaldarlo.
  static void assertControlInScope(Evaluation eval, CatalogControl control) {
    if (!eval.getCatalogVersion().equals(control.getRequirement().getVersion().getVersion())) {
      throw new InvalidRequestException(
          "El control " + control.getCode() + " no pertenece al catálogo de esta evaluación");
    }
    if (eval.getCommunityProfile() != null
        && eval.getCommunityProfile().getControls().stream()
            .noneMatch(c -> c.getId().equals(control.getId()))) {
      throw new InvalidRequestException(
          "El control "
              + control.getCode()
              + " no pertenece al perfil comunitario de esta evaluación");
    }
  }

  // Solo un control con «Cumple» guardado admite evidencia nueva (una marca automática es «No
  // cumple»). Los vínculos que ya existían se conservan si la respuesta cambia después.
  private void assertControlCompliant(Evaluation eval, CatalogControl control) {
    boolean compliant =
        responseRepo
            .findByEvaluationIdAndControlId(eval.getId(), control.getId())
            .map(r -> Boolean.TRUE.equals(r.getCompliant()))
            .orElse(false);
    if (!compliant) {
      throw new InvalidRequestException(
          "Solo se puede adjuntar evidencia a un control con la respuesta «Cumple» guardada ("
              + control.getCode()
              + ")");
    }
  }

  private void recordLinkChange(String action, Evidence evidence, CatalogControl control) {
    auditLog.record(
        action,
        "evaluation:" + evidence.getEvaluation().getId(),
        "{\"evidenceId\":\""
            + evidence.getId()
            + "\",\"fileName\":"
            + jsonString(evidence.getFileName())
            + ",\"controlId\":\""
            + control.getId()
            + "\",\"controlCode\":"
            + jsonString(control.getCode())
            + "}");
  }

  // Igual que EvaluationSaveService: una vez enviada a auditoría (READY_FOR_AUDIT en
  // adelante), la organización no puede seguir tocando la evidencia -- ni subir, ni borrar, ni
  // reindexar -- mientras un auditor la está revisando (o después de que ya se aprobó/archivó).
  // Antes ninguna de las tres operaciones chequeaba esto.
  private void assertSelfAssessmentEditable(Evaluation eval, String action) {
    if (!eval.isSelfAssessmentEditable()) {
      throw new InvalidRequestException(
          "No se puede "
              + action
              + ": la evaluación está en estado "
              + eval.getStatus()
              + ", que ya no admite edición");
    }
  }

  /**
   * Citas de evidencia relevantes para un control, dentro de una evaluación. Pura recuperación (sin
   * veredicto): el auditor decide qué hacer con cada fragmento devuelto.
   *
   * <p>C2: devuelve primero lo guardado (con la decisión del auditor). Solo busca de nuevo si no
   * hay nada guardado o si la evidencia del control cambió; en ese caso conserva las decisiones de
   * los fragmentos que siguen apareciendo. Si backend-ai está caído y hay citas guardadas, devuelve
   * esas (marcadas {@code stale}) en vez de fallar.
   */
  @Transactional
  public List<EvidenceCitationDto> getCitations(UUID evaluationId, UUID controlId) {
    Evaluation eval = citationEvaluation(evaluationId);
    CatalogControl control = findControl(controlId);
    var saved = citationStore.saved(evaluationId, controlId);
    boolean stale = saved.stream().anyMatch(r -> r.isStale());
    if (!saved.isEmpty() && !stale) {
      return saved.stream().map(EvidenceCitationStore::toDto).toList();
    }
    try {
      return searchAndSave(eval, control);
    } catch (AiUnavailableException e) {
      if (!saved.isEmpty()) {
        return saved.stream().map(EvidenceCitationStore::toDto).toList();
      }
      throw e;
    }
  }

  /** «Actualizar»: vuelve a buscar y conserva las decisiones de los fragmentos que siguen. */
  @Transactional
  public List<EvidenceCitationDto> refreshCitations(UUID evaluationId, UUID controlId) {
    return searchAndSave(citationEvaluation(evaluationId), findControl(controlId));
  }

  /**
   * Todas las citas guardadas de la evaluación (sin buscar), para pintar la pantalla de una vez.
   */
  @Transactional(readOnly = true)
  public List<EvidenceCitationDto> savedCitations(UUID evaluationId) {
    citationEvaluation(evaluationId);
    return citationStore.savedOfEvaluation(evaluationId).stream()
        .map(EvidenceCitationStore::toDto)
        .toList();
  }

  private List<EvidenceCitationDto> searchAndSave(Evaluation eval, CatalogControl control) {
    String query = control.getCode() + ": " + control.getDescription();
    CitationScope scope = CitationScope.of(evidenceRepo, eval.getId(), control.getId());
    List<EvidenceCitationDto> fresh =
        scope.mark(
            aiClient.citations(
                eval.getOrganization().getId(),
                eval.getId(),
                control.getId(),
                query,
                scope.evidenceIds()));
    return citationStore.merge(eval, control, fresh).stream()
        .map(EvidenceCitationStore::toDto)
        .toList();
  }

  private Evaluation citationEvaluation(UUID evaluationId) {
    Evaluation eval =
        evaluationRepo
            .findById(evaluationId)
            .orElseThrow(() -> new ResourceNotFoundException("Evaluación", evaluationId));
    currentUser.assertOrganizationAccess(eval.getOrganization().getId());
    currentUser.assertNoAuditConflict(eval.getOrganization());
    // RF-EVI-14: la búsqueda asistida de citas es del auditor y solo con la evaluación en
    // auditoría.
    if (eval.getStatus() != Evaluation.Status.IN_AUDIT) {
      throw new ConflictException(
          "La búsqueda de citas solo está disponible con la evaluación en auditoría (estado"
              + " actual: "
              + eval.getStatus()
              + ")");
    }
    return eval;
  }

  public void delete(UUID id) {
    Evidence evidence =
        evidenceRepo.findById(id).orElseThrow(() -> new ResourceNotFoundException("Evidencia", id));
    currentUser.assertOrganizationAccess(evidence.getEvaluation().getOrganization().getId());
    assertCanDelete(evidence);
    assertSelfAssessmentEditable(evidence.getEvaluation(), "eliminar evidencia");
    try {
      s3Client.deleteObject(
          DeleteObjectRequest.builder()
              .bucket(storageProperties.bucket())
              .key(evidence.getStorageKey())
              .build());
    } catch (Exception e) {
      // best-effort: si ya no existe en el bucket, igual se elimina el registro; se deja constancia
      // en el log para poder detectar si el almacenamiento empieza a fallar de verdad.
      log.warn(
          "No se pudo borrar el objeto {} del almacenamiento al eliminar la evidencia {}",
          evidence.getStorageKey(),
          id,
          e);
    }
    aiClient.deleteEvidence(evidence.getEvaluation().getOrganization().getId(), evidence.getId());
    evidenceRepo.delete(evidence);
  }

  /**
   * Archivo de una evidencia listo para streaming. El backend lo sirve en cada descarga, en lugar
   * de entregar un enlace pre-firmado de RustFS: así no existe un enlace que se pueda compartir y
   * cada descarga exige JWT, acceso a la organización y rol (PRI-286). El llamador debe cerrar
   * {@code content}.
   */
  public record EvidenceFile(String fileName, String contentType, long size, InputStream content) {}

  @Transactional(readOnly = true)
  public EvidenceFile download(UUID id) {
    Evidence evidence =
        evidenceRepo.findById(id).orElseThrow(() -> new ResourceNotFoundException("Evidencia", id));
    currentUser.assertOrganizationAccess(evidence.getEvaluation().getOrganization().getId());
    // Defensa en profundidad: el controlador ya exige el rol con @PreAuthorize.
    if (!canDownload()) {
      throw new AccessDeniedException("Su rol no puede descargar evidencias");
    }
    assertAvailable(evidence);
    try {
      ResponseInputStream<GetObjectResponse> object =
          s3Client.getObject(
              GetObjectRequest.builder()
                  .bucket(storageProperties.bucket())
                  .key(evidence.getStorageKey())
                  .build());
      return new EvidenceFile(
          evidence.getFileName(),
          evidence.getFileType() != null ? evidence.getFileType() : "application/octet-stream",
          object.response().contentLength() != null
              ? object.response().contentLength()
              : evidence.getFileSize(),
          object);
    } catch (Exception e) {
      throw new RuntimeException("No se pudo leer el archivo de evidencia", e);
    }
  }

  private static String sha256Hex(byte[] content) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(digest.digest(content));
    } catch (NoSuchAlgorithmException e) {
      // SHA-256 es parte de todo JDK conforme (JLS/JCA); esto nunca debería ocurrir en runtime.
      throw new IllegalStateException("SHA-256 no disponible en esta JVM", e);
    }
  }

  // RF-EVI-08: solo puede borrar una evidencia quien la subió o el responsable de la
  // organización (PRISMA_ADMIN y el evaluador general quedan afuera de esta restricción porque ya
  // tienen acceso irrestricto a todas las organizaciones vía hasAllOrganizationsAccess -- ver
  // CurrentUserService). assertOrganizationAccess ya corrió antes y descarta cualquier otra
  // organización.
  private void assertCanDelete(Evidence evidence) {
    if (!deletableByCurrentUser().test(evidence)) {
      throw new AccessDeniedException(
          "Solo quien subió la evidencia o el responsable de la organización puede eliminarla");
    }
  }

  // La regla se resuelve una vez por pedido: el listado la aplica a cada evidencia sin volver a
  // consultar el usuario.
  private Predicate<Evidence> deletableByCurrentUser() {
    if (currentUser.hasAllOrganizationsAccess() || currentUser.hasRole(UserRole.ORG_RESPONSIBLE)) {
      return evidence -> true;
    }
    UUID currentUserId = currentUser.currentUserId();
    return evidence ->
        currentUserId != null
            && evidence.getUploadedBy() != null
            && currentUserId.equals(evidence.getUploadedBy().getId());
  }

  private void ensureBucket() {
    try {
      try {
        s3Client.headBucket(HeadBucketRequest.builder().bucket(storageProperties.bucket()).build());
      } catch (NoSuchBucketException notFound) {
        s3Client.createBucket(
            CreateBucketRequest.builder().bucket(storageProperties.bucket()).build());
      }
    } catch (Exception e) {
      throw new RuntimeException("No se pudo verificar/crear el bucket de almacenamiento", e);
    }
  }

  /**
   * URL interna, para que backend-ai (server-side, dentro de la red de contenedores) baje el
   * archivo: tiene que ser el endpoint INTERNO (presigner interno), no el público.
   */
  public String internalFileUrl(Evidence e) {
    return presign(internalPresigner, e);
  }

  private String presign(S3Presigner presigner, Evidence e) {
    return presigner
        .presignGetObject(
            GetObjectPresignRequest.builder()
                .signatureDuration(PRESIGNED_EXPIRY)
                .getObjectRequest(
                    GetObjectRequest.builder()
                        .bucket(storageProperties.bucket())
                        .key(e.getStorageKey())
                        .build())
                .build())
        .url()
        .toString();
  }

  private EvidenceDto toDto(Evidence e) {
    return toDto(e, deletableByCurrentUser().test(e));
  }

  private EvidenceDto toDto(Evidence e, boolean canDelete) {
    return new EvidenceDto(
        e.getId(),
        e.getEvaluation().getId(),
        e.controlsByCode().stream()
            .map(c -> new EvidenceControlDto(c.getId(), c.getCode(), c.getDescription()))
            .toList(),
        e.getFileName(),
        e.getFileSize(),
        e.getFileType(),
        e.getFileHash(),
        e.getDescription(),
        e.getUploadedBy() != null ? e.getUploadedBy().getId() : null,
        e.getUploadedAt(),
        e.isAiIndexed(),
        e.getScanStatus().name(),
        e.getIndexStatus().name(),
        e.getIndexError(),
        canDelete,
        e.isNotAnalyzable(),
        causeName(e));
  }
}
