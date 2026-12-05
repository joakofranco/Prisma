package uy.edu.prisma;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import uy.edu.prisma.application.AgreementService;
import uy.edu.prisma.domain.entity.Evaluation;
import uy.edu.prisma.domain.entity.Organization;
import uy.edu.prisma.domain.entity.User;
import uy.edu.prisma.domain.entity.UserRole;
import uy.edu.prisma.domain.repository.EvaluationRepository;
import uy.edu.prisma.domain.repository.OrganizationRepository;
import uy.edu.prisma.domain.repository.UserRepository;
import uy.edu.prisma.infrastructure.KeycloakAdminClient;

/**
 * El Responsable de Organización con la cadena de seguridad, el usuario real de la base y Postgres:
 * no puede alterar respuestas ni comentarios ajenos, y sus comentarios propios (migración V51) no
 * cuentan como respuestas.
 */
@Testcontainers
@SpringBootTest(classes = PrismaApplication.class, properties = "prisma.ai.jobs.enabled=false")
@AutoConfigureMockMvc
class OrgResponsibleAccessIT {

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

  private static final ObjectMapper JSON = new ObjectMapper();

  @Autowired private MockMvc mvc;
  @Autowired private OrganizationRepository orgRepo;
  @Autowired private UserRepository userRepo;
  @Autowired private EvaluationRepository evaluationRepo;
  @Autowired private JdbcTemplate jdbc;

  @Autowired private AgreementService agreement;

  @MockitoBean private KeycloakAdminClient keycloakAdmin;

  private Organization ownOrganization;
  private User evaluator;
  private User responsible;
  private User colleague;
  private User outsider;
  private UUID evaluationId;
  private UUID controlId;
  private UUID subcategoryId;

  @BeforeEach
  void seed() throws Exception {
    Organization org = organization("Propia");
    ownOrganization = org;
    evaluator = user(UserRole.INTERNAL_EVALUATOR, org);
    responsible = user(UserRole.ORG_RESPONSIBLE, org);
    colleague = user(UserRole.ORG_RESPONSIBLE, org);
    outsider = user(UserRole.ORG_RESPONSIBLE, organization("Ajena"));
    evaluationId =
        evaluationRepo
            .save(
                Evaluation.builder()
                    .name("PRUEBA-T9")
                    .organization(org)
                    .status(Evaluation.Status.IN_PROGRESS)
                    .build())
            .getId();
    Map<String, Object> target =
        jdbc.queryForMap(
            "SELECT c.id AS control_id, rs.subcategory_id FROM prisma.catalog_controls c JOIN"
                + " prisma.catalog_requirements r ON r.id = c.requirement_id JOIN"
                + " prisma.catalog_versions v ON v.id = r.version_id JOIN"
                + " prisma.catalog_requirement_subcategories rs ON rs.requirement_id = r.id WHERE"
                + " v.version = '5.0' ORDER BY c.code LIMIT 1");
    controlId = (UUID) target.get("control_id");
    subcategoryId = (UUID) target.get("subcategory_id");

    perform(evaluator, save("Observación del evaluador")).andExpect(status().isOk());
    perform(evaluator, evaluatorComment("Comentario del evaluador")).andExpect(status().isOk());
  }

  private Organization organization(String name) {
    String unique = name + " " + UUID.randomUUID();
    return orgRepo.save(Organization.builder().name(unique).build());
  }

  private User user(UserRole role, Organization... orgs) {
    User saved =
        userRepo.save(
            User.builder()
                .email(UUID.randomUUID() + "@prisma.uy")
                .firstName("Persona")
                .lastName(role.name())
                .roles(new java.util.HashSet<>(Set.of(role)))
                .organizations(new java.util.HashSet<>(List.of(orgs)))
                .build());
    // Con los términos vigentes aceptados, para que la petición llegue a lo que acá se prueba.
    jdbc.update(
        "INSERT INTO prisma.agreement_acceptances (user_id, version, content_sha256)"
            + " VALUES (?, ?, ?)",
        saved.getId(),
        agreement.document().version(),
        "0".repeat(64));
    return saved;
  }

  private org.springframework.test.web.servlet.ResultActions perform(
      User user, MockHttpServletRequestBuilder request) throws Exception {
    // Sin pasar por el conversor: la cuenta se da por activa y los roles por concedidos. La ficha
    // (sin vincular) se resuelve por el correo verificado.
    return mvc.perform(
        request.with(
            jwt()
                .jwt(token -> token.claim("email", user.getEmail()).claim("email_verified", true))
                .authorities(
                    Stream.concat(
                            Stream.of("PRISMA_ACCOUNT_ACTIVE"),
                            user.getRoles().stream().map(r -> "ROLE_" + r.name()))
                        .map(SimpleGrantedAuthority::new)
                        .toArray(SimpleGrantedAuthority[]::new))));
  }

