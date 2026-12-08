package uy.edu.prisma.application;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import uy.edu.prisma.domain.entity.CatalogControl;
import uy.edu.prisma.domain.entity.CatalogSubcategory;
import uy.edu.prisma.domain.entity.Evaluation;
import uy.edu.prisma.domain.entity.EvaluationChange;
import uy.edu.prisma.domain.entity.EvaluationResponse;
import uy.edu.prisma.domain.entity.EvaluationSubcategoryComment;
import uy.edu.prisma.domain.entity.User;
import uy.edu.prisma.domain.exception.InvalidRequestException;
import uy.edu.prisma.domain.exception.ResourceNotFoundException;
import uy.edu.prisma.domain.repository.CatalogControlRepository;
import uy.edu.prisma.domain.repository.CatalogSubcategoryRepository;
import uy.edu.prisma.domain.repository.EvaluationChangeRepository;
import uy.edu.prisma.domain.repository.EvaluationRepository;
import uy.edu.prisma.domain.repository.EvaluationResponseRepository;
import uy.edu.prisma.domain.repository.EvaluationSubcategoryCommentRepository;
import uy.edu.prisma.web.dto.Dto.EvaluationResponseDto;
import uy.edu.prisma.web.dto.Dto.ResponseChangeDto;
import uy.edu.prisma.web.dto.Dto.ResponseStateDto;
import uy.edu.prisma.web.dto.Dto.SaveConflictDto;
import uy.edu.prisma.web.dto.Dto.SaveMode;
import uy.edu.prisma.web.dto.Dto.SaveProgressDto;
import uy.edu.prisma.web.dto.Dto.SaveProgressResultDto;
import uy.edu.prisma.web.dto.Dto.SaveResponseDto;
import uy.edu.prisma.web.dto.Dto.SaveSubcategoryCommentDto;
import uy.edu.prisma.web.dto.Dto.SubcategoryCommentChangeDto;
import uy.edu.prisma.web.dto.Dto.SubcategoryCommentDto;
import uy.edu.prisma.web.dto.Dto.SyncedResponseDto;

/**
 * Escritura de la autoevaluación: respuestas de control y comentarios de subcategoría.
 *
 * <p>Solo se escribe lo que cambió (lo igual no pisa autor ni fecha) y cada cambio queda en el
 * historial ({@link EvaluationChange}). La bitácora no recibe una entrada por respuesta: el
 * guardado manual deja <b>una</b> ({@value #ACTION}) con el detalle de todo lo que todavía no
 * figuraba en ninguna, incluido lo que ya había persistido el autoguardado, que no registra nada.
 * Si la evaluación cambia de estado o se elimina con cambios sin registrar, se registran en ese
 * momento.
 *
 * <p>En el guardado por lote el servidor aplica la regla del Requisito (RF-EVA-05): un control de
 * nivel superior al primero incumplido queda en «No cumple» automático, en la misma transacción que
 * la respuesta que lo provocó, y recupera lo que tenía cuando la regla deja de alcanzarlo. La
 * respuesta propia de cada control se conserva aparte, y contra ella se detectan los conflictos.
 */
@Service
@Transactional
public class EvaluationSaveService {

  static final String ACTION = "SAVE_PROGRESS";

  private static final ObjectMapper JSON = JsonMapper.builder().configureForJackson2().build();

  private final EvaluationRepository evalRepo;
  private final EvaluationResponseRepository respRepo;
  private final EvaluationSubcategoryCommentRepository commentRepo;
  private final EvaluationChangeRepository changeRepo;
  private final CatalogControlRepository controlRepo;
  private final CatalogSubcategoryRepository subcategoryRepo;
  private final CurrentUserService currentUser;
  private final AuditLogService auditLog;

  public EvaluationSaveService(
      EvaluationRepository evalRepo,
      EvaluationResponseRepository respRepo,
      EvaluationSubcategoryCommentRepository commentRepo,
      EvaluationChangeRepository changeRepo,
      CatalogControlRepository controlRepo,
      CatalogSubcategoryRepository subcategoryRepo,
      CurrentUserService currentUser,
      AuditLogService auditLog) {
    this.evalRepo = evalRepo;
    this.respRepo = respRepo;
    this.commentRepo = commentRepo;
    this.changeRepo = changeRepo;
    this.controlRepo = controlRepo;
    this.subcategoryRepo = subcategoryRepo;
    this.currentUser = currentUser;
    this.auditLog = auditLog;
  }

