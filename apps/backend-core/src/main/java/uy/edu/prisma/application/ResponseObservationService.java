package uy.edu.prisma.application;

import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uy.edu.prisma.domain.entity.Evaluation;
import uy.edu.prisma.domain.entity.EvaluationChange;
import uy.edu.prisma.domain.entity.EvaluationResponse;
import uy.edu.prisma.domain.entity.User;
import uy.edu.prisma.domain.exception.ResourceNotFoundException;
import uy.edu.prisma.domain.repository.EvaluationChangeRepository;
import uy.edu.prisma.domain.repository.EvaluationRepository;
import uy.edu.prisma.domain.repository.EvaluationResponseRepository;
import uy.edu.prisma.domain.repository.UserRepository;
import uy.edu.prisma.web.dto.Dto.ResponseObservationDto;

/**
 * Observaciones por control de quien respondió la evaluación, con su autor, para leerlas al
 * auditar.
 *
 * <p>El autor de una respuesta no siempre es quien escribió la observación: otra persona puede
 * cambiar solo el «Cumple», y en un control marcado automáticamente figura quien disparó la marca.
 * Por eso manda el historial de cambios (quién dejó el texto que se ve) y la respuesta solo se usa
 * cuando el historial no lo registra (datos anteriores a él).
 */
@Service
@Transactional(readOnly = true)
public class ResponseObservationService {

  private final EvaluationRepository evaluationRepo;
  private final EvaluationResponseRepository responseRepo;
  private final EvaluationChangeRepository changeRepo;
  private final UserRepository userRepo;
  private final CurrentUserService currentUser;

  public ResponseObservationService(
      EvaluationRepository evaluationRepo,
      EvaluationResponseRepository responseRepo,
      EvaluationChangeRepository changeRepo,
      UserRepository userRepo,
      CurrentUserService currentUser) {
    this.evaluationRepo = evaluationRepo;
    this.responseRepo = responseRepo;
    this.changeRepo = changeRepo;
    this.userRepo = userRepo;
    this.currentUser = currentUser;
  }

  /** Quién y cuándo; cualquiera de los dos puede no saberse. */
  private record Writing(UUID userId, OffsetDateTime at) {}

  public List<ResponseObservationDto> list(UUID evaluationId) {
    Evaluation eval =
        evaluationRepo
            .findById(evaluationId)
            .orElseThrow(() -> new ResourceNotFoundException("Evaluación", evaluationId));
    currentUser.assertOrganizationAccess(eval.getOrganization().getId());

    List<EvaluationResponse> noted =
        responseRepo.findByEvaluationId(evaluationId).stream()
            .filter(r -> r.getObservations() != null && !r.getObservations().isBlank())
            .toList();
    if (noted.isEmpty()) {
      return List.of();
    }
    Map<UUID, EvaluationChange> lastTextChange = lastTextChangeByControl(evaluationId);
    Map<UUID, Writing> writings =
        noted.stream()
            .collect(
                Collectors.toMap(
                    r -> r.getControl().getId(),
                    r -> writingOf(r, lastTextChange.get(r.getControl().getId()))));
    Map<UUID, User> users =
        userRepo
            .findAllById(
                writings.values().stream()
                    .map(Writing::userId)
                    .filter(Objects::nonNull)
                    .distinct()
                    .toList())
            .stream()
            .collect(Collectors.toMap(User::getId, Function.identity()));

    return noted.stream()
        .map(
            r -> {
              Writing writing = writings.get(r.getControl().getId());
              return new ResponseObservationDto(
                  r.getControl().getId(),
                  r.getObservations(),
                  name(users.get(writing.userId())),
                  writing.at());
            })
        .toList();
  }

  private Map<UUID, EvaluationChange> lastTextChangeByControl(UUID evaluationId) {
    Map<UUID, EvaluationChange> last = new HashMap<>();
    for (EvaluationChange change :
        changeRepo.findByEvaluationIdAndControlIsNotNullOrderByChangedAtAsc(evaluationId)) {
      if (!text(change.getPreviousText()).equals(text(change.getNewText()))) {
        last.put(change.getControl().getId(), change);
      }
    }
    return last;
  }

  private static Writing writingOf(EvaluationResponse response, EvaluationChange change) {
    if (change != null && text(change.getNewText()).equals(response.getObservations())) {
      return new Writing(change.getChangedBy(), change.getChangedAt());
    }
    if (!response.isAutomatic()) {
      return new Writing(id(response.getRespondedBy()), response.getRespondedAt());
    }
    // Marcado automático: quien figura en la respuesta es quien disparó la marca, no el autor.
    return response.getOwnCompliant() == null
        ? new Writing(null, null)
        : new Writing(id(response.getOwnRespondedBy()), response.getOwnRespondedAt());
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
}
