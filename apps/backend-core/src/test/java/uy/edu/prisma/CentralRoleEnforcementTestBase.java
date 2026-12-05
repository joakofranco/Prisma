package uy.edu.prisma;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

import com.nimbusds.jwt.JWTClaimsSet;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import uy.edu.prisma.application.AgreementService;
import uy.edu.prisma.infrastructure.KeycloakAdminClient;

/**
 * Un token válido emitido antes de que la ficha cambiara: cada permiso tiene que estar en el token
 * y guardado en prisma.users, y una cuenta deshabilitada o eliminada no usa la API. Los tokens se
 * firman y se validan de verdad (cada subclase elige el decodificador); cadena de seguridad,
 * servicios y base reales, solo Keycloak Admin está simulado.
 */
@SpringBootTest(classes = PrismaApplication.class)
@AutoConfigureMockMvc
abstract class CentralRoleEnforcementTestBase {

  private static final UUID SEED_ID = UUID.fromString("b0000000-0000-0000-0000-000000000001");
  private static final String SEED_EMAIL = "admin@prisma.local";
  private static final String[] ALL_ROLES = {
    "PRISMA_ADMIN", "ORG_RESPONSIBLE", "INTERNAL_EVALUATOR", "AUDITOR", "VIEWER"
  };

  @Autowired private MockMvc mockMvc;
  @Autowired private JdbcTemplate jdbc;

  @Autowired
  @Qualifier("requestMappingHandlerMapping")
  private RequestMappingHandlerMapping handlerMapping;

  @Autowired private AgreementService agreement;

  @MockitoBean private KeycloakAdminClient keycloakAdmin;

  private UUID organization;
  private UUID control;

  private record Account(UUID id, String email, UUID keycloakId) {}

  /** Firma un token como los que acepta el decodificador de la subclase. */
  protected abstract String sign(JWTClaimsSet.Builder claims) throws Exception;