  /** Guardado por lote, en una sola transacción. */
  public SaveProgressResultDto save(UUID evaluationId, SaveProgressDto dto) {
    Evaluation eval = lockEditable(evaluationId, "respuestas ni comentarios");
    User author = currentUser.currentUser().orElse(null);
    List<SaveConflictDto> conflicts = new ArrayList<>();
    List<SyncedResponseDto> synced = new ArrayList<>();
    int changed = 0;
    if (dto.responses() != null && !dto.responses().isEmpty()) {
      changed += applyResponses(eval, dto.responses(), author, true, conflicts, synced);
    }
    if (dto.subcategoryComments() != null && !dto.subcategoryComments().isEmpty()) {
      changed += applyComments(eval, dto.subcategoryComments(), author, conflicts);
    }
    boolean recorded = dto.mode() == SaveMode.MANUAL && recordPending(evaluationId, "MANUAL");
    return new SaveProgressResultDto(changed, recorded, conflicts, synced);
  }

  /** Guardado explícito de una sola respuesta: equivale a un guardado manual. */
  public EvaluationResponseDto saveResponse(UUID evaluationId, SaveResponseDto dto) {
    Evaluation eval = lockEditable(evaluationId, "respuestas");
    applyResponses(
        eval,
        List.of(
            new ResponseChangeDto(
                dto.controlId(), Boolean.TRUE.equals(dto.compliant()), dto.observations(), null)),
        currentUser.currentUser().orElse(null),
        false,
        new ArrayList<>(),
        new ArrayList<>());
    recordPending(evaluationId, "MANUAL");
    return respRepo
        .findByEvaluationIdAndControlId(evaluationId, dto.controlId())
        .map(EvaluationSaveService::toResponseDto)
        .orElseThrow(() -> new ResourceNotFoundException("Respuesta", dto.controlId()));
  }

  /** Guarda el comentario de la subcategoría; un texto vacío elimina el comentario existente. */
  public SubcategoryCommentDto saveSubcategoryComment(
      UUID evaluationId, UUID subcategoryId, SaveSubcategoryCommentDto dto) {
    Evaluation eval = lockEditable(evaluationId, "comentarios");
    applyComments(
        eval,
        List.of(new SubcategoryCommentChangeDto(subcategoryId, dto.comment(), null)),
        currentUser.currentUser().orElse(null),
        new ArrayList<>());
    recordPending(evaluationId, "MANUAL");
    return commentRepo
        .findByEvaluationIdAndSubcategoryId(evaluationId, subcategoryId)
        .filter(c -> !strip(dto.comment()).isEmpty())
        .map(EvaluationSaveService::toCommentDto)
        .orElseGet(() -> new SubcategoryCommentDto(subcategoryId, null, null, null, null));
  }

  /** Al cambiar de estado no pueden quedar cambios autoguardados fuera de la bitácora. */
  @EventListener
  public void onStatusChanged(EvaluationStatusChangedEvent event) {
    // El bloqueo espera a un guardado en curso, para incluir también sus cambios.
    evalRepo.findByIdForUpdate(event.evaluationId());
    recordPending(event.evaluationId(), "STATUS_CHANGE");
  }

  /** El historial se borra con la evaluación: lo no registrado pasa antes a la bitácora. */
  @EventListener
  public void onDeleting(EvaluationDeletingEvent event) {
    List<EvaluationChange> pending = changeRepo.findPendingForUpdate(event.evaluationId());
    record(event.evaluationId(), pending, "DELETE");
    // Ya cargadas en la sesión, no pueden quedar apuntando a una evaluación eliminada.
    changeRepo.deleteAll(pending);
  }

  private Evaluation lockEditable(UUID evaluationId, String what) {
    Evaluation eval =
        evalRepo
            .findByIdForUpdate(evaluationId)
            .orElseThrow(() -> new ResourceNotFoundException("Evaluación", evaluationId));
    currentUser.assertOrganizationAccess(eval.getOrganization().getId());
    if (!eval.isSelfAssessmentEditable()) {
      throw new InvalidRequestException(
          "No se pueden cargar "
              + what
              + ": la evaluación está en estado "
              + eval.getStatus()
              + ", que ya no admite edición");
    }
    return eval;
  }

