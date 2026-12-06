package uy.edu.prisma.application;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import uy.edu.prisma.domain.entity.*;
import uy.edu.prisma.domain.repository.*;
import uy.edu.prisma.web.dto.Dto.*;

/**
 * Conflicto de interés: quien es responsable de una organización y además auditor no puede
 * auditarla. Usa el {@link CurrentUserService} real, con la identidad tomada del JWT.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AuditConflictOfInterestTest {

  @Mock private UserRepository userRepo;
  @Mock private EvaluationRepository evalRepo;
  @Mock private AuditLogService auditLog;
  @Mock private AuditControlVerdictRepository verdictRepo;
  @Mock private AuditObservationRepository observationRepo;
  @Mock private CatalogControlRepository controlRepo;
  @Mock private AiCitationFeedbackRepository citationFeedbackRepo;
  @Mock private EvidenceCitationStore citationStore;
  @Mock private EvidenceControlSuggestionRepository suggestionRepo;

  private CurrentUserService currentUser;
  private Organization own;
  private Organization other;
  private User actor;
  private Evaluation evaluation;

  @BeforeEach
  void setUp() {
    currentUser = new CurrentUserService(userRepo);
    own = organization("Propia");
    other = organization("Ajena");
    actAs(own, UserRole.ORG_RESPONSIBLE, UserRole.AUDITOR);
    evaluation = evaluationOf(own, Evaluation.Status.IN_AUDIT);
  }

  @AfterEach
  void tearDown() {
    SecurityContextHolder.clearContext();
  }

  private static Organization organization(String name) {
    return Organization.builder().id(UUID.randomUUID()).name(name).enabled(true).build();
  }

  private void actAs(Organization organization, UserRole... roles) {
    actor =
        User.builder()
            .id(UUID.randomUUID())
            .email("actor@test.com")
            .firstName("Ana")
            .lastName("Pérez")
            .roles(new HashSet<>(List.of(roles)))
            .organizations(new HashSet<>(Set.of(organization)))
            .build();
    when(userRepo.findByEmail(actor.getEmail())).thenReturn(Optional.of(actor));
    Jwt jwt =
        Jwt.withTokenValue("t")
            .header("alg", "none")
            .claim("email", actor.getEmail())
            .claim("email_verified", true)
            .issuedAt(Instant.now())
            .expiresAt(Instant.now().plusSeconds(60))
            .build();
    SecurityContextHolder.getContext()
        .setAuthentication(new JwtAuthenticationToken(jwt, List.of()));
  }

  private Evaluation evaluationOf(Organization organization, Evaluation.Status status) {
    Evaluation e =
        Evaluation.builder()
            .id(UUID.randomUUID())
            .name("E")
            .organization(organization)
            .status(status)
            .build();
    when(evalRepo.findById(e.getId())).thenReturn(Optional.of(e));
    when(evalRepo.save(e)).thenReturn(e);
    return e;
  }

  private EvaluationService evaluationService() {
    return new EvaluationService(
        evalRepo,
        mock(EvaluationResponseRepository.class),
        mock(EvaluationSubcategoryCommentRepository.class),
        mock(MaturityResultRepository.class),
        mock(OrganizationRepository.class),
        controlRepo,
        mock(CatalogFunctionRepository.class),
        mock(CatalogSubcategoryRepository.class),
        mock(CatalogVersionRepository.class),
        mock(CommunityProfileRepository.class),
        userRepo,
        currentUser,
        auditLog,
        "secreto-de-prueba");
  }

  private AuditVerdictService verdictService() {
    return new AuditVerdictService(
        verdictRepo, evalRepo, controlRepo, currentUser, auditLog, citationStore);
  }

  private AuditObservationService observationService() {
    return new AuditObservationService(
        observationRepo,
        evalRepo,
        controlRepo,
        mock(CatalogSubcategoryRepository.class),
        mock(EvidenceRepository.class),
        currentUser,
        mock(AiCitationValidationFeedbackRepository.class));
  }

  private EvidenceService evidenceService() {
    return new EvidenceService(
        mock(EvidenceRepository.class),
        evalRepo,
        controlRepo,
        null,
        null,
        null,
        currentUser,
        null,
        null,
        null,
        auditLog,
        null,
        citationStore,
        null);
  }

  private EvidenceClassificationService classificationService() {
    return new EvidenceClassificationService(
        mock(EvidenceRepository.class),
        suggestionRepo,
        mock(AiEvidenceClassificationFeedbackRepository.class),
        controlRepo,
        evalRepo,
        null,
        mock(AiJobRepository.class),
        null,
        currentUser,
        mock(org.springframework.transaction.PlatformTransactionManager.class));
  }

  private ReportService reportService() {
    return new ReportService(
        evalRepo,
        mock(MaturityResultRepository.class),
        observationRepo,
        mock(EvidenceRepository.class),
        currentUser,
        verdictRepo,
        mock(ImprovementPlanRepository.class),
        mock(CatalogSubcategoryRepository.class),
        controlRepo);
  }

  private void assertConflict(Executable action) {
    AccessDeniedException ex = assertThrows(AccessDeniedException.class, action);
    assertEquals("No podés auditar una organización de la que sos responsable", ex.getMessage());
    verifyNoInteractions(
        auditLog,
        verdictRepo,
        observationRepo,
        citationFeedbackRepo,
        citationStore,
        suggestionRepo);
    verify(evalRepo, never()).save(any());
  }

  @ParameterizedTest
  @EnumSource(
      value = Evaluation.Status.class,
      names = {"IN_AUDIT", "APPROVED", "RETURNED"})
  void cannotStartApproveOrReturnTheAudit(Evaluation.Status target) {
    evaluation.setStatus(
        target == Evaluation.Status.IN_AUDIT
            ? Evaluation.Status.READY_FOR_AUDIT
            : Evaluation.Status.IN_AUDIT);
    Evaluation.Status before = evaluation.getStatus();

    assertConflict(() -> evaluationService().updateStatus(evaluation.getId(), target.name()));

    assertEquals(before, evaluation.getStatus());
    assertNull(evaluation.getApprovedBy());
  }

  // La regla no tiene excepción por tener además el rol de administrador.
  @Test
  void alsoAppliesWhenTheUserIsPlatformAdministratorToo() {
    actAs(own, UserRole.PRISMA_ADMIN, UserRole.ORG_RESPONSIBLE, UserRole.AUDITOR);

    assertConflict(() -> evaluationService().updateStatus(evaluation.getId(), "APPROVED"));
  }

  @Test
  void stillMovesTheSelfAssessmentOfTheOwnOrganization() {
    evaluation.setStatus(Evaluation.Status.IN_PROGRESS);

    var dto = evaluationService().updateStatus(evaluation.getId(), "READY_FOR_AUDIT");

    assertEquals("READY_FOR_AUDIT", dto.status());
    assertTrue(dto.auditConflict());
  }

  @Test
  void anAuditorWhoIsNotResponsibleStartsTheAudit() {
    actAs(own, UserRole.AUDITOR);
    evaluation.setStatus(Evaluation.Status.READY_FOR_AUDIT);

    var dto = evaluationService().updateStatus(evaluation.getId(), "IN_AUDIT");

    assertEquals("IN_AUDIT", dto.status());
    assertFalse(dto.auditConflict());
  }

  @Test
  void theConflictIsLimitedToTheOrganizationOfWhichTheUserIsResponsible() {
    assertTrue(actor.hasAuditConflict(own));
    assertFalse(actor.hasAuditConflict(other));
    other.setResponsible(actor);
    assertTrue(actor.hasAuditConflict(other));
  }

  @Test
  void theListMarksTheConflictAndDoesNotOfferTheUserAsAssignedAuditor() {
    when(evalRepo.findByOrganizationIdInAndStatusNotOrderByCreatedAtDesc(any(), any(), any()))
        .thenReturn(new PageImpl<>(List.of(evaluation), Pageable.ofSize(10), 1));
    when(userRepo.findAuditorsForOrganizations(any())).thenReturn(List.of(actor));

    var item = evaluationService().list(null, null, 0, 10).data().get(0);

    assertTrue(item.auditConflict());
    assertEquals(List.of(), item.assignedAuditorNames());
  }

  @Test
  void cannotReadSetOrUndoVerdicts() {
    UUID control = UUID.randomUUID();

    assertConflict(() -> verdictService().listByEvaluation(evaluation.getId()));
    assertConflict(() -> verdictService().set(evaluation.getId(), control, "VALIDATED"));
    assertConflict(() -> verdictService().undoCitationVerdict(evaluation.getId(), control));
  }

  @Test
  void cannotCreateObservations() {
    var dto =
        new CreateAuditObservationDto(
            evaluation.getId(), null, null, "OBSERVATION", "Texto", null, null, null);

    assertConflict(() -> observationService().create(dto));
  }

  @Test
  void cannotModifyObservations() {
    AuditObservation observation =
        AuditObservation.builder().id(UUID.randomUUID()).evaluation(evaluation).build();
    when(observationRepo.findById(observation.getId())).thenReturn(Optional.of(observation));
    var dto = new UpdateAuditObservationDto(null, null, null, "Otro", null);

    assertThrows(
        AccessDeniedException.class, () -> observationService().update(observation.getId(), dto));

    verify(observationRepo, never()).save(any());
  }

  @Test
  void doesNotSeeTheDraftObservationsOfTheAuditInProgress() {
    assertEquals(List.of(), observationService().listByEvaluation(evaluation.getId()));

    verifyNoInteractions(observationRepo);
  }

  @Test
  void cannotDecideOnCitations() {
    var service =
        new AiCitationFeedbackService(
            evalRepo,
            controlRepo,
            citationFeedbackRepo,
            currentUser,
            verdictService(),
            citationStore);
    var batch =
        new CitationFeedbackBatchDto(
            evaluation.getId(),
            List.of(
                new CitationFeedbackItemDto(
                    UUID.randomUUID(), "a.pdf", "p. 1", "texto", 0.5, "ACCEPTED", null, null)));

    assertConflict(() -> service.record(batch));
  }

  @Test
  void cannotSearchRefreshOrReadCitations() {
    UUID control = UUID.randomUUID();

    assertConflict(() -> evidenceService().getCitations(evaluation.getId(), control));
    assertConflict(() -> evidenceService().refreshCitations(evaluation.getId(), control));
    assertConflict(() -> evidenceService().savedCitations(evaluation.getId()));
  }

  @Test
  void cannotReadControlSuggestions() {
    assertConflict(() -> classificationService().list(evaluation.getId()));
  }

  @Test
  void cannotDecideOnControlSuggestions() {
    EvidenceControlSuggestion suggestion =
        EvidenceControlSuggestion.builder().id(UUID.randomUUID()).evaluation(evaluation).build();
    when(suggestionRepo.findById(suggestion.getId())).thenReturn(Optional.of(suggestion));

    assertThrows(
        AccessDeniedException.class,
        () -> classificationService().decide(suggestion.getId(), "ACCEPTED"));

    verify(suggestionRepo, never()).save(any());
  }

  @Test
  void cannotExportThePreliminaryReport() {
    assertConflict(() -> reportService().generatePreliminaryPdf(evaluation.getId()));
    assertConflict(() -> reportService().generatePreliminaryExcel(evaluation.getId()));
  }
}
