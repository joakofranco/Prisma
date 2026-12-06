package uy.edu.prisma;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import uy.edu.prisma.application.CurrentUserService;
import uy.edu.prisma.application.EvidenceService;
import uy.edu.prisma.domain.entity.Evaluation;
import uy.edu.prisma.domain.entity.Evidence;
import uy.edu.prisma.domain.entity.Organization;
import uy.edu.prisma.domain.exception.ConflictException;
import uy.edu.prisma.domain.exception.InvalidRequestException;
import uy.edu.prisma.domain.repository.EvaluationRepository;
import uy.edu.prisma.domain.repository.EvidenceRepository;
import uy.edu.prisma.infrastructure.AiEvidenceClient;
import uy.edu.prisma.infrastructure.KeycloakAdminClient;
import uy.edu.prisma.web.dto.Dto.EvidenceCitationDto;
import uy.edu.prisma.web.dto.Dto.EvidenceDto;

/**
 * Una evidencia en varios controles contra un Postgres real (migración V50): los vínculos, dónde se
 * buscan las citas de cada control, que desvincular no toca el archivo y lo que pasa con las citas
 * guardadas.
 */
@Testcontainers
@SpringBootTest(classes = PrismaApplication.class, properties = "prisma.ai.jobs.enabled=false")
class EvidenceControlsIT {

  @Container
  static PostgreSQLContainer<?> postgres =
      new PostgreSQLContainer<>("postgres:17-alpine")
          .withDatabaseName("prisma_test")
          .withUsername("test")
          .withPassword("test")
          .withInitScript("db/init-test.sql");