  /** Valor de una respuesta antes del guardado, para armar el historial. */
  private record Snapshot(Boolean compliant, String observations, UUID by, OffsetDateTime at) {
    static Snapshot of(EvaluationResponse r) {
      return r == null
          ? new Snapshot(null, null, null, null)
          : new Snapshot(
              Boolean.TRUE.equals(r.getCompliant()),
              r.getObservations(),
              id(r.getRespondedBy()),
              r.getRespondedAt());
    }
  }

  /** Controles que cambian en un guardado, con su valor previo. */
  private static final class Batch {
    final Evaluation eval;
    final User author;
    final OffsetDateTime now = OffsetDateTime.now();
    final Map<UUID, EvaluationResponse> rows = new LinkedHashMap<>();
    final Map<UUID, CatalogControl> controls = new LinkedHashMap<>();
    final Map<UUID, Snapshot> before = new LinkedHashMap<>();

    /** Controles cuyo valor cambió por la regla del Requisito. */
    final Set<UUID> byRule = new LinkedHashSet<>();

    /** Nombre de otra persona cuyo «Cumple» reemplazó la regla. */
    final Map<UUID, String> replaced = new LinkedHashMap<>();

    Batch(Evaluation eval, User author) {
      this.eval = eval;
      this.author = author;
    }

    void touch(CatalogControl control) {
      controls.put(control.getId(), control);
      before.computeIfAbsent(control.getId(), k -> Snapshot.of(rows.get(k)));
    }
  }

  /**
   * @param applyRule aplica la marca automática por Requisito; los endpoints de un solo elemento
   *     guardan exactamente lo enviado
   */
  private int applyResponses(
      Evaluation eval,
      List<ResponseChangeDto> items,
      User author,
      boolean applyRule,
      List<SaveConflictDto> conflicts,
      List<SyncedResponseDto> synced) {
    Map<UUID, CatalogControl> controls =
        controlRepo
            .findAllById(items.stream().map(ResponseChangeDto::controlId).distinct().toList())
            .stream()
            .collect(Collectors.toMap(CatalogControl::getId, Function.identity()));
    Set<UUID> profileControls =
        eval.getCommunityProfile() == null
            ? null
            : eval.getCommunityProfile().getControls().stream()
                .map(CatalogControl::getId)
                .collect(Collectors.toSet());
    Batch batch = new Batch(eval, author);
    for (EvaluationResponse r : respRepo.findByEvaluationId(eval.getId())) {
      batch.rows.put(r.getControl().getId(), r);
    }

    Set<UUID> requirements = new LinkedHashSet<>();
    List<ResponseChangeDto> notes = new ArrayList<>();
    Set<UUID> sent = new LinkedHashSet<>();
    for (ResponseChangeDto item : items) {
      CatalogControl control = controls.get(item.controlId());
      if (control == null) {
        throw new ResourceNotFoundException("Control", item.controlId());
      }
      if (profileControls != null && !profileControls.contains(control.getId())) {
        throw new InvalidRequestException(
            "El control "
                + control.getCode()
                + " no pertenece al perfil comunitario de esta evaluación");
      }
      if (applyRule && Boolean.TRUE.equals(item.noteOnly())) {
        // Se aplica después de la regla, que puede ser la que crea la marca.
        notes.add(item);
        addRequirement(requirements, control);
        continue;
      }
      sent.add(control.getId());
      if (applyAnswer(batch, control, item, applyRule, conflicts)) {
        addRequirement(requirements, control);
      }
    }
    if (applyRule && !requirements.isEmpty()) {
      applyRequirementRule(batch, requirements, profileControls);
    }
    for (ResponseChangeDto item : notes) {
      sent.add(item.controlId());
      applyNote(batch, controls.get(item.controlId()), item, conflicts);
    }

    List<EvaluationChange> history = new ArrayList<>();
    batch.controls.forEach(
        (controlId, control) -> {
          Snapshot old = batch.before.get(controlId);
          EvaluationResponse row = batch.rows.get(controlId);
          Snapshot current = Snapshot.of(row);
          if (old.compliant() == null && current.compliant() == null) {
            return;
          }
          history.add(
              EvaluationChange.builder()
                  .evaluation(eval)
                  .control(control)
                  .previousCompliant(old.compliant())
                  .previousText(old.observations())
                  .previousChangedBy(old.by())
                  .previousChangedAt(old.at())
                  .compliant(current.compliant())
                  .newText(current.observations())
                  .automatic(batch.byRule.contains(controlId))
                  .changedBy(id(author))
                  .changedAt(batch.now)
                  .build());
        });
    if (!history.isEmpty()) {
      changeRepo.saveAll(history);
    }
    if (applyRule) {
      Set<UUID> conflicted =
          conflicts.stream().map(SaveConflictDto::controlId).collect(Collectors.toSet());
      Set<UUID> report = new LinkedHashSet<>(batch.byRule);
      for (UUID controlId : sent) {
        EvaluationResponse row = batch.rows.get(controlId);
        if ((row != null && row.isAutomatic())
            || notes.stream().anyMatch(n -> n.controlId().equals(controlId))) {
          report.add(controlId);
        }
      }
      report.removeAll(conflicted);
      for (UUID controlId : report) {
        EvaluationResponse row = batch.rows.get(controlId);
        synced.add(
            new SyncedResponseDto(
                controlId, row == null ? null : toResponseDto(row), batch.replaced.get(controlId)));
      }
    }
    return history.size();
  }

