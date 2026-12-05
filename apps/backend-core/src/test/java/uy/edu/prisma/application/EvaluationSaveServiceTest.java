package uy.edu.prisma.application;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.security.access.AccessDeniedException;
import uy.edu.prisma.domain.entity.*;
import uy.edu.prisma.domain.exception.InvalidRequestException;
import uy.edu.prisma.domain.exception.ResourceNotFoundException;
import uy.edu.prisma.domain.repository.*;
import uy.edu.prisma.web.dto.Dto.EvaluationResponseDto;
import uy.edu.prisma.web.dto.Dto.ResponseChangeDto;
import uy.edu.prisma.web.dto.Dto.ResponseStateDto;
import uy.edu.prisma.web.dto.Dto.SaveMode;
import uy.edu.prisma.web.dto.Dto.SaveProgressDto;
import uy.edu.prisma.web.dto.Dto.SaveProgressResultDto;
import uy.edu.prisma.web.dto.Dto.SaveResponseDto;
import uy.edu.prisma.web.dto.Dto.SaveSubcategoryCommentDto;
import uy.edu.prisma.web.dto.Dto.SubcategoryCommentChangeDto;
import uy.edu.prisma.web.dto.Dto.SubcategoryCommentDto;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class EvaluationSaveServiceTest {

  @Mock private EvaluationRepository evalRepo;
  @Mock private EvaluationResponseRepository respRepo;
  @Mock private EvaluationSubcategoryCommentRepository commentRepo;
  @Mock private EvaluationChangeRepository changeRepo;
  @Mock private CatalogControlRepository controlRepo;
  @Mock private CatalogSubcategoryRepository subcategoryRepo;
  @Mock private CurrentUserService currentUser;
  @Mock private AuditLogService auditLog;

  private final List<EvaluationResponse> responses = new ArrayList<>();
  private final List<EvaluationSubcategoryComment> comments = new ArrayList<>();
  private final List<EvaluationChange> history = new ArrayList<>();

  private EvaluationSaveService service;
  private Evaluation eval;
  private CatalogControl first;
  private CatalogControl second;
  private CatalogSubcategory subcategory;
  private User ana;
  private User bruno;

  @BeforeEach
  void setUp() {
    service =
        new EvaluationSaveService(
            evalRepo,
            respRepo,
            commentRepo,
            changeRepo,
            controlRepo,
            subcategoryRepo,
            currentUser,
            auditLog);
    eval =
        Evaluation.builder()
            .id(UUID.randomUUID())
            .organization(Organization.builder().id(UUID.randomUUID()).build())
            .status(Evaluation.Status.IN_PROGRESS)
            .build();
    first = CatalogControl.builder().id(UUID.randomUUID()).code("GV.1-1").build();
    second = CatalogControl.builder().id(UUID.randomUUID()).code("GV.1-2").build();
    subcategory = CatalogSubcategory.builder().id(UUID.randomUUID()).name("Misión").build();
    ana = User.builder().id(UUID.randomUUID()).firstName("Ana").lastName("Pérez").build();
    bruno = User.builder().id(UUID.randomUUID()).firstName("Bruno").lastName("Silva").build();

    when(evalRepo.findByIdForUpdate(eval.getId())).thenReturn(Optional.of(eval));
    when(currentUser.currentUser()).thenReturn(Optional.of(ana));
    when(controlRepo.findAllById(any())).thenReturn(List.of(first, second));
    when(subcategoryRepo.findById(subcategory.getId())).thenReturn(Optional.of(subcategory));
    when(respRepo.findByEvaluationId(eval.getId())).thenAnswer(inv -> List.copyOf(responses));
    when(respRepo.findByEvaluationIdAndControlId(eq(eval.getId()), any()))
        .thenAnswer(
            inv ->
                responses.stream()
                    .filter(r -> r.getControl().getId().equals(inv.getArgument(1)))
                    .findFirst());
    when(respRepo.save(any(EvaluationResponse.class)))
        .thenAnswer(
            inv -> {
              EvaluationResponse r = inv.getArgument(0);
              if (!responses.contains(r)) responses.add(r);
              return r;
            });
    when(commentRepo.findByEvaluationIdAndSubcategoryId(eval.getId(), subcategory.getId()))
        .thenAnswer(inv -> comments.stream().findFirst());
    when(commentRepo.save(any(EvaluationSubcategoryComment.class)))
        .thenAnswer(
            inv -> {
              EvaluationSubcategoryComment c = inv.getArgument(0);
              if (!comments.contains(c)) comments.add(c);
              return c;
            });
    doAnswer(inv -> comments.remove(inv.<EvaluationSubcategoryComment>getArgument(0)))
        .when(commentRepo)
        .delete(any(EvaluationSubcategoryComment.class));
    when(changeRepo.saveAll(anyList()))
        .thenAnswer(
            inv -> {
              List<EvaluationChange> list = inv.getArgument(0);
              list.stream().filter(c -> !history.contains(c)).forEach(history::add);
              return list;
            });
    when(changeRepo.findPendingForUpdate(eval.getId()))
        .thenAnswer(inv -> history.stream().filter(c -> c.getRecordedAt() == null).toList());
  }

  private static ResponseChangeDto answer(CatalogControl control, boolean compliant) {
    return new ResponseChangeDto(control.getId(), compliant, "", null);
  }

  private SaveProgressResultDto save(SaveMode mode, ResponseChangeDto... items) {
    return service.save(eval.getId(), new SaveProgressDto(mode, List.of(items), List.of()));
  }

  private EvaluationResponse existing(CatalogControl control, boolean compliant) {
    EvaluationResponse r =
        EvaluationResponse.builder()
            .id(UUID.randomUUID())
            .evaluation(eval)
            .control(control)
            .compliant(compliant)
            .observations("")
            .respondedBy(bruno)
            .respondedAt(OffsetDateTime.now().minusDays(3))
            .build();
    responses.add(r);
    return r;
  }

  private JsonNode recordedPayload() throws Exception {
    ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
    verify(auditLog)
        .record(eq("SAVE_PROGRESS"), eq("evaluation:" + eval.getId()), payload.capture());
    return new ObjectMapper().readTree(payload.getValue());
  }

  @Test
  void anUnchangedResponseKeepsItsAuthorAndDateAndLeavesNoEntry() {
    EvaluationResponse r = existing(first, true);
    OffsetDateTime before = r.getRespondedAt();

    SaveProgressResultDto result = save(SaveMode.MANUAL, answer(first, true));

    assertEquals(0, result.changed());
    assertFalse(result.auditEntryRecorded());
    assertSame(bruno, r.getRespondedBy());
    assertEquals(before, r.getRespondedAt());
    verify(respRepo, never()).save(any());
    verifyNoInteractions(auditLog);
  }

  @Test
  void autosavePersistsWithoutAuditEntryAndTheNextManualSaveRecordsIt() throws Exception {
    SaveProgressResultDto auto = save(SaveMode.AUTO, answer(first, true));

    assertEquals(1, auto.changed());
    assertFalse(auto.auditEntryRecorded());
    assertEquals(1, responses.size());
    verifyNoInteractions(auditLog);

    SaveProgressResultDto manual = save(SaveMode.MANUAL, answer(second, false));

    assertTrue(manual.auditEntryRecorded());
    JsonNode payload = recordedPayload();
    assertEquals("MANUAL", payload.get("origin").asText());
    assertEquals(2, payload.get("controls").size());
    assertEquals("GV.1-1", payload.get("controls").get(0).get("code").asText());
    assertTrue(payload.get("controls").get(0).get("from").isNull());
    assertTrue(payload.get("controls").get(0).get("to").asBoolean());
    assertFalse(payload.get("controls").get(0).has("changedBy"));
    assertTrue(history.stream().allMatch(c -> c.getRecordedAt() != null));

    // Ya registrado: otro guardado manual sin cambios no deja nada.
    assertFalse(save(SaveMode.MANUAL).auditEntryRecorded());
    verify(auditLog, times(1)).record(any(), any(), any());
  }

  @Test
  void theEntryShowsTheNetChangeAndWhoElseMadeIt() throws Exception {
    existing(first, false);
    when(currentUser.currentUser()).thenReturn(Optional.of(bruno));
    save(SaveMode.AUTO, answer(first, true));
    when(currentUser.currentUser()).thenReturn(Optional.of(ana));
    save(SaveMode.MANUAL, new ResponseChangeDto(first.getId(), true, "con nota", null));

    JsonNode item = recordedPayload().get("controls").get(0);

    assertFalse(item.get("from").asBoolean());
    assertTrue(item.get("to").asBoolean());
    assertTrue(item.get("observationsChanged").asBoolean());
    assertEquals(2, item.get("changedBy").size());
  }

  @Test
  void goingBackToTheRecordedValueLeavesNoEmptyEntry() {
    existing(first, false);
    save(SaveMode.AUTO, answer(first, true));
    save(SaveMode.AUTO, answer(first, false));

    assertFalse(save(SaveMode.MANUAL).auditEntryRecorded());

    verifyNoInteractions(auditLog);
    assertTrue(history.stream().allMatch(c -> c.getRecordedAt() != null));
  }

  @Test
  void aLaterChangeOnTheServerIsReportedAndNotOverwritten() {
    EvaluationResponse r = existing(first, true);
    ResponseChangeDto mine =
        new ResponseChangeDto(
            first.getId(), false, "", List.of(new ResponseStateDto(false, false, null)));

    SaveProgressResultDto result = save(SaveMode.AUTO, mine, answer(second, true));

    assertTrue(r.getCompliant());
    assertEquals(1, result.changed());
    assertEquals(1, result.conflicts().size());
    assertEquals(first.getId(), result.conflicts().get(0).controlId());
    assertTrue(result.conflicts().get(0).response().compliant());
    assertEquals("Bruno Silva", result.conflicts().get(0).changedByName());
  }

  @Test
  void anExpectedValueOrOneAlreadySentIsNotAConflict() {
    EvaluationResponse r = existing(first, true);
    ResponseChangeDto retry =
        new ResponseChangeDto(
            first.getId(),
            false,
            "",
            List.of(
                new ResponseStateDto(false, false, null), new ResponseStateDto(true, true, null)));

    SaveProgressResultDto result = save(SaveMode.AUTO, retry);

    assertTrue(result.conflicts().isEmpty());
    assertFalse(r.getCompliant());
    assertSame(ana, r.getRespondedBy());
    assertEquals(bruno.getId(), history.get(0).getPreviousChangedBy());
  }

  @Test
  void subcategoryCommentsFollowTheSameRules() throws Exception {
    SubcategoryCommentChangeDto add =
        new SubcategoryCommentChangeDto(subcategory.getId(), "  nota ", List.of(""));
    service.save(eval.getId(), new SaveProgressDto(SaveMode.AUTO, null, List.of(add)));
    assertEquals("nota", comments.get(0).getComment());

    SubcategoryCommentChangeDto stale =
        new SubcategoryCommentChangeDto(subcategory.getId(), "otra", List.of(""));
    SaveProgressResultDto result =
        service.save(eval.getId(), new SaveProgressDto(SaveMode.MANUAL, null, List.of(stale)));

    assertEquals("nota", result.conflicts().get(0).comment());
    assertEquals("nota", comments.get(0).getComment());
    JsonNode item = recordedPayload().get("subcategoryComments").get(0);
    assertEquals("ADDED", item.get("change").asText());
    assertEquals("Misión", item.get("name").asText());
  }

  @Test
  void pendingChangesAreRecordedWhenTheStatusChanges() throws Exception {
    save(SaveMode.AUTO, answer(first, true));

    service.onStatusChanged(
        new EvaluationStatusChangedEvent(
            eval.getId(),
            eval.getOrganization().getId(),
            Evaluation.Status.IN_PROGRESS,
            Evaluation.Status.READY_FOR_AUDIT));

    assertEquals("STATUS_CHANGE", recordedPayload().get("origin").asText());
    service.onDeleting(new EvaluationDeletingEvent(eval.getId()));
    verify(auditLog, times(1)).record(any(), any(), any());
  }

  // ---- Marca automática por Requisito (RF-EVA-05) ----

  /** {@code first} (nivel 1) y {@code second} (nivel 2) del mismo Requisito. */
  private void sameRequirement() {
    CatalogRequirement requirement = CatalogRequirement.builder().id(UUID.randomUUID()).build();
    first.setRequirement(requirement);
    first.setTargetLevel(1);
    second.setRequirement(requirement);
    second.setTargetLevel(2);
    when(controlRepo.findByRequirementIdIn(any())).thenReturn(List.of(first, second));
    doAnswer(inv -> responses.remove(inv.<EvaluationResponse>getArgument(0)))
        .when(respRepo)
        .delete(any(EvaluationResponse.class));
  }

  private EvaluationResponse stored(CatalogControl control) {
    return responses.stream().filter(r -> r.getControl() == control).findFirst().orElse(null);
  }

  @Test
  void aFailedLevelMarksTheHigherOnesAndFixingItRemovesTheMark() {
    sameRequirement();

    SaveProgressResultDto marked = save(SaveMode.AUTO, answer(first, false));

    assertEquals(2, marked.changed());
    assertTrue(stored(second).isAutomatic());
    assertFalse(stored(second).getCompliant());
    assertNull(stored(second).getOwnCompliant());
    assertEquals(second.getId(), marked.synced().get(0).controlId());
    assertTrue(marked.synced().get(0).response().automatic());
    assertNull(marked.synced().get(0).replacedAnswerOf());
    verifyNoInteractions(auditLog);

    SaveProgressResultDto reverted = save(SaveMode.AUTO, answer(first, true));

    assertNull(stored(second));
    assertNull(reverted.synced().get(0).response());
    assertTrue(reverted.conflicts().isEmpty());
    // Se volvió a sin respuesta: en la bitácora solo figura el control respondido.
    save(SaveMode.MANUAL);
    ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
    verify(auditLog).record(eq("SAVE_PROGRESS"), any(), payload.capture());
    assertTrue(payload.getValue().contains("GV.1-1"));
    assertFalse(payload.getValue().contains("GV.1-2"));
  }

  @Test
  void theMarkOverSomeoneElsesAnswerIsReportedAndTheAnswerComesBackAsItWas() throws Exception {
    sameRequirement();
    EvaluationResponse other = existing(second, true);
    OffsetDateTime when = other.getRespondedAt();

    SaveProgressResultDto marked = save(SaveMode.MANUAL, answer(first, false));

    assertFalse(other.getCompliant());
    assertEquals(Boolean.TRUE, other.getOwnCompliant());
    assertSame(bruno, other.getOwnRespondedBy());
    assertEquals("Bruno Silva", marked.synced().get(0).replacedAnswerOf());
    assertTrue(recordedPayload().get("controls").get(1).get("automatic").asBoolean());

    save(SaveMode.AUTO, answer(first, true));

    assertTrue(other.getCompliant());
    assertFalse(other.isAutomatic());
    assertSame(bruno, other.getRespondedBy());
    assertEquals(when, other.getRespondedAt());
  }

  @Test
  void answeringAMarkedControlKeepsTheMarkAndIsNotAConflict() {
    sameRequirement();
    save(SaveMode.AUTO, answer(first, false));

    SaveProgressResultDto result =
        save(
            SaveMode.AUTO,
            new ResponseChangeDto(
                second.getId(), true, "", List.of(new ResponseStateDto(false, false, null))));

    assertTrue(result.conflicts().isEmpty());
    assertTrue(stored(second).isAutomatic());
    assertFalse(stored(second).getCompliant());
    assertEquals(Boolean.TRUE, stored(second).getOwnCompliant());
    assertTrue(result.synced().get(0).response().ownCompliant());
  }

  @Test
  void aNoteOnAMarkedControlIsSavedWithoutBecomingAnAnswer() {
    sameRequirement();
    ResponseChangeDto note =
        new ResponseChangeDto(
            second.getId(),
            false,
            "pendiente",
            List.of(new ResponseStateDto(false, false, null)),
            true);

    SaveProgressResultDto result = save(SaveMode.AUTO, answer(first, false), note);

    assertTrue(result.conflicts().isEmpty());
    assertEquals("pendiente", stored(second).getObservations());
    assertNull(stored(second).getOwnCompliant());

    SaveProgressResultDto stale =
        save(
            SaveMode.AUTO,
            new ResponseChangeDto(
                second.getId(),
                false,
                "otra",
                List.of(new ResponseStateDto(false, false, null)),
                true));
    assertEquals(1, stale.conflicts().size());
    assertEquals("pendiente", stored(second).getObservations());
  }

  @Test
  void aNoteWithoutAMarkIsNotSaved() {
    sameRequirement();

    SaveProgressResultDto result =
        save(SaveMode.AUTO, new ResponseChangeDto(second.getId(), false, "pendiente", null, true));

    assertEquals(0, result.changed());
    assertNull(result.synced().get(0).response());
    assertTrue(responses.isEmpty());
  }

  @Test
  void aTriggerInConflictMarksNothing() {
    sameRequirement();
    existing(first, true);

    SaveProgressResultDto result =
        save(
            SaveMode.AUTO,
            new ResponseChangeDto(
                first.getId(), false, "", List.of(new ResponseStateDto(false, false, null))));

    assertEquals(1, result.conflicts().size());
    assertTrue(result.synced().isEmpty());
    assertNull(stored(second));
  }

  @Test
  void savingWithoutChangesDoesNotApplyTheRuleToOldData() {
    sameRequirement();
    existing(first, false);
    EvaluationResponse higher = existing(second, true);

    SaveProgressResultDto result = save(SaveMode.MANUAL, answer(first, false));

    assertEquals(0, result.changed());
    assertTrue(higher.getCompliant());
    verifyNoInteractions(auditLog);
  }

  @Test
  void theSingleResponseEndpointStoresExactlyWhatItReceives() {
    sameRequirement();
    save(SaveMode.AUTO, answer(first, false));

    EvaluationResponseDto result =
        service.saveResponse(eval.getId(), new SaveResponseDto(second.getId(), true, null));

    assertTrue(result.compliant());
    assertFalse(result.automatic());
  }

  // ---- Guardado explícito de un solo elemento ----

  @Test
  void saveResponseCreatesItAndRecordsOneEntry() {
    EvaluationResponseDto result =
        service.saveResponse(eval.getId(), new SaveResponseDto(first.getId(), true, "nota"));

    assertTrue(result.compliant());
    assertEquals("nota", result.observations());
    assertEquals(ana.getId(), result.respondedBy());
    verify(auditLog).record(eq("SAVE_PROGRESS"), any(), any());
  }

  @Test
  void saveResponseThrowsWhenEvaluationOrControlAreMissing() {
    SaveResponseDto dto = new SaveResponseDto(UUID.randomUUID(), true, null);

    assertThrows(
        ResourceNotFoundException.class, () -> service.saveResponse(UUID.randomUUID(), dto));
    assertThrows(ResourceNotFoundException.class, () -> service.saveResponse(eval.getId(), dto));
  }

  @Test
  void aControlOutsideTheCommunityProfileIsRejected() {
    eval.setCommunityProfile(CommunityProfile.builder().controls(Set.of(first)).build());

    assertThrows(InvalidRequestException.class, () -> save(SaveMode.AUTO, answer(second, true)));
    assertEquals(1, save(SaveMode.AUTO, answer(first, true)).changed());
  }

  @Test
  void closedEvaluationsRejectEveryWrite() {
    for (Evaluation.Status status :
        List.of(
            Evaluation.Status.READY_FOR_AUDIT,
            Evaluation.Status.IN_AUDIT,
            Evaluation.Status.APPROVED,
            Evaluation.Status.ARCHIVED)) {
      eval.setStatus(status);
      assertThrows(InvalidRequestException.class, () -> save(SaveMode.AUTO, answer(first, true)));
      assertThrows(
          InvalidRequestException.class,
          () ->
              service.saveSubcategoryComment(
                  eval.getId(), subcategory.getId(), new SaveSubcategoryCommentDto("x")));
    }
    verify(respRepo, never()).save(any());
    verify(commentRepo, never()).save(any());
  }

  @Test
  void anotherOrganizationIsRejected() {
    doThrow(new AccessDeniedException("403")).when(currentUser).assertOrganizationAccess(any());

    assertThrows(AccessDeniedException.class, () -> save(SaveMode.AUTO, answer(first, true)));
    verify(respRepo, never()).save(any());
  }

  @Test
  void saveSubcategoryCommentCreatesUpdatesAndDeletes() {
    SubcategoryCommentDto created =
        service.saveSubcategoryComment(
            eval.getId(), subcategory.getId(), new SaveSubcategoryCommentDto("  nota  "));
    assertEquals("nota", created.comment());
    assertEquals("Ana Pérez", created.updatedByName());

    SubcategoryCommentDto updated =
        service.saveSubcategoryComment(
            eval.getId(), subcategory.getId(), new SaveSubcategoryCommentDto("nuevo"));
    assertEquals("nuevo", updated.comment());

    SubcategoryCommentDto deleted =
        service.saveSubcategoryComment(
            eval.getId(), subcategory.getId(), new SaveSubcategoryCommentDto("   "));
    assertNull(deleted.comment());
    assertNull(deleted.updatedByName());
    assertTrue(comments.isEmpty());
    verify(auditLog, times(3)).record(eq("SAVE_PROGRESS"), any(), any());
  }
}
