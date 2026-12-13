package uy.edu.prisma.application;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import uy.edu.prisma.domain.entity.CatalogControl;
import uy.edu.prisma.domain.entity.CatalogSubcategory;
import uy.edu.prisma.domain.entity.Evaluation;
import uy.edu.prisma.domain.entity.EvaluationOrgComment;
import uy.edu.prisma.domain.entity.User;
import uy.edu.prisma.domain.exception.InvalidRequestException;
import uy.edu.prisma.domain.exception.ResourceNotFoundException;
import uy.edu.prisma.domain.repository.CatalogControlRepository;
import uy.edu.prisma.domain.repository.CatalogSubcategoryRepository;
import uy.edu.prisma.domain.repository.EvaluationOrgCommentRepository;
import uy.edu.prisma.domain.repository.EvaluationRepository;
import uy.edu.prisma.web.dto.Dto.CreateOrgCommentDto;
import uy.edu.prisma.web.dto.Dto.OrgCommentDto;
import uy.edu.prisma.web.dto.Dto.UpdateOrgCommentDto;

/**
 * Comentarios propios del Responsable de Organización, por control y por subcategoría. Los lee
 * quien accede a la evaluación; los crea el responsable y solo su autor los edita o elimina. No
 * tocan respuestas, observaciones ni comentarios del evaluador.
 *
 * <p>Cada alta, edición o baja es una acción explícita y deja una entrada en la bitácora, sin el
 * texto (como el guardado manual).
 */
@Service
@Transactional
public class EvaluationOrgCommentService {

  private static final ObjectMapper JSON = JsonMapper.builder().configureForJackson2().build();

  private final EvaluationOrgCommentRepository repo;
  private final EvaluationRepository evaluationRepo;
  private final CatalogControlRepository controlRepo;
  private final CatalogSubcategoryRepository subcategoryRepo;
  private final CurrentUserService currentUser;
  private final AuditLogService auditLog;

  public EvaluationOrgCommentService(
      EvaluationOrgCommentRepository repo,
      EvaluationRepository evaluationRepo,
      CatalogControlRepository controlRepo,
      CatalogSubcategoryRepository subcategoryRepo,
      CurrentUserService currentUser,
      AuditLogService auditLog) {
    this.repo = repo;
    this.evaluationRepo = evaluationRepo;
    this.controlRepo = controlRepo;
    this.subcategoryRepo = subcategoryRepo;
    this.currentUser = currentUser;
    this.auditLog = auditLog;
  }

  @Transactional(readOnly = true)
  public List<OrgCommentDto> list(UUID evaluationId) {
    Evaluation eval = findAccessibleEvaluation(evaluationId);
    UUID me = currentUser.currentUserId();
    return repo.findByEvaluationIdOrderByCreatedAtAsc(eval.getId()).stream()
        .map(c -> toDto(c, me))
        .toList();
  }

  public OrgCommentDto create(UUID evaluationId, CreateOrgCommentDto dto) {
    if ((dto.controlId() == null) == (dto.subcategoryId() == null)) {
      throw new InvalidRequestException("Indique un control o una subcategoría, solo uno");
    }
    Evaluation eval = editableEvaluation(evaluationId);
    User author = author();
    CatalogControl control = dto.controlId() == null ? null : control(eval, dto.controlId());
    CatalogSubcategory subcategory =
        dto.subcategoryId() == null ? null : subcategory(eval, dto.subcategoryId());
    EvaluationOrgComment saved =
        repo.save(
            EvaluationOrgComment.builder()
                .evaluation(eval)
                .control(control)
                .subcategory(subcategory)
                .comment(dto.comment().strip())
                .author(author)
                .authorName((author.getFirstName() + " " + author.getLastName()).trim())
                .createdAt(OffsetDateTime.now())
                .build());
    record("ORG_COMMENT_ADDED", saved);
    return toDto(saved, author.getId());
  }

  public OrgCommentDto update(UUID evaluationId, UUID commentId, UpdateOrgCommentDto dto) {
    editableEvaluation(evaluationId);
    EvaluationOrgComment comment = ownComment(evaluationId, commentId);
    String text = dto.comment().strip();
    if (!text.equals(comment.getComment())) {
      comment.setComment(text);
      comment.setUpdatedAt(OffsetDateTime.now());
      record("ORG_COMMENT_UPDATED", comment);
    }
    return toDto(comment, currentUser.currentUserId());
  }