  @BeforeEach
  void setUp() {
    when(keycloakAdmin.getSmtpConfig())
        .thenReturn(Map.of("host", "smtp.test", "from", "no-reply@prisma.test"));
    when(keycloakAdmin.createUser(any(), any(), any(), any(), any()))
        .thenAnswer(inv -> UUID.randomUUID());
    organization = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO prisma.organizations (id, name) VALUES (?, ?)",
        organization,
        "Org " + organization);
    control = jdbc.queryForObject("SELECT id FROM prisma.catalog_controls LIMIT 1", UUID.class);
  }

  private Account account(boolean enabled, String... storedRoles) {
    UUID id = UUID.randomUUID();
    String email = "u" + id + "@prisma.test";
    UUID keycloakId = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO prisma.users (id, email, first_name, last_name, enabled, keycloak_id)"
            + " VALUES (?, ?, 'Ana', 'Perez', ?, ?)",
        id,
        email,
        enabled,
        keycloakId);
    for (String role : storedRoles) {
      jdbc.update("INSERT INTO prisma.user_roles (user_id, role) VALUES (?, ?)", id, role);
    }
    jdbc.update(
        "INSERT INTO prisma.user_organizations (user_id, organization_id) VALUES (?, ?)",
        id,
        organization);
    // Con los términos vigentes aceptados: acá se prueba lo que la autorización decide.
    jdbc.update(
        "INSERT INTO prisma.agreement_acceptances (user_id, version, content_sha256)"
            + " VALUES (?, ?, ?)",
        id,
        agreement.document().version(),
        "0".repeat(64));
    return new Account(id, email, keycloakId);
  }

  private static Account unknownAccount() {
    return new Account(null, "nadie" + UUID.randomUUID() + "@prisma.test", UUID.randomUUID());
  }

  private String token(UUID subject, String email, String... tokenRoles) throws Exception {
    Instant now = Instant.now();
    return sign(
        new JWTClaimsSet.Builder()
            .subject(subject.toString())
            .claim("email", email)
            .claim("email_verified", true)
            .claim("realm_access", Map.of("roles", List.of(tokenRoles)))
            .issueTime(Date.from(now))
            .expirationTime(Date.from(now.plusSeconds(900))));
  }

  private MockHttpServletResponse send(MockHttpServletRequestBuilder builder, String token)
      throws Exception {
    return mockMvc
        .perform(builder.header("Authorization", "Bearer " + token))
        .andReturn()
        .getResponse();
  }

  private int status(MockHttpServletRequestBuilder builder, Account actor, String... tokenRoles)
      throws Exception {
    return send(builder, token(actor.keycloakId(), actor.email(), tokenRoles)).getStatus();
  }

  private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder b, String body) {
    return b.contentType(MediaType.APPLICATION_JSON).content(body);
  }

  private UUID evaluation(String status) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO prisma.evaluations (id, name, organization_id, catalog_version, status)"
            + " VALUES (?, 'Evaluacion', ?, '5.0', ?)",
        id,
        organization,
        status);
    return id;
  }

  private int count(String sql, Object... args) {
    return jdbc.queryForObject(sql, Integer.class, args);
  }

  private static MockHttpServletRequestBuilder mailServerChange() {
    return json(
        put("/api/admin/email-settings"),
        "{\"host\":\"smtp.otro.test\",\"port\":25,\"from\":\"a@prisma.test\","
            + "\"authEnabled\":false,\"starttls\":false,\"ssl\":false}");
  }

  private MockHttpServletRequestBuilder verdict(UUID evaluation) {
    return json(
        put("/api/audit/verdicts/{e}/controls/{c}", evaluation, control),
        "{\"verdict\":\"VALIDATED\"}");
  }

  private MockHttpServletRequestBuilder observation(UUID evaluation) {
    return json(
        post("/api/audit/observations"),
        "{\"evaluationId\":\""
            + evaluation
            + "\",\"controlId\":\""
            + control
            + "\",\"type\":\"OBSERVATION\",\"description\":\"Nota\"}");
  }

  private MockHttpServletRequestBuilder response(UUID evaluation) {
    return json(
        post("/api/evaluations/{e}/responses", evaluation),
        "{\"controlId\":\"" + control + "\",\"compliant\":true}");
  }

  private MockHttpServletRequestBuilder newEvaluation() {
    return json(
        post("/api/evaluations"),
        "{\"name\":\"Nueva\",\"organizationId\":\"" + organization + "\"}");
  }

  private static MockHttpServletRequestBuilder login() {
    return json(post("/api/account/session-event"), "{\"event\":\"LOGIN\"}");
  }

  // ---- Cuenta deshabilitada o eliminada ----

  @ParameterizedTest
  @ValueSource(
      strings = {
        "/api/evaluations",
        "/api/organizations",
        "/api/users",
        "/api/dashboard/stats",
        "/api/catalog/versions",
        "/api/admin/email-settings"
      })
  void aDisabledAccountCannotUseTheApi(String path) throws Exception {
    Account disabled = account(false, "PRISMA_ADMIN");

    assertEquals(401, status(get(path), disabled, "PRISMA_ADMIN"));
  }

  @Test
  void aDisabledAccountCannotRecordASession() throws Exception {
    Account disabled = account(false, "VIEWER");

    assertEquals(401, status(login(), disabled, "VIEWER"));
  }

  @Test
  void aDeletedAccountCannotUseTheApi() throws Exception {
    Account deleted = account(true, "PRISMA_ADMIN");
    assertEquals(200, status(get("/api/catalog/versions"), deleted, "PRISMA_ADMIN"));

    jdbc.update("DELETE FROM prisma.users WHERE id = ?", deleted.id());

    assertEquals(403, status(get("/api/catalog/versions"), deleted, "PRISMA_ADMIN"));
    assertEquals(403, status(get("/api/community-profiles"), deleted, "PRISMA_ADMIN"));
    assertEquals(403, status(mailServerChange(), deleted, "PRISMA_ADMIN"));
  }

  // ---- Rol que ya no está guardado ----

  @Test
  void aFormerAdministratorCannotChangeTheMailServer() throws Exception {
    Account former = account(true, "VIEWER");
    clearInvocations(keycloakAdmin);

    assertEquals(403, status(mailServerChange(), former, "PRISMA_ADMIN"));
    assertEquals(0, mockingDetails(keycloakAdmin).getInvocations().size());
  }

  @Test
  void aFormerAdministratorCannotDeactivateAnOrganization() throws Exception {
    Account former = account(true, "VIEWER");
    Account member = account(true, "VIEWER");

    assertEquals(
        403, status(delete("/api/organizations/{id}", organization), former, "PRISMA_ADMIN"));

    assertEquals(
        1,
        count("SELECT count(*) FROM prisma.organizations WHERE id = ? AND enabled", organization));
    assertEquals(
        1, count("SELECT count(*) FROM prisma.users WHERE id = ? AND enabled", member.id()));
  }

  // El auditor pasó a ser responsable de la organización: el conflicto de interés ya no lo ve.
  @Test
  void aReassignedAuditorCannotIssueVerdictsOrObservations() throws Exception {
    Account reassigned = account(true, "ORG_RESPONSIBLE");
    UUID evaluation = evaluation("IN_AUDIT");

    assertEquals(403, status(verdict(evaluation), reassigned, "AUDITOR"));
    assertEquals(403, status(observation(evaluation), reassigned, "AUDITOR"));

    assertEquals(
        0,
        count(
            "SELECT count(*) FROM prisma.audit_control_verdicts WHERE evaluation_id = ?",
            evaluation));
    assertEquals(
        0,
        count(
            "SELECT count(*) FROM prisma.audit_observations WHERE evaluation_id = ?", evaluation));
  }

  @ParameterizedTest
  @ValueSource(strings = {"INTERNAL_EVALUATOR", "ORG_RESPONSIBLE"})
  void aUserDowngradedToViewerCannotWrite(String oldRole) throws Exception {
    Account downgraded = account(true, "VIEWER");
    UUID evaluation = evaluation("IN_PROGRESS");

    assertEquals(403, status(response(evaluation), downgraded, oldRole));
    assertEquals(403, status(newEvaluation(), downgraded, "ORG_RESPONSIBLE"));

    assertEquals(
        0,
        count(
            "SELECT count(*) FROM prisma.evaluation_responses WHERE evaluation_id = ?",
            evaluation));
    assertEquals(
        1,
        count("SELECT count(*) FROM prisma.evaluations WHERE organization_id = ?", organization));
  }

  // ---- Lo que sigue funcionando ----

  @Test
  void rolesPresentInTheTokenAndStoredStillWork() throws Exception {
    Account admin = account(true, "PRISMA_ADMIN");
    Account auditor = account(true, "AUDITOR");
    Account evaluator = account(true, "INTERNAL_EVALUATOR");
    UUID inAudit = evaluation("IN_AUDIT");

    assertEquals(200, status(mailServerChange(), admin, "PRISMA_ADMIN"));
    assertEquals(200, status(verdict(inAudit), auditor, "AUDITOR"));
    assertEquals(200, status(observation(inAudit), auditor, "AUDITOR"));
    assertEquals(200, status(response(evaluation("IN_PROGRESS")), evaluator, "INTERNAL_EVALUATOR"));
    assertEquals(
        204, status(delete("/api/organizations/{id}", organization), admin, "PRISMA_ADMIN"));
  }

  // Un rol sumado vale recién cuando el token se renueva con él.
  @Test
  void aStoredRoleMissingFromTheTokenIsNotGranted() throws Exception {
    Account promoted = account(true, "PRISMA_ADMIN", "VIEWER");

    assertEquals(403, status(mailServerChange(), promoted, "VIEWER"));
  }

  @Test
  void aTokenWithoutAStoredRecordGetsNothing() throws Exception {
    Account nobody = unknownAccount();

    assertEquals(403, status(get("/api/evaluations"), nobody, ALL_ROLES));
    assertEquals(403, status(get("/api/catalog/versions"), nobody, ALL_ROLES));
    assertEquals(403, status(mailServerChange(), nobody, ALL_ROLES));
    assertEquals(403, status(login(), nobody, ALL_ROLES));
  }

  @Test
  void publicEndpointsAnswerWhateverTheAccount() throws Exception {
    assertEquals(200, mockMvc.perform(get("/api/version")).andReturn().getResponse().getStatus());
    assertEquals(200, status(get("/api/version"), unknownAccount(), ALL_ROLES));
    assertEquals(200, status(get("/api/version"), account(false, "VIEWER"), "VIEWER"));
    assertEquals(200, status(get("/api/agreement"), unknownAccount(), ALL_ROLES));
    assertEquals(200, status(get("/api/agreement"), account(false, "VIEWER"), "VIEWER"));
    assertEquals(200, status(get("/actuator/health/liveness"), account(false, "VIEWER"), "VIEWER"));
  }

  @Test
  void anInvalidTokenIsStillRejected() throws Exception {
    assertEquals(401, send(get("/api/evaluations"), "no.es.un-token").getStatus());
    assertEquals(
        401, mockMvc.perform(get("/api/evaluations")).andReturn().getResponse().getStatus());
  }

  // La semilla recién instalada se reconoce por su correo verificado hasta que queda vinculada.
  @Test
  void theSeedAccountAdministersFromItsFirstLogin() throws Exception {
    jdbc.update("UPDATE prisma.users SET keycloak_id = NULL WHERE id = ?", SEED_ID);
    Account seed = new Account(SEED_ID, SEED_EMAIL, UUID.randomUUID());

    assertEquals(
        200,
        status(
            json(
                post("/api/agreement/acceptance"),
                "{\"version\":\"" + agreement.document().version() + "\"}"),
            seed,
            "PRISMA_ADMIN"));
    assertEquals(200, status(get("/api/admin/email-settings"), seed, "PRISMA_ADMIN"));
    assertEquals(204, status(login(), seed, "PRISMA_ADMIN"));
    assertEquals(
        seed.keycloakId(),
        jdbc.queryForObject(
            "SELECT keycloak_id FROM prisma.users WHERE id = ?", UUID.class, SEED_ID));
    assertEquals(200, status(get("/api/admin/email-settings"), seed, "PRISMA_ADMIN"));
  }

  @Test
  void anInvitedUserAcceptsOnTheFirstLogin() throws Exception {
    Account invited = account(true, "INTERNAL_EVALUATOR");
    jdbc.update("UPDATE prisma.users SET invited_at = now() WHERE id = ?", invited.id());

    assertEquals(204, status(login(), invited, "INTERNAL_EVALUATOR"));

    assertEquals(
        1,
        count(
            "SELECT count(*) FROM prisma.users WHERE id = ? AND invitation_accepted_at IS NOT NULL",
            invited.id()));
  }

  @Test
  void anUnlinkedDisabledRecordGetsNothing() throws Exception {
    Account disabled = account(false, "PRISMA_ADMIN");
    jdbc.update("UPDATE prisma.users SET keycloak_id = NULL WHERE id = ?", disabled.id());

    assertEquals(403, status(get("/api/users"), disabled, "PRISMA_ADMIN"));
    assertNull(
        jdbc.queryForObject(
            "SELECT keycloak_id FROM prisma.users WHERE id = ?", UUID.class, disabled.id()));
  }

  // ---- Todos los endpoints registrados ----

  private record Endpoint(HttpMethod method, String path, boolean requiresRole) {
    MockHttpServletRequestBuilder builder(UUID id) {
      String url = path.replace("{version}", "0.0").replaceAll("\\{[^}]+}", id.toString());
      MockHttpServletRequestBuilder b = request(method, url);
      return method == HttpMethod.GET || method == HttpMethod.DELETE ? b : json(b, "{}");
    }

    @Override
    public String toString() {
      return method + " " + path;
    }
  }

  private List<Endpoint> apiEndpoints() {
    List<Endpoint> endpoints = new ArrayList<>();
    handlerMapping
        .getHandlerMethods()
        .forEach(
            (info, handler) -> {
              for (String path : info.getPatternValues()) {
                if (path.startsWith("/api/")
                    && !path.equals("/api/version")
                    // Público (solo GET): el texto de los términos se lee sin ingresar.
                    && !path.equals("/api/agreement")
                    && !path.startsWith("/api/v1/docs")) {
                  info.getMethodsCondition()
                      .getMethods()
                      .forEach(
                          m ->
                              endpoints.add(
                                  new Endpoint(m.asHttpMethod(), path, requiresRole(handler))));
                }
              }
            });
    assertTrue(endpoints.size() > 100, "endpoints encontrados: " + endpoints.size());
    return endpoints;
  }

  private static boolean requiresRole(HandlerMethod handler) {
    return handler.hasMethodAnnotation(PreAuthorize.class)
        || handler.getBeanType().isAnnotationPresent(PreAuthorize.class);
  }

  @Test
  void noEndpointServesADisabledAccountOrATokenWithoutRecord() throws Exception {
    Account disabled = account(false, ALL_ROLES);
    Account nobody = unknownAccount();
    List<String> failures = new ArrayList<>();

    for (Endpoint endpoint : apiEndpoints()) {
      int forDisabled = status(endpoint.builder(UUID.randomUUID()), disabled, ALL_ROLES);
      int forNobody = status(endpoint.builder(UUID.randomUUID()), nobody, ALL_ROLES);
      if (forDisabled != 401 || forNobody != 403) {
        failures.add(endpoint + " deshabilitada=" + forDisabled + " sin ficha=" + forNobody);
      }
    }

    assertEquals(List.of(), failures);
  }

  // Con la ficha en VIEWER, un token que todavía trae todos los roles tiene que recibir en cada
  // endpoint exactamente lo mismo que un token de VIEWER, y en los que piden un rol, nunca un
  // éxito.
  @Test
  void onEveryEndpointStaleRolesAreWorthNothing() throws Exception {
    Account viewer = account(true, "VIEWER");
    List<String> failures = new ArrayList<>();

    for (Endpoint endpoint : apiEndpoints()) {
      UUID id = UUID.randomUUID();
      int current = status(endpoint.builder(id), viewer, "VIEWER");
      int stale = status(endpoint.builder(id), viewer, ALL_ROLES);
      if (stale != current || (endpoint.requiresRole() && stale < 400)) {
        failures.add(endpoint + " VIEWER=" + current + " token anterior=" + stale);
      }
    }

    assertEquals(List.of(), failures);
  }
}
