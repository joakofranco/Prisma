package uy.edu.prisma;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import uy.edu.prisma.application.AgreementService;
import uy.edu.prisma.domain.entity.User;
import uy.edu.prisma.domain.entity.UserRole;
import uy.edu.prisma.domain.repository.UserRepository;
import uy.edu.prisma.infrastructure.KeycloakAdminClient;

/**
 * RNF-PRV-03 con la cadena de seguridad real y la base real: sin aceptar la versión vigente solo se
 * puede leer el texto, aceptarlo y mantener o cerrar la sesión. Los tokens se firman con el secreto
 * local (sin issuer configurado); el camino de Keycloak lo cubre AgreementGateKeycloakIT.
 */
@Testcontainers
@SpringBootTest(classes = PrismaApplication.class)
@AutoConfigureMockMvc
class AgreementGateIT {

  private static final String SECRET = "secreto-de-prueba-para-firmar-tokens-hs256-0001";
  private static final String BLOCKED = "AGREEMENT_REQUIRED";
  private static final String SEED_EMAIL = "admin@prisma.local";

  /** La lista completa de lo que una sesión sin aceptación puede hacer en /api. */
  private static final Set<String> EXCEPTIONS =
      Set.of(
          "GET /api/agreement",
          "GET /api/agreement/status",
          "POST /api/agreement/acceptance",
          "GET /api/version",
          "GET /api/settings/session",
          "POST /api/account/session-event");