  private static void addRequirement(Set<UUID> requirements, CatalogControl control) {
    if (control.getRequirement() != null) {
      requirements.add(control.getRequirement().getId());
    }
  }

  /**
   * Guarda la respuesta propia de un control. Sobre un control marcado automáticamente cambia lo
   * que se restaurará; la marca la quita solo la regla.
   *
   * @return si cambió la respuesta (cumple / no cumple), que es lo que puede mover la regla
   */
  private boolean applyAnswer(
      Batch batch,
      CatalogControl control,
      ResponseChangeDto item,
      boolean applyRule,
      List<SaveConflictDto> conflicts) {
    boolean compliant = Boolean.TRUE.equals(item.compliant());
    EvaluationResponse current = batch.rows.get(control.getId());
    ResponseStateDto wanted = new ResponseStateDto(true, compliant, item.observations());
    boolean same = applyRule ? matches(current, wanted) : matchesEffective(current, wanted);
    if (same) {
      return false;
    }
    if (item.expected() != null
        && item.expected().stream().noneMatch(state -> matches(current, state))) {
      conflicts.add(toConflict(control.getId(), current));
      return false;
    }
    batch.touch(control);
    if (current != null && current.isAutomatic() && applyRule) {
      boolean moved = !Objects.equals(current.getOwnCompliant(), compliant);
      current.setOwnCompliant(compliant);
      current.setOwnRespondedBy(batch.author);
      current.setOwnRespondedAt(batch.now);
      current.setObservations(item.observations());
      batch.rows.put(control.getId(), respRepo.save(current));
      return moved;
    }
    boolean moved = current == null || Boolean.TRUE.equals(current.getCompliant()) != compliant;
    EvaluationResponse response = current == null ? newResponse(batch.eval, control) : current;
    clearAutomatic(response);
    response.setCompliant(compliant);
    response.setObservations(item.observations());
    response.setRespondedBy(batch.author);
    response.setRespondedAt(batch.now);
    batch.rows.put(control.getId(), respRepo.save(response));
    return moved;
  }

  /** Observación de un control marcado automáticamente que no tiene respuesta propia. */
  private void applyNote(
      Batch batch,
      CatalogControl control,
      ResponseChangeDto item,
      List<SaveConflictDto> conflicts) {
    EvaluationResponse row = batch.rows.get(control.getId());
    if (row == null) {
      return; // El control no quedó marcado: la observación sigue solo en el navegador.
    }
    ResponseStateDto wanted = new ResponseStateDto(false, false, item.observations());
    if (matches(row, wanted)) {
      return;
    }
    if (item.expected() != null
        && item.expected().stream().noneMatch(state -> matches(row, state))) {
      conflicts.add(toConflict(control.getId(), row));
      return;
    }
    if (!row.isAutomatic() || row.getOwnCompliant() != null) {
      conflicts.add(toConflict(control.getId(), row));
      return;
    }
    batch.touch(control);
    row.setObservations(item.observations());
    batch.rows.put(control.getId(), respRepo.save(row));
  }