  @DynamicPropertySource
  static void datasourceProperties(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", postgres::getJdbcUrl);
    registry.add("spring.datasource.username", postgres::getUsername);
    registry.add("spring.datasource.password", postgres::getPassword);
    registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> "");
  }

  @MockitoBean private CurrentUserService currentUser;
  @MockitoBean private KeycloakAdminClient keycloakAdmin;
  @MockitoBean private AiEvidenceClient aiClient;
  @MockitoBean private S3Client s3Client;

  @Autowired private EvidenceService evidenceService;
  @Autowired private EvaluationRepository evaluationRepo;
  @Autowired private EvidenceRepository evidenceRepo;
  @Autowired private JdbcTemplate jdbc;

  private UUID evaluationId;
  private UUID evidenceId;
  private UUID first;
  private UUID second;

  @BeforeEach
  void seed() {
    reset(aiClient, s3Client);
    when(currentUser.isPrismaAdmin()).thenReturn(true);
    when(currentUser.hasAllOrganizationsAccess()).thenReturn(true);
    jdbc.update("DELETE FROM prisma.evidence_citation_result");
    jdbc.update("DELETE FROM prisma.ai_job");

    UUID orgId = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO prisma.organizations (id, name) VALUES (?, ?)", orgId, "PRUEBA-T8 " + orgId);
    evaluationId =
        evaluationRepo
            .save(
                Evaluation.builder()
                    .name("PRUEBA-T8")
                    .organization(Organization.builder().id(orgId).build())
                    .status(Evaluation.Status.IN_PROGRESS)
                    .build())
            .getId();
    List<UUID> controls =
        jdbc.queryForList(
            "SELECT c.id FROM prisma.catalog_controls c JOIN prisma.catalog_requirements r ON r.id"
                + " = c.requirement_id JOIN prisma.catalog_versions v ON v.id = r.version_id WHERE"
                + " v.version = '5.0' ORDER BY c.code LIMIT 2",
            UUID.class);
    first = controls.get(0);
    second = controls.get(1);
    // Solo se adjunta a un control con «Cumple» guardado.
    answer(first, true);
    answer(second, true);
    evidenceId =
        evidenceRepo
            .save(
                Evidence.builder()
                    .evaluation(evaluationRepo.getReferenceById(evaluationId))
                    .fileName("politica.pdf")
                    .fileType("application/pdf")
                    .storageKey("evidence/" + UUID.randomUUID())
                    .scanStatus(Evidence.ScanStatus.CLEAN)
                    .indexStatus(Evidence.IndexStatus.INDEXED)
                    .aiIndexed(true)
                    .build())
            .getId();
  }

  private void answer(UUID controlId, boolean compliant) {
    jdbc.update(
        "INSERT INTO prisma.evaluation_responses (evaluation_id, control_id, compliant) VALUES"
            + " (?, ?, ?) ON CONFLICT (evaluation_id, control_id) DO UPDATE SET compliant ="
            + " EXCLUDED.compliant",
        evaluationId,
        controlId,
        compliant);
  }

  private int links() {
    Integer n =
        jdbc.queryForObject(
            "SELECT count(*) FROM prisma.evidence_controls WHERE evidence_id = ?",
            Integer.class,
            evidenceId);
    return n == null ? 0 : n;
  }

  private void audit() {
    jdbc.update("UPDATE prisma.evaluations SET status = 'IN_AUDIT' WHERE id = ?", evaluationId);
  }

  @SuppressWarnings("unchecked")
  private List<UUID> searchedFor(UUID controlId) {
    when(aiClient.citations(any(), any(), any(), anyString(), any())).thenReturn(List.of());
    evidenceService.refreshCitations(evaluationId, controlId);
    ArgumentCaptor<List<UUID>> ids = ArgumentCaptor.forClass(List.class);
    verify(aiClient).citations(any(), eq(evaluationId), eq(controlId), anyString(), ids.capture());
    return ids.getValue();
  }

  @Test
  void anEvidenceLinkedToTwoControlsAppearsInBothAndInTheCitationSearchOfBoth() {
    evidenceService.linkControl(evidenceId, first);
    evidenceService.linkControl(evidenceId, second);
    evidenceService.linkControl(evidenceId, second);

    assertEquals(2, links());
    EvidenceDto listed = evidenceService.listByEvaluation(evaluationId).get(0);
    assertEquals(List.of(first, second), listed.controls().stream().map(c -> c.id()).toList());
    assertEquals(2, evidenceRepo.findIndexedControlIds(evaluationId).size());
    assertTrue(evidenceRepo.findUnassignedIds(evaluationId).isEmpty());
    audit();
    assertEquals(List.of(evidenceId), searchedFor(first));
    assertEquals(List.of(evidenceId), searchedFor(second));
  }

  @Test
  void unlinkingRemovesOnlyThatLinkAndNeverTheFile() {
    evidenceService.linkControl(evidenceId, first);
    evidenceService.linkControl(evidenceId, second);

    evidenceService.unlinkControl(evidenceId, first);

    assertEquals(1, links());
    assertTrue(evidenceRepo.existsById(evidenceId));
    org.mockito.Mockito.verifyNoInteractions(s3Client);
    audit();
    assertEquals(List.of(), searchedFor(first));
    assertEquals(List.of(evidenceId), searchedFor(second));
  }

  @Test
  void anUnassignedEvidenceIsSearchedForEveryControl() {
    audit();

    assertEquals(List.of(evidenceId), searchedFor(first));
  }

  @Test
  void aChangeOfLinksInvalidatesTheSavedCitations() {
    evidenceService.linkControl(evidenceId, first);
    audit();
    when(aiClient.citations(any(), any(), any(), anyString(), any()))
        .thenReturn(
            List.of(
                new EvidenceCitationDto(
                    evidenceId,
                    "politica.pdf",
                    "p1",
                    "t",
                    0.8,
                    "e::0",
                    null,
                    null,
                    null,
                    null,
                    false)));
    evidenceService.getCitations(evaluationId, first);
    jdbc.update("UPDATE prisma.evaluations SET status = 'RETURNED' WHERE id = ?", evaluationId);

    evidenceService.unlinkControl(evidenceId, first);

    assertEquals(
        0,
        jdbc.queryForObject(
            "SELECT count(*) FROM prisma.evidence_citation_result WHERE NOT stale", Integer.class));
  }

  @Test
  void deletingTheEvidenceRemovesTheFileOnceAndAllItsLinks() {
    evidenceService.linkControl(evidenceId, first);
    evidenceService.linkControl(evidenceId, second);

    evidenceService.delete(evidenceId);

    assertEquals(0, links());
    verify(s3Client).deleteObject(any(DeleteObjectRequest.class));
    assertEquals(
        2,
        jdbc.queryForObject(
            "SELECT count(*) FROM prisma.catalog_controls WHERE id IN (?, ?)",
            Integer.class,
            first,
            second));
  }

  @Test
  void aQuarantinedEvidenceCannotBeLinkedAndItsExistingLinksAreKept() {
    evidenceService.linkControl(evidenceId, first);
    jdbc.update("UPDATE prisma.evidence SET scan_status = 'QUARANTINED' WHERE id = ?", evidenceId);

    assertThrows(ConflictException.class, () -> evidenceService.linkControl(evidenceId, second));

    assertEquals(1, links());
    assertEquals(1, evidenceService.listByEvaluation(evaluationId).get(0).controls().size());
    jdbc.update("UPDATE prisma.evidence SET scan_status = 'CLEAN' WHERE id = ?", evidenceId);
    evidenceService.linkControl(evidenceId, second);
    assertEquals(2, links());
  }

  @Test
  void aControlThatStopsBeingCompliantKeepsItsLinksAndAcceptsNoNewOnes() {
    evidenceService.linkControl(evidenceId, first);
    answer(first, false);
    answer(second, false);

    assertThrows(
        InvalidRequestException.class, () -> evidenceService.linkControl(evidenceId, second));

    assertEquals(1, links());
    audit();
    assertEquals(List.of(evidenceId), searchedFor(first));
    jdbc.update("UPDATE prisma.evaluations SET status = 'RETURNED' WHERE id = ?", evaluationId);
    evidenceService.unlinkControl(evidenceId, first);
    assertEquals(0, links());
    assertTrue(evidenceRepo.existsById(evidenceId));
  }

  @Test
  void linksCannotChangeUnderAudit() {
    audit();

    assertThrows(
        InvalidRequestException.class, () -> evidenceService.linkControl(evidenceId, first));
    assertEquals(0, links());
  }
}