  public void delete(UUID evaluationId, UUID commentId) {
    editableEvaluation(evaluationId);
    EvaluationOrgComment comment = ownComment(evaluationId, commentId);
    repo.delete(comment);
    record("ORG_COMMENT_DELETED", comment);
  }

  private Evaluation findAccessibleEvaluation(UUID evaluationId) {
    Evaluation eval =
        evaluationRepo
            .findById(evaluationId)
            .orElseThrow(() -> new ResourceNotFoundException("Evaluación", evaluationId));
    currentUser.assertOrganizationAccess(eval.getOrganization().getId());
    return eval;
  }

  private Evaluation editableEvaluation(UUID evaluationId) {
    Evaluation eval = findAccessibleEvaluation(evaluationId);
    if (!eval.isSelfAssessmentEditable()) {
      throw new InvalidRequestException(
          "No se pueden cargar comentarios: la evaluación está en estado "
              + eval.getStatus()
              + ", que ya no admite edición");
    }
    return eval;
  }

  private User author() {
    return currentUser
        .currentUser()
        .orElseThrow(() -> new AccessDeniedException("No se pudo identificar al autor"));
  }

  /** El comentario de esta evaluación, solo si lo escribió el usuario actual. */
  private EvaluationOrgComment ownComment(UUID evaluationId, UUID commentId) {
    EvaluationOrgComment comment =
        repo.findById(commentId)
            .filter(c -> c.getEvaluation().getId().equals(evaluationId))
            .orElseThrow(() -> new ResourceNotFoundException("Comentario", commentId));
    if (!isBy(comment, author().getId())) {
      throw new AccessDeniedException("Solo quien escribió el comentario puede modificarlo");
    }
    return comment;
  }

  private CatalogControl control(Evaluation eval, UUID controlId) {
    CatalogControl control =
        controlRepo
            .findById(controlId)
            .orElseThrow(() -> new ResourceNotFoundException("Control", controlId));
    EvidenceService.assertControlInScope(eval, control);
    return control;
  }

  private CatalogSubcategory subcategory(Evaluation eval, UUID subcategoryId) {
    CatalogSubcategory subcategory =
        subcategoryRepo
            .findById(subcategoryId)
            .orElseThrow(() -> new ResourceNotFoundException("Subcategoría", subcategoryId));
    String version = subcategory.getCategory().getFunction_().getVersion().getVersion();
    if (!eval.getCatalogVersion().equals(version)) {
      throw new InvalidRequestException(
          "La subcategoría "
              + subcategory.getCode()
              + " no pertenece al catálogo de la evaluación");
    }
    return subcategory;
  }

  private void record(String action, EvaluationOrgComment comment) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("commentId", String.valueOf(comment.getId()));
    if (comment.getControl() != null) {
      payload.put("controlId", comment.getControl().getId().toString());
      payload.put("controlCode", comment.getControl().getCode());
    } else {
      payload.put("subcategoryId", comment.getSubcategory().getId().toString());
      payload.put("subcategoryName", comment.getSubcategory().getName());
    }
    try {
      auditLog.record(
          action,
          "evaluation:" + comment.getEvaluation().getId(),
          JSON.writeValueAsString(payload));
    } catch (JacksonException e) {
      throw new IllegalStateException("No se pudo armar el detalle de la bitácora", e);
    }
  }

  private static boolean isBy(EvaluationOrgComment comment, UUID userId) {
    return userId != null
        && comment.getAuthor() != null
        && Objects.equals(comment.getAuthor().getId(), userId);
  }

  private static OrgCommentDto toDto(EvaluationOrgComment c, UUID me) {
    return new OrgCommentDto(
        c.getId(),
        c.getControl() == null ? null : c.getControl().getId(),
        c.getSubcategory() == null ? null : c.getSubcategory().getId(),
        c.getComment(),
        c.getAuthorName(),
        c.getCreatedAt(),
        c.getUpdatedAt(),
        isBy(c, me));
  }
}