  /**
   * RF-EVA-05, igual que la pantalla: en cada Requisito, los controles de nivel superior al primero
   * con un «No cumple» respondido quedan en «No cumple» automático; el resto recupera lo propio.
   */
  private void applyRequirementRule(
      Batch batch, Set<UUID> requirements, Set<UUID> profileControls) {
    Map<UUID, List<CatalogControl>> byRequirement =
        controlRepo.findByRequirementIdIn(requirements).stream()
            .filter(c -> profileControls == null || profileControls.contains(c.getId()))
            .collect(Collectors.groupingBy(c -> c.getRequirement().getId()));
    byRequirement
        .values()
        .forEach(
            controls -> {
              OptionalInt failed =
                  controls.stream()
                      .filter(c -> ownAnswer(batch.rows.get(c.getId())).equals(Optional.of(false)))
                      .mapToInt(CatalogControl::getTargetLevel)
                      .min();
              for (CatalogControl control : controls) {
                if (failed.isPresent() && control.getTargetLevel() > failed.getAsInt()) {
                  mark(batch, control);
                } else {
                  unmark(batch, control);
                }
              }
            });
  }

  private void mark(Batch batch, CatalogControl control) {
    EvaluationResponse row = batch.rows.get(control.getId());
    // Ya marcado, o respondido «No cumple» por una persona: no hay nada que cambiar.
    if (row != null && (row.isAutomatic() || !Boolean.TRUE.equals(row.getCompliant()))) {
      return;
    }
    batch.touch(control);
    batch.byRule.add(control.getId());
    EvaluationResponse response = row == null ? newResponse(batch.eval, control) : row;
    if (row != null) {
      User previous = row.getRespondedBy();
      if (previous != null && !Objects.equals(previous.getId(), id(batch.author))) {
        batch.replaced.put(control.getId(), name(previous));
      }
      response.setOwnCompliant(row.getCompliant());
      response.setOwnRespondedBy(previous);
      response.setOwnRespondedAt(row.getRespondedAt());
    }
    response.setAutomatic(true);
    response.setCompliant(false);
    response.setRespondedBy(batch.author);
    response.setRespondedAt(batch.now);
    batch.rows.put(control.getId(), respRepo.save(response));
  }

  private void unmark(Batch batch, CatalogControl control) {
    EvaluationResponse row = batch.rows.get(control.getId());
    if (row == null || !row.isAutomatic()) {
      return;
    }
    batch.touch(control);
    batch.byRule.add(control.getId());
    if (row.getOwnCompliant() == null) {
      batch.rows.remove(control.getId());
      respRepo.delete(row);
      return;
    }
    // Vuelve la respuesta propia, con su autor y su fecha.
    row.setCompliant(row.getOwnCompliant());
    row.setRespondedBy(row.getOwnRespondedBy());
    if (row.getOwnRespondedAt() != null) {
      row.setRespondedAt(row.getOwnRespondedAt());
    }
    clearAutomatic(row);
    batch.rows.put(control.getId(), respRepo.save(row));
  }

  private static EvaluationResponse newResponse(Evaluation eval, CatalogControl control) {
    EvaluationResponse response = new EvaluationResponse();
    response.setEvaluation(eval);
    response.setControl(control);
    return response;
  }

  private static void clearAutomatic(EvaluationResponse response) {
    response.setAutomatic(false);
    response.setOwnCompliant(null);
    response.setOwnRespondedBy(null);
    response.setOwnRespondedAt(null);
  }

  /** La respuesta que dio una persona, si dio alguna. */
  private static Optional<Boolean> ownAnswer(EvaluationResponse r) {
    if (r == null) {
      return Optional.empty();
    }
    return r.isAutomatic()
        ? Optional.ofNullable(r.getOwnCompliant())
        : Optional.of(Boolean.TRUE.equals(r.getCompliant()));
  }