  @Container
  static PostgreSQLContainer<?> postgres =
      new PostgreSQLContainer<>("postgres:17-alpine")
          .withDatabaseName("prisma_test")
          .withUsername("test")
          .withPassword("test")
          .withInitScript("db/init-test.sql");

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", postgres::getJdbcUrl);
    registry.add("spring.datasource.username", postgres::getUsername);
    registry.add("spring.datasource.password", postgres::getPassword);
    registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> "");
    registry.add("prisma.jwt.secret", () -> SECRET);
  }

  @Autowired private MockMvc mockMvc;
  @Autowired private AgreementService agreement;
  @Autowired private UserRepository userRepo;
  @Autowired private JdbcTemplate jdbc;

  @Autowired
  @Qualifier("requestMappingHandlerMapping")
  private RequestMappingHandlerMapping mappings;

  @MockitoBean private KeycloakAdminClient keycloakAdmin;

  private User newUser(UserRole role) {
    return userRepo.save(
        User.builder()
            .email("gate." + UUID.randomUUID() + "@prisma.uy")
            .firstName("Ana")
            .lastName("Prueba")
            .roles(new java.util.HashSet<>(Set.of(role)))
            .build());
  }

  private static String token(String email, String... roles) {
    return tokenOf(UUID.randomUUID(), email, roles);
  }

  private static String tokenOf(UUID subject, String email, String... roles) {
    JWTClaimsSet.Builder claims =
        new JWTClaimsSet.Builder()
            .subject(subject.toString())
            .claim("email_verified", true)
            .expirationTime(Date.from(Instant.now().plusSeconds(600)))
            .claim("realm_access", Map.of("roles", List.of(roles)));
    if (email != null) {
      claims.claim("email", email);
    }
    SignedJWT signed = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims.build());
    try {
      signed.sign(new MACSigner(SECRET.getBytes(StandardCharsets.UTF_8)));
    } catch (JOSEException e) {
      throw new IllegalStateException(e);
    }
    return "Bearer " + signed.serialize();
  }

  private static String tokenWithAllRoles(String email) {
    return token(
        email, "PRISMA_ADMIN", "ORG_RESPONSIBLE", "INTERNAL_EVALUATOR", "AUDITOR", "VIEWER");
  }

  private MvcResult send(MockHttpServletRequestBuilder builder, String authorization)
      throws Exception {
    return mockMvc.perform(builder.header(HttpHeaders.AUTHORIZATION, authorization)).andReturn();
  }

  private static boolean isBlocked(MvcResult result) throws Exception {
    return result.getResponse().getStatus() == 403
        && result.getResponse().getContentAsString().contains(BLOCKED);
  }

  private void accept(String authorization) throws Exception {
    mockMvc
        .perform(
            post("/api/agreement/acceptance")
                .header(HttpHeaders.AUTHORIZATION, authorization)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":\"" + agreement.document().version() + "\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.accepted").value(true))
        .andExpect(jsonPath("$.acceptedAt").isNotEmpty());
  }

  @Test
  void everyEndpointExceptTheListedOnesIsRejectedBeforeAccepting() throws Exception {
    String authorization = tokenWithAllRoles(newUser(UserRole.PRISMA_ADMIN).getEmail());
    Pattern variable = Pattern.compile("\\{[^/]+}");
    List<String> leaks = new ArrayList<>();
    int checked = 0;

    for (Map.Entry<RequestMappingInfo, HandlerMethod> entry :
        mappings.getHandlerMethods().entrySet()) {
      Set<org.springframework.web.bind.annotation.RequestMethod> declared =
          entry.getKey().getMethodsCondition().getMethods();
      List<String> methods =
          declared.isEmpty() ? List.of("GET", "POST") : declared.stream().map(Enum::name).toList();
      for (String pattern : entry.getKey().getPatternValues()) {
        if (!pattern.startsWith("/api/") && !pattern.equals("/error")) {
          continue;
        }
        if (pattern.startsWith("/api/v1/docs")) {
          continue; // documentación de la API: pública, sin token
        }
        String path = variable.matcher(pattern).replaceAll(UUID.randomUUID().toString());
        for (String method : methods) {
          if (EXCEPTIONS.contains(method + " " + pattern)) {
            continue;
          }
          checked++;
          if (!isBlocked(send(request(HttpMethod.valueOf(method), path), authorization))) {
            leaks.add(method + " " + pattern);
          }
        }
      }
    }

    assertEquals(List.of(), leaks, "Endpoints accesibles sin haber aceptado");
    assertTrue(checked > 80, "Se esperaba recorrer toda la API y solo se probaron " + checked);
  }

  @Test
  void theListedExceptionsWorkBeforeAccepting() throws Exception {
    String authorization = token(newUser(UserRole.VIEWER).getEmail(), "VIEWER");

    mockMvc
        .perform(get("/api/agreement").header(HttpHeaders.AUTHORIZATION, authorization))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content").isNotEmpty());
    mockMvc
        .perform(get("/api/agreement/status").header(HttpHeaders.AUTHORIZATION, authorization))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.accepted").value(false));
    mockMvc
        .perform(get("/api/version").header(HttpHeaders.AUTHORIZATION, authorization))
        .andExpect(status().isOk());
    mockMvc
        .perform(get("/api/settings/session").header(HttpHeaders.AUTHORIZATION, authorization))
        .andExpect(status().isOk());
    for (String event : List.of("LOGIN", "SESSION_TIMEOUT", "LOGOUT")) {
      mockMvc
          .perform(
              post("/api/account/session-event")
                  .header(HttpHeaders.AUTHORIZATION, authorization)
                  .contentType(MediaType.APPLICATION_JSON)
                  .content("{\"event\":\"" + event + "\"}"))
          .andExpect(status().isNoContent());
    }
    mockMvc
        .perform(get("/actuator/health").header(HttpHeaders.AUTHORIZATION, authorization))
        .andExpect(result -> assertNotEquals(403, result.getResponse().getStatus()));
  }

  @Test
  void theTextIsPublicButTheRestOfTheAgreementNeedsASession() throws Exception {
    mockMvc
        .perform(get("/api/agreement"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.version").isNotEmpty());
    mockMvc.perform(get("/api/agreement/status")).andExpect(status().isUnauthorized());
    // Con csrf(): sin token, la protección CSRF cortaría antes con 403 y no se vería que además
    // falta la sesión.
    mockMvc
        .perform(
            post("/api/agreement/acceptance")
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":\"0.1\"}"))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void theSeedAccountMustAcceptAndThenWorksNormally() throws Exception {
    String authorization = token(SEED_EMAIL, "PRISMA_ADMIN");
    assertTrue(isBlocked(send(get("/api/users"), authorization)));

    accept(authorization);

    mockMvc
        .perform(get("/api/users").header(HttpHeaders.AUTHORIZATION, authorization))
        .andExpect(status().isOk());
  }

  @Test
  void acceptanceIsStoredOnceWithVersionDateAndAuditEntryAndSurvivesTheUser() throws Exception {
    User user = newUser(UserRole.VIEWER);
    String authorization = token(user.getEmail(), "VIEWER");

    accept(authorization);
    accept(authorization);

    Map<String, Object> row =
        jdbc.queryForMap(
            "SELECT version, content_sha256, accepted_at FROM prisma.agreement_acceptances"
                + " WHERE user_id = ?",
            user.getId());
    assertEquals(agreement.document().version(), row.get("version"));
    assertNotNull(row.get("accepted_at"));
    assertEquals(64, ((String) row.get("content_sha256")).length());
    assertEquals(
        1,
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM audit.audit_logs WHERE action = 'ACCEPT_AGREEMENT'"
                + " AND resource = ? AND user_id = ?",
            Integer.class,
            "user:" + user.getId(),
            user.getId()));

    // Eliminar al usuario sigue permitido y la constancia se conserva.
    userRepo.deleteById(user.getId());
    assertEquals(
        1,
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM prisma.agreement_acceptances WHERE user_id = ?",
            Integer.class,
            user.getId()));
    // Sin ficha lo rechaza la autorización: la constancia conservada no le devuelve el acceso.
    mockMvc
        .perform(get("/api/dashboard/stats").header(HttpHeaders.AUTHORIZATION, authorization))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
  }

  @Test
  void anAcceptanceOfAnotherVersionDoesNotCount() throws Exception {
    User user = newUser(UserRole.PRISMA_ADMIN);
    jdbc.update(
        "INSERT INTO prisma.agreement_acceptances (user_id, version, content_sha256)"
            + " VALUES (?, 'anterior', ?)",
        user.getId(),
        "0".repeat(64));

    assertTrue(isBlocked(send(get("/api/users"), token(user.getEmail(), "PRISMA_ADMIN"))));
  }

  @Test
  void acceptingAnOutdatedVersionIsRejected() throws Exception {
    String authorization = token(newUser(UserRole.VIEWER).getEmail(), "VIEWER");

    mockMvc
        .perform(
            post("/api/agreement/acceptance")
                .header(HttpHeaders.AUTHORIZATION, authorization)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":\"otra\"}"))
        .andExpect(status().isConflict());
    mockMvc
        .perform(
            post("/api/agreement/acceptance")
                .header(HttpHeaders.AUTHORIZATION, authorization)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
        .andExpect(status().isBadRequest());
    assertTrue(isBlocked(send(get("/api/dashboard/stats"), authorization)));
  }

  @Test
  void aTokenWithoutAUserRecordOrWithoutEmailIsRejected() throws Exception {
    for (String authorization :
        List.of(token("nadie@prisma.uy", "PRISMA_ADMIN"), token(null, "PRISMA_ADMIN"))) {
      mockMvc
          .perform(get("/api/users").header(HttpHeaders.AUTHORIZATION, authorization))
          .andExpect(status().isForbidden())
          .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
    }
  }

  @Test
  void aDisabledAccountIsToldSoInsteadOfBeingAskedToAccept() throws Exception {
    User user = newUser(UserRole.VIEWER);
    user.setEnabled(false);
    user.setKeycloakId(UUID.randomUUID());
    userRepo.save(user);

    mockMvc
        .perform(
            get("/api/users")
                .header(
                    HttpHeaders.AUTHORIZATION,
                    tokenOf(user.getKeycloakId(), user.getEmail(), "VIEWER")))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("ACCOUNT_DISABLED"));
  }

  // A quién pertenece la sesión lo dice la cuenta (sub), no el correo que traiga el token.
  @Test
  void theAcceptanceOfAnotherRecordIsNotReachedThroughItsEmail() throws Exception {
    User accepted = newUser(UserRole.VIEWER);
    accept(token(accepted.getEmail(), "VIEWER"));
    User pending = newUser(UserRole.VIEWER);
    pending.setKeycloakId(UUID.randomUUID());
    userRepo.save(pending);

    assertTrue(
        isBlocked(
            send(
                get("/api/dashboard/stats"),
                tokenOf(pending.getKeycloakId(), accepted.getEmail(), "VIEWER"))));
  }

  // El otro modo en que llega una autenticación en las pruebas: sin pasar por el decodificador.
  @Test
  void theGateDoesNotDependOnHowTheTokenWasDecoded() throws Exception {
    String email = newUser(UserRole.VIEWER).getEmail();

    mockMvc
        .perform(
            get("/api/organizations")
                .with(
                    jwt()
                        .jwt(j -> j.claim("email", email).claim("email_verified", true))
                        .authorities(new SimpleGrantedAuthority("PRISMA_ACCOUNT_ACTIVE"))))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value(BLOCKED))
        .andExpect(jsonPath("$.message").isNotEmpty());
  }

  @Test
  void noOtherWayOfAuthenticatingGetsThrough() throws Exception {
    String bearer = token(SEED_EMAIL, "PRISMA_ADMIN");

    mockMvc
        .perform(get("/api/users").header(HttpHeaders.AUTHORIZATION, "Basic YWRtaW46YWRtaW4="))
        .andExpect(status().isUnauthorized());
    mockMvc
        .perform(get("/api/users").param("access_token", bearer.substring(7)))
        .andExpect(status().isUnauthorized());
    mockMvc
        .perform(get("/api/users").header(HttpHeaders.AUTHORIZATION, bearer + "x"))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void theRejectionKeepsTheCorsHeadersSoTheWebCanReadIt() throws Exception {
    mockMvc
        .perform(
            get("/api/users")
                .header(HttpHeaders.ORIGIN, "http://localhost:5173")
                .header(
                    HttpHeaders.AUTHORIZATION,
                    token(newUser(UserRole.VIEWER).getEmail(), "VIEWER")))
        .andExpect(status().isForbidden())
        .andExpect(
            header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "http://localhost:5173"));
  }
}