  private static MockHttpServletRequestBuilder body(
      MockHttpServletRequestBuilder request, Object value) throws Exception {
    return request.contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(value));
  }

  private MockHttpServletRequestBuilder save(String observations) throws Exception {
    return body(
        post("/api/evaluations/{id}/save", evaluationId),
        Map.of(
            "mode",
            "MANUAL",
            "responses",
            List.of(
                Map.of("controlId", controlId, "compliant", true, "observations", observations))));
  }

  private MockHttpServletRequestBuilder evaluatorComment(String text) throws Exception {
    return body(
        put("/api/evaluations/{id}/subcategory-comments/{s}", evaluationId, subcategoryId),
        Map.of("comment", text));
  }

  private MockHttpServletRequestBuilder newComment(String field, UUID target, String text)
      throws Exception {
    return body(
        post("/api/evaluations/{id}/org-comments", evaluationId),
        Map.of(field, target, "comment", text));
  }

  private UUID createOwnComment() throws Exception {
    String created =
        perform(responsible, newComment("controlId", controlId, "Nota del responsable"))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.mine").value(true))
            .andExpect(jsonPath("$.authorName").value("Persona ORG_RESPONSIBLE"))
            .andExpect(jsonPath("$.createdAt").isNotEmpty())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return UUID.fromString(JSON.readTree(created).get("id").asText());
  }

  private String one(String sql) {
    return jdbc.queryForObject(sql, String.class, evaluationId);
  }

  private long count(String table) {
    Long n =
        jdbc.queryForObject(
            "SELECT count(*) FROM prisma." + table + " WHERE evaluation_id = ?",
            Long.class,
            evaluationId);
    return n == null ? 0 : n;
  }

  private void assertEvaluatorDataUntouched() {
    assertEquals(1, count("evaluation_responses"));
    assertEquals(
        "Observación del evaluador",
        one("SELECT observations FROM prisma.evaluation_responses WHERE evaluation_id = ?"));
    assertEquals(
        "true",
        one("SELECT compliant::text FROM prisma.evaluation_responses WHERE evaluation_id = ?"));
    assertEquals(
        "Comentario del evaluador",
        one("SELECT comment FROM prisma.evaluation_subcategory_comments WHERE evaluation_id = ?"));
  }

  @Test
  void theResponsibleCannotAlterAnswersOrTheEvaluatorsComments() throws Exception {
    perform(responsible, save("pisada")).andExpect(status().isForbidden());
    perform(
            responsible,
            body(
                post("/api/evaluations/{id}/responses", evaluationId),
                Map.of("controlId", controlId, "compliant", false)))
        .andExpect(status().isForbidden());
    perform(responsible, evaluatorComment("pisado")).andExpect(status().isForbidden());
    perform(responsible, evaluatorComment("")).andExpect(status().isForbidden());
    perform(responsible, delete("/api/evaluations/{id}", evaluationId))
        .andExpect(status().isConflict());

    assertEvaluatorDataUntouched();
  }

  @Test
  void anEvaluationWithOnlyAnEvaluatorCommentCannotBeDeleted() throws Exception {
    jdbc.update("DELETE FROM prisma.evaluation_responses WHERE evaluation_id = ?", evaluationId);

    perform(responsible, delete("/api/evaluations/{id}", evaluationId))
        .andExpect(status().isConflict());
    perform(responsible, get("/api/evaluations/deletable").param("ids", evaluationId.toString()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(0));

    assertEquals(1, count("evaluation_subcategory_comments"));
  }

  @Test
  void ownCommentsPerControlAndSubcategoryDoNotCountAsAnswers() throws Exception {
    long history = count("evaluation_change_history");

    UUID commentId = createOwnComment();
    perform(responsible, newComment("subcategoryId", subcategoryId, "Sobre la subcategoría"))
        .andExpect(status().isCreated());
    perform(responsible, put("/api/evaluations/{id}/flags/{c}", evaluationId, controlId))
        .andExpect(status().isNoContent());
    perform(
            responsible,
            body(
                put("/api/evaluations/{id}/org-comments/{c}", evaluationId, commentId),
                Map.of("comment", "Nota corregida")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.updatedAt").isNotEmpty());

    perform(evaluator, get("/api/evaluations/{id}/org-comments", evaluationId))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(2))
        .andExpect(jsonPath("$[0].comment").value("Nota corregida"))
        .andExpect(jsonPath("$[0].mine").value(false));
    assertEquals(history, count("evaluation_change_history"));
    assertEvaluatorDataUntouched();
    assertEquals(
        3,
        jdbc.queryForObject(
            "SELECT count(*) FROM audit.audit_logs WHERE resource = ? AND action LIKE"
                + " 'ORG_COMMENT_%'",
            Integer.class, "evaluation:" + evaluationId));

    perform(responsible, delete("/api/evaluations/{id}/org-comments/{c}", evaluationId, commentId))
        .andExpect(status().isNoContent());
    assertEquals(1, count("evaluation_org_comments"));
  }

  @Test
  void nobodyElseCanChangeAResponsiblesComment() throws Exception {
    UUID commentId = createOwnComment();

    for (User other : List.of(colleague, evaluator, outsider)) {
      perform(
              other,
              body(
                  put("/api/evaluations/{id}/org-comments/{c}", evaluationId, commentId),
                  Map.of("comment", "pisado")))
          .andExpect(status().isForbidden());
      perform(other, delete("/api/evaluations/{id}/org-comments/{c}", evaluationId, commentId))
          .andExpect(status().isForbidden());
    }
    perform(evaluator, newComment("controlId", controlId, "no")).andExpect(status().isForbidden());
    perform(outsider, newComment("controlId", controlId, "no")).andExpect(status().isForbidden());
    perform(outsider, get("/api/evaluations/{id}/org-comments", evaluationId))
        .andExpect(status().isForbidden());

    assertEquals(
        "Nota del responsable",
        one("SELECT comment FROM prisma.evaluation_org_comments WHERE evaluation_id = ?"));
    assertNull(
        one("SELECT updated_at::text FROM prisma.evaluation_org_comments WHERE evaluation_id = ?"));
  }

  private void assertComments(User reader, int expected) throws Exception {
    perform(reader, get("/api/evaluations/{id}/org-comments", evaluationId))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(expected));
  }

  private void assertCannotRead(User reader) throws Exception {
    perform(reader, get("/api/evaluations/{id}/org-comments", evaluationId))
        .andExpect(status().isForbidden());
  }

  @Test
  void theAssignedAuditorReadsTheCommentsDuringAndAfterTheAudit() throws Exception {
    User auditor = user(UserRole.AUDITOR, ownOrganization);
    createOwnComment();
    perform(responsible, newComment("subcategoryId", subcategoryId, "Sobre la subcategoría"))
        .andExpect(status().isCreated());

    for (String state : List.of("IN_AUDIT", "RETURNED", "APPROVED", "ARCHIVED")) {
      jdbc.update("UPDATE prisma.evaluations SET status = ? WHERE id = ?", state, evaluationId);
      perform(auditor, get("/api/evaluations/{id}/org-comments", evaluationId))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.length()").value(2))
          .andExpect(jsonPath("$[0].controlId").value(controlId.toString()))
          .andExpect(jsonPath("$[0].comment").value("Nota del responsable"))
          .andExpect(jsonPath("$[0].authorName").value("Persona ORG_RESPONSIBLE"))
          .andExpect(jsonPath("$[0].createdAt").isNotEmpty())
          .andExpect(jsonPath("$[0].mine").value(false))
          .andExpect(jsonPath("$[1].subcategoryId").value(subcategoryId.toString()));
    }
    assertComments(user(UserRole.PRISMA_ADMIN), 2);
  }

  @Test
  void theCommentsAreOnlyReadWithinTheReadersOrganizations() throws Exception {
    createOwnComment();

    assertCannotRead(user(UserRole.AUDITOR, organization("Auditada por otro")));
    assertCannotRead(user(UserRole.AUDITOR));
    assertCannotRead(user(UserRole.VIEWER, organization("De otro lector")));
    assertCannotRead(outsider);
    // Un token sin ficha en la base no pertenece a ninguna organización (ni puede haber aceptado
    // los términos, así que hoy ya lo corta ese filtro).
    mvc.perform(
            get("/api/evaluations/{id}/org-comments", evaluationId)
                .with(
                    jwt()
                        .jwt(
                            token ->
                                token
                                    .claim("email", "sin-ficha@prisma.uy")
                                    .claim("email_verified", true))
                        // Aun si llegara al servicio como cuenta activa.
                        .authorities(
                            new SimpleGrantedAuthority("PRISMA_ACCOUNT_ACTIVE"),
                            new SimpleGrantedAuthority("ROLE_AUDITOR"))))
        .andExpect(status().isForbidden());
    mvc.perform(get("/api/evaluations/{id}/org-comments", evaluationId))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void theAuditorReadsTheEvaluatorsNotesWithTheirAuthorsName() throws Exception {
    User auditor = user(UserRole.AUDITOR, ownOrganization);
    jdbc.update("UPDATE prisma.evaluations SET status = 'IN_AUDIT' WHERE id = ?", evaluationId);

    perform(auditor, get("/api/evaluations/{id}/response-observations", evaluationId))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(1))
        .andExpect(jsonPath("$[0].controlId").value(controlId.toString()))
        .andExpect(jsonPath("$[0].observations").value("Observación del evaluador"))
        .andExpect(jsonPath("$[0].authorName").value("Persona INTERNAL_EVALUATOR"))
        .andExpect(jsonPath("$[0].writtenAt").isNotEmpty())
        .andExpect(jsonPath("$[0].email").doesNotExist());
    perform(auditor, get("/api/evaluations/{id}/subcategory-comments", evaluationId))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].comment").value("Comentario del evaluador"))
        .andExpect(jsonPath("$[0].updatedByName").value("Persona INTERNAL_EVALUATOR"));
    perform(outsider, get("/api/evaluations/{id}/response-observations", evaluationId))
        .andExpect(status().isForbidden());
    mvc.perform(get("/api/evaluations/{id}/response-observations", evaluationId))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void theAuditorCannotCreateEditOrDeleteComments() throws Exception {
    User auditor = user(UserRole.AUDITOR, ownOrganization);
    UUID commentId = createOwnComment();

    // En auditoría, que es cuando trabaja, y con la evaluación editable: nunca por su rol.
    for (String state : List.of("IN_PROGRESS", "IN_AUDIT", "RETURNED")) {
      jdbc.update("UPDATE prisma.evaluations SET status = ? WHERE id = ?", state, evaluationId);
      perform(auditor, newComment("controlId", controlId, "no")).andExpect(status().isForbidden());
      perform(auditor, newComment("subcategoryId", subcategoryId, "no"))
          .andExpect(status().isForbidden());
      perform(
              auditor,
              body(
                  put("/api/evaluations/{id}/org-comments/{c}", evaluationId, commentId),
                  Map.of("comment", "pisado")))
          .andExpect(status().isForbidden());
      perform(auditor, delete("/api/evaluations/{id}/org-comments/{c}", evaluationId, commentId))
          .andExpect(status().isForbidden());
    }

    assertEquals(1, count("evaluation_org_comments"));
    assertEquals(
        "Nota del responsable",
        one("SELECT comment FROM prisma.evaluation_org_comments WHERE evaluation_id = ?"));
  }

  @Test
  void aCommentOutlivesItsDeletedAuthorWithTheName() throws Exception {
    User auditor = user(UserRole.AUDITOR, ownOrganization);
    createOwnComment();

    userRepo.delete(responsible);

    assertNull(
        one("SELECT author_id::text FROM prisma.evaluation_org_comments WHERE evaluation_id = ?"));
    perform(auditor, get("/api/evaluations/{id}/org-comments", evaluationId))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].authorName").value("Persona ORG_RESPONSIBLE"))
        .andExpect(jsonPath("$[0].mine").value(false));
  }

  @Test
  void whoWroteACommentIsDisabledInsteadOfDeleted() throws Exception {
    createOwnComment();

    perform(user(UserRole.PRISMA_ADMIN), delete("/api/users/{id}", responsible.getId()))
        .andExpect(status().isConflict());

    assertEquals(
        responsible.getId().toString(),
        one("SELECT author_id::text FROM prisma.evaluation_org_comments WHERE evaluation_id = ?"));
  }

  @Test
  void commentsAreOnlyWrittenWhileTheEvaluationAdmitsEditing() throws Exception {
    UUID commentId = createOwnComment();
    jdbc.update("UPDATE prisma.evaluations SET status = 'IN_AUDIT' WHERE id = ?", evaluationId);

    perform(responsible, newComment("controlId", controlId, "tarde"))
        .andExpect(status().isBadRequest());
    perform(responsible, delete("/api/evaluations/{id}/org-comments/{c}", evaluationId, commentId))
        .andExpect(status().isBadRequest());
    perform(responsible, get("/api/evaluations/{id}/org-comments", evaluationId))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(1));
  }

  @Test
  void aCommentNeedsExactlyOneTargetAndSomeText() throws Exception {
    for (Map<String, Object> invalid :
        List.of(
            Map.<String, Object>of("comment", "sin destino"),
            Map.<String, Object>of(
                "controlId", controlId, "subcategoryId", subcategoryId, "comment", "dos"),
            Map.<String, Object>of("controlId", controlId, "comment", "  "))) {
      perform(responsible, body(post("/api/evaluations/{id}/org-comments", evaluationId), invalid))
          .andExpect(status().isBadRequest());
    }
    assertEquals(0, count("evaluation_org_comments"));
  }
}
