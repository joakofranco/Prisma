package uy.edu.prisma.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import uy.edu.prisma.domain.entity.CatalogControl;
import uy.edu.prisma.domain.entity.Evaluation;
import uy.edu.prisma.domain.entity.EvaluationChange;
import uy.edu.prisma.domain.entity.EvaluationResponse;
import uy.edu.prisma.domain.entity.Organization;
import uy.edu.prisma.domain.entity.User;
import uy.edu.prisma.domain.exception.ResourceNotFoundException;
import uy.edu.prisma.domain.repository.EvaluationChangeRepository;
import uy.edu.prisma.domain.repository.EvaluationRepository;
import uy.edu.prisma.domain.repository.EvaluationResponseRepository;
import uy.edu.prisma.domain.repository.UserRepository;
import uy.edu.prisma.web.dto.Dto.ResponseObservationDto;

class ResponseObservationServiceTest {

  private final EvaluationRepository evaluationRepo = mock(EvaluationRepository.class);
  private final EvaluationResponseRepository responseRepo =
      mock(EvaluationResponseRepository.class);
  private final EvaluationChangeRepository changeRepo = mock(EvaluationChangeRepository.class);
  private final UserRepository userRepo = mock(UserRepository.class);
  private final CurrentUserService currentUser = mock(CurrentUserService.class);

  private final List<EvaluationResponse> responses = new ArrayList<>();
  private final List<EvaluationChange> history = new ArrayList<>();

  private final Evaluation eval =
      Evaluation.builder()
          .id(UUID.randomUUID())
          .organization(Organization.builder().id(UUID.randomUUID()).build())
          .build();
  private final User ana = user("Ana", "Pérez");
  private final User bruno = user("Bruno", "Silva");
  private final OffsetDateTime monday = OffsetDateTime.parse("2026-11-30T10:00:00Z");
  private final OffsetDateTime friday = OffsetDateTime.parse("2026-12-04T10:00:00Z");

  private ResponseObservationService service;

  @BeforeEach
  void setUp() {
    service =
        new ResponseObservationService(
            evaluationRepo, responseRepo, changeRepo, userRepo, currentUser);
    when(evaluationRepo.findById(eval.getId())).thenReturn(Optional.of(eval));
    when(responseRepo.findByEvaluationId(eval.getId())).thenReturn(responses);
    when(changeRepo.findByEvaluationIdAndControlIsNotNullOrderByChangedAtAsc(eval.getId()))
        .thenReturn(history);
    when(userRepo.findAllById(any()))
        .thenAnswer(
            inv -> {
              Iterable<UUID> ids = inv.getArgument(0);
              List<UUID> wanted = StreamSupport.stream(ids.spliterator(), false).toList();
              return List.of(ana, bruno).stream().filter(u -> wanted.contains(u.getId())).toList();
            });
  }

  private static User user(String first, String last) {
    return User.builder()
        .id(UUID.randomUUID())
        .firstName(first)
        .lastName(last)
        .email(first + "@prisma.uy")
        .build();
  }

  private EvaluationResponse response(String observations, User by) {
    EvaluationResponse r =
        EvaluationResponse.builder()
            .id(UUID.randomUUID())
            .evaluation(eval)
            .control(CatalogControl.builder().id(UUID.randomUUID()).build())
            .compliant(true)
            .observations(observations)
            .respondedBy(by)
            .respondedAt(friday)
            .build();
    responses.add(r);
    return r;
  }

  private void change(EvaluationResponse r, String before, String after, UUID by) {
    history.add(
        EvaluationChange.builder()
            .evaluation(eval)
            .control(r.getControl())
            .previousText(before)
            .newText(after)
            .changedBy(by)
            .changedAt(monday)
            .build());
  }

  private ResponseObservationDto only() {
    List<ResponseObservationDto> list = service.list(eval.getId());
    assertEquals(1, list.size());
    return list.get(0);
  }

  @Test
  void onlyControlsWithAnObservationAreListed() {
    response(null, ana);
    response("   ", ana);

    assertTrue(service.list(eval.getId()).isEmpty());
    verifyNoInteractions(changeRepo, userRepo);
  }

  @Test
  void theAuthorIsWhoWroteTheTextEvenIfSomeoneElseAnsweredLater() {
    EvaluationResponse r = response("nota de Ana", bruno);
    change(r, null, "nota de Ana", ana.getId());
    change(r, "nota de Ana", "nota de Ana", bruno.getId());

    ResponseObservationDto dto = only();

    assertEquals(r.getControl().getId(), dto.controlId());
    assertEquals("nota de Ana", dto.observations());
    assertEquals("Ana Pérez", dto.authorName());
    assertEquals(monday, dto.writtenAt());
  }

  @Test
  void withoutHistoryTheAuthorOfTheAnswerIsUsed() {
    response("dato anterior al historial", bruno);

    ResponseObservationDto dto = only();

    assertEquals("Bruno Silva", dto.authorName());
    assertEquals(friday, dto.writtenAt());
  }

  @Test
  void aHistoryThatDoesNotMatchTheTextIsIgnored() {
    EvaluationResponse r = response("texto vigente", bruno);
    change(r, null, "texto viejo", ana.getId());

    assertEquals("Bruno Silva", only().authorName());
  }

  @Test
  void aNoteOnAnAutomaticMarkIsNotAttributedToWhoTriggeredIt() {
    response("sin historial", bruno).setAutomatic(true);

    ResponseObservationDto dto = only();

    assertNull(dto.authorName());
    assertNull(dto.writtenAt());
  }

  @Test
  void anAutomaticMarkKeepsTheAuthorOfTheOwnAnswer() {
    EvaluationResponse r = response("nota propia", bruno);
    r.setAutomatic(true);
    r.setOwnCompliant(true);
    r.setOwnRespondedBy(ana);
    r.setOwnRespondedAt(monday);

    ResponseObservationDto dto = only();

    assertEquals("Ana Pérez", dto.authorName());
    assertEquals(monday, dto.writtenAt());
  }

  @Test
  void anUnknownOrDeletedAuthorLeavesTheNameEmpty() {
    response("sin autor", null);
    EvaluationResponse deleted = response("de alguien que ya no está", bruno);
    change(deleted, "", "de alguien que ya no está", UUID.randomUUID());

    List<ResponseObservationDto> list = service.list(eval.getId());

    assertEquals(2, list.size());
    assertTrue(list.stream().allMatch(dto -> dto.authorName() == null));
  }

  @Test
  void aDisabledAuthorKeepsTheName() {
    ana.setEnabled(false);
    response("nota", ana);

    assertEquals("Ana Pérez", only().authorName());
  }

  @Test
  void anotherOrganizationIsRejectedBeforeReadingAnything() {
    doThrow(new AccessDeniedException("403")).when(currentUser).assertOrganizationAccess(any());

    assertThrows(AccessDeniedException.class, () -> service.list(eval.getId()));
    verifyNoInteractions(responseRepo, changeRepo, userRepo);
  }

  @Test
  void anUnknownEvaluationIsNotFound() {
    assertThrows(ResourceNotFoundException.class, () -> service.list(UUID.randomUUID()));
  }
}