  private int applyComments(
      Evaluation eval,
      List<SubcategoryCommentChangeDto> items,
      User author,
      List<SaveConflictDto> conflicts) {
    OffsetDateTime now = OffsetDateTime.now();
    List<EvaluationChange> history = new ArrayList<>();
    for (SubcategoryCommentChangeDto item : items) {
      CatalogSubcategory subcategory =
          subcategoryRepo
              .findById(item.subcategoryId())
              .orElseThrow(
                  () -> new ResourceNotFoundException("Subcategoría", item.subcategoryId()));
      Optional<EvaluationSubcategoryComment> existing =
          commentRepo.findByEvaluationIdAndSubcategoryId(eval.getId(), item.subcategoryId());
      String current = existing.map(c -> strip(c.getComment())).orElse("");
      String text = strip(item.comment());
      if (text.equals(current)) {
        continue;
      }
      if (item.expected() != null
          && item.expected().stream().noneMatch(value -> strip(value).equals(current))) {
        conflicts.add(toConflict(item.subcategoryId(), existing.orElse(null)));
        continue;
      }
      history.add(
          EvaluationChange.builder()
              .evaluation(eval)
              .subcategory(subcategory)
              .previousText(existing.map(EvaluationSubcategoryComment::getComment).orElse(null))
              .newText(text.isEmpty() ? null : text)
              .previousChangedBy(existing.map(c -> id(c.getUpdatedBy())).orElse(null))
              .previousChangedAt(
                  existing.map(EvaluationSubcategoryComment::getUpdatedAt).orElse(null))
              .changedBy(id(author))
              .changedAt(now)
              .build());
      if (text.isEmpty()) {
        existing.ifPresent(commentRepo::delete);
      } else {
        EvaluationSubcategoryComment entity = existing.orElseGet(EvaluationSubcategoryComment::new);
        entity.setEvaluation(eval);
        entity.setSubcategory(subcategory);
        entity.setComment(text);
        entity.setUpdatedBy(author);
        entity.setUpdatedAt(now);
        commentRepo.save(entity);
      }
    }
    if (!history.isEmpty()) {
      changeRepo.saveAll(history);
    }
    return history.size();
  }

  /**
   * Deja en la bitácora una entrada con el cambio neto de todo lo que todavía no figuraba en
   * ninguna. Sin nada neto que informar (nada pendiente, o se volvió al valor registrado) no hay
   * entrada.
   *
   * @return si se escribió la entrada
   */
  private boolean recordPending(UUID evaluationId, String origin) {
    return record(evaluationId, changeRepo.findPendingForUpdate(evaluationId), origin);
  }

  private boolean record(UUID evaluationId, List<EvaluationChange> pending, String origin) {
    if (pending.isEmpty()) {
      return false;
    }
    UUID recorder = id(currentUser.currentUser().orElse(null));
    Map<UUID, List<EvaluationChange>> byControl = new LinkedHashMap<>();
    Map<UUID, List<EvaluationChange>> bySubcategory = new LinkedHashMap<>();
    OffsetDateTime now = OffsetDateTime.now();
    for (EvaluationChange c : pending) {
      if (c.getControl() != null) {
        byControl.computeIfAbsent(c.getControl().getId(), k -> new ArrayList<>()).add(c);
      } else {
        bySubcategory.computeIfAbsent(c.getSubcategory().getId(), k -> new ArrayList<>()).add(c);
      }
      c.setRecordedAt(now);
    }
    changeRepo.saveAll(pending);

    List<Map<String, Object>> controls = new ArrayList<>();
    byControl.forEach(
        (controlId, changes) -> {
          EvaluationChange first = changes.get(0);
          EvaluationChange last = changes.get(changes.size() - 1);
          boolean observationsChanged =
              !text(first.getPreviousText()).equals(text(last.getNewText()));
          if (Objects.equals(first.getPreviousCompliant(), last.getCompliant())
              && !observationsChanged) {
            return;
          }
          Map<String, Object> item = new LinkedHashMap<>();
          item.put("controlId", controlId.toString());
          item.put("code", first.getControl().getCode());
          item.put("from", first.getPreviousCompliant());
          item.put("to", last.getCompliant());
          item.put("observationsChanged", observationsChanged);
          if (last.isAutomatic()) {
            item.put("automatic", true);
          }
          addOtherAuthors(item, changes, recorder);
          controls.add(item);
        });

    List<Map<String, Object>> comments = new ArrayList<>();
    bySubcategory.forEach(
        (subcategoryId, changes) -> {
          EvaluationChange first = changes.get(0);
          String before = text(first.getPreviousText());
          String after = text(changes.get(changes.size() - 1).getNewText());
          if (before.equals(after)) {
            return;
          }
          Map<String, Object> item = new LinkedHashMap<>();
          item.put("subcategoryId", subcategoryId.toString());
          item.put("name", first.getSubcategory().getName());
          item.put("change", before.isEmpty() ? "ADDED" : after.isEmpty() ? "REMOVED" : "UPDATED");
          addOtherAuthors(item, changes, recorder);
          comments.add(item);
        });

    if (controls.isEmpty() && comments.isEmpty()) {
      return false;
    }
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("origin", origin);
    payload.put("controls", controls);
    payload.put("subcategoryComments", comments);
    auditLog.record(ACTION, "evaluation:" + evaluationId, toJson(payload));
    return true;
  }

  /** Ids de quienes hicieron los cambios, solo si alguno no es quien los registra. */
  private static void addOtherAuthors(
      Map<String, Object> item, List<EvaluationChange> changes, UUID recorder) {
    if (changes.stream().allMatch(c -> Objects.equals(c.getChangedBy(), recorder))) {
      return;
    }
    item.put(
        "changedBy",
        changes.stream()
            .map(EvaluationChange::getChangedBy)
            .filter(Objects::nonNull)
            .map(UUID::toString)
            .distinct()
            .toList());
  }

  private static String toJson(Map<String, Object> payload) {
    try {
      return JSON.writeValueAsString(payload);
    } catch (JacksonException e) {
      throw new IllegalStateException("No se pudo armar el detalle de la bitácora", e);
    }
  }

  /** Compara contra la respuesta propia: la marca automática no cuenta como respuesta de nadie. */
  private static boolean matches(EvaluationResponse current, ResponseStateDto state) {
    if (state == null) {
      return false;
    }
    Optional<Boolean> own = ownAnswer(current);
    if (own.isEmpty()) {
      return !state.answered()
          && (current == null
              || text(state.observations()).equals(text(current.getObservations())));
    }
    return state.answered()
        && state.compliant() == own.get()
        && text(state.observations()).equals(text(current.getObservations()));
  }

  private static boolean matchesEffective(EvaluationResponse current, ResponseStateDto state) {
    return current != null
        && state.compliant() == Boolean.TRUE.equals(current.getCompliant())
        && text(state.observations()).equals(text(current.getObservations()));
  }

  private static SaveConflictDto toConflict(UUID controlId, EvaluationResponse current) {
    User author =
        current == null
            ? null
            : current.isAutomatic() ? current.getOwnRespondedBy() : current.getRespondedBy();
    return new SaveConflictDto(
        controlId,
        null,
        current == null ? null : toResponseDto(current),
        null,
        name(author),
        current == null ? null : current.getRespondedAt());
  }

  private static SaveConflictDto toConflict(
      UUID subcategoryId, EvaluationSubcategoryComment current) {
    return new SaveConflictDto(
        null,
        subcategoryId,
        null,
        current == null ? "" : current.getComment(),
        current == null ? null : name(current.getUpdatedBy()),
        current == null ? null : current.getUpdatedAt());
  }

  private static EvaluationResponseDto toResponseDto(EvaluationResponse r) {
    return new EvaluationResponseDto(
        r.getId(),
        r.getEvaluation().getId(),
        r.getControl().getId(),
        r.getCompliant(),
        r.getObservations(),
        id(r.getRespondedBy()),
        r.getRespondedAt(),
        r.isAutomatic(),
        r.getOwnCompliant());
  }

  private static SubcategoryCommentDto toCommentDto(EvaluationSubcategoryComment c) {
    return new SubcategoryCommentDto(
        c.getSubcategory().getId(),
        c.getComment(),
        id(c.getUpdatedBy()),
        c.getUpdatedAt(),
        name(c.getUpdatedBy()));
  }

  private static UUID id(User user) {
    return user == null ? null : user.getId();
  }

  private static String name(User user) {
    return user == null ? null : (user.getFirstName() + " " + user.getLastName()).trim();
  }

  private static String text(String value) {
    return value == null ? "" : value;
  }

  private static String strip(String value) {
    return value == null ? "" : value.strip();
  }
}
