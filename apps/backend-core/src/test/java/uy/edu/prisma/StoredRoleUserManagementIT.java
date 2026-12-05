package uy.edu.prisma;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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
import uy.edu.prisma.infrastructure.KeycloakAdminClient;

/**
 * Gestión de usuarios con un token anterior a un cambio de la ficha: aunque la petición llegue al
 * servicio con el rol concedido, este tiene que exigir el rol, la organización y la cuenta
 * habilitada tal como están guardados (segunda barrera detrás del control central, ver
 * CentralRoleEnforcementTestBase). Servicio y base reales; solo Keycloak está simulado.
 */
@Testcontainers
@SpringBootTest(classes = PrismaApplication.class)
@AutoConfigureMockMvc
class StoredRoleUserManagementIT {

  private static final String SEED_EMAIL = "admin@prisma.local";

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
  }

  @Autowired private MockMvc mockMvc;
  @Autowired private JdbcTemplate jdbc;

  @Autowired private AgreementService agreement;

  @MockitoBean private KeycloakAdminClient keycloakAdmin;

  private UUID organization;

  private record Account(UUID id, String email, UUID keycloakId) {}

  @BeforeEach
  void setUp() {
    when(keycloakAdmin.createUser(any(), any(), any(), any(), any()))
        .thenAnswer(inv -> UUID.randomUUID());
    when(keycloakAdmin.createInvitedUser(any(), any(), any(), any()))
        .thenAnswer(inv -> UUID.randomUUID());
    when(keycloakAdmin.getSmtpConfig())
        .thenReturn(Map.of("host", "smtp.test", "from", "no-reply@prisma.test"));
    when(keycloakAdmin.loginFailureStatus(any()))
        .thenReturn(new KeycloakAdminClient.LoginFailureStatus(true, 10));
    organization = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO prisma.organizations (id, name) VALUES (?, ?)",
        organization,
        "Org " + organization);
  }

  private Account account(boolean enabled, boolean member, String... roles) {
    UUID id = UUID.randomUUID();
    String email = "u" + id + "@prisma.test";
    UUID keycloakId = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO prisma.users (id, email, first_name, last_name, enabled, keycloak_id,"
            + " invited_at) VALUES (?, ?, 'Ana', 'Perez', ?, ?, now())",
        id,
        email,
        enabled,
        keycloakId);
    for (String role : roles) {
      jdbc.update("INSERT INTO prisma.user_roles (user_id, role) VALUES (?, ?)", id, role);
    }
    if (member) {
      jdbc.update(
          "INSERT INTO prisma.user_organizations (user_id, organization_id) VALUES (?, ?)",
          id,
          organization);
    }
    acceptTerms(id);
    return new Account(id, email, keycloakId);
  }

  // Con los términos vigentes aceptados, para que la petición llegue a lo que acá se prueba.
  private void acceptTerms(UUID userId) {
    jdbc.update(
        "INSERT INTO prisma.agreement_acceptances (user_id, version, content_sha256)"
            + " VALUES (?, ?, ?) ON CONFLICT (user_id, version) DO NOTHING",
        userId,
        agreement.document().version(),
        "0".repeat(64));
  }

  private String userJson(String email, String roles, Boolean enabled) {
    String list =
        Arrays.stream(roles.split("\\+"))
            .map(r -> "\"" + r + "\"")
            .collect(Collectors.joining(","));
    return "{\"email\":\""
        + email
        + "\",\"firstName\":\"Ana\",\"lastName\":\"Perez\",\"organizationIds\":[\""
        + organization
        + "\"],\"roles\":["
        + list
        + "],\"password\":\"OtraClave1234!\""
        + (enabled == null ? "" : ",\"enabled\":" + enabled)
        + "}";
  }

  private int status(MockHttpServletRequestBuilder request, Account actor, String tokenRole)
      throws Exception {
    return mockMvc
        .perform(
            request.with(
                jwt()
                    .jwt(
                        j ->
                            j.subject(actor.keycloakId().toString())
                                .claim("email", actor.email())
                                .claim("email_verified", true))
                    // Sin pasar por el conversor: la cuenta se da por activa y el rol por
                    // concedido, para probar los controles propios del servicio.
                    .authorities(
                        new SimpleGrantedAuthority("PRISMA_ACCOUNT_ACTIVE"),
                        new SimpleGrantedAuthority("ROLE_" + tokenRole))))
        .andReturn()
        .getResponse()
        .getStatus();
  }

  private String invitationJson(String email) {
    return "{\"email\":\""
        + email
        + "\",\"firstName\":\"Ana\",\"lastName\":\"Perez\",\"organizationId\":\""
        + organization
        + "\"}";
  }

  private MockHttpServletRequestBuilder operation(String name, Account actor, Account target) {
    String newEmail = "n" + UUID.randomUUID() + "@prisma.test";
    return switch (name) {
      case "alta" ->
          post("/api/users")
              .contentType(MediaType.APPLICATION_JSON)
              .content(userJson(newEmail, "VIEWER", null));
      case "invitacion" ->
          post("/api/users/invitations")
              .contentType(MediaType.APPLICATION_JSON)
              .content(invitationJson(newEmail));
      case "reenvio" -> post("/api/users/{id}/invitation/resend", target.id());
      case "edicion" ->
          put("/api/users/{id}", target.id())
              .contentType(MediaType.APPLICATION_JSON)
              .content(userJson(target.email(), "VIEWER", false));
      case "devolverse el rol" ->
          put("/api/users/{id}", actor.id())
              .contentType(MediaType.APPLICATION_JSON)
              .content(userJson(actor.email(), "ORG_RESPONSIBLE", true));
      case "eliminacion" -> delete("/api/users/{id}", target.id());
      case "desbloqueo" -> post("/api/users/{id}/unlock", target.id());
      default -> throw new IllegalArgumentException(name);
    };
  }

  private List<Map<String, Object>> snapshot() {
    return jdbc.queryForList(
        "SELECT u.id, u.email, u.enabled, u.keycloak_id, u.password_hash, u.invited_at,"
            + " (SELECT string_agg(role, ',' ORDER BY role) FROM prisma.user_roles r"
            + " WHERE r.user_id = u.id) AS roles"
            + " FROM prisma.users u ORDER BY u.id");
  }

  /** 403, sin cambios en la base y sin ninguna llamada a Keycloak. */
  private void assertRejected(Account actor, String tokenRole, String name) throws Exception {
    Account target = account(true, true, "VIEWER");
    List<Map<String, Object>> before = snapshot();
    clearInvocations(keycloakAdmin);

    assertEquals(403, status(operation(name, actor, target), actor, tokenRole), name);

    assertEquals(before, snapshot());
    assertEquals(0, mockingDetails(keycloakAdmin).getInvocations().size());
  }

  @ParameterizedTest
  @CsvSource({"devolverse el rol", "alta", "invitacion", "reenvio", "edicion", "eliminacion"})
  void aDemotedResponsibleCannotManageUsers(String name) throws Exception {
    assertRejected(account(true, true, "VIEWER"), "ORG_RESPONSIBLE", name);
  }

  @ParameterizedTest
  @CsvSource({"devolverse el rol", "alta", "invitacion", "reenvio", "edicion", "eliminacion"})
  void aDisabledResponsibleCannotManageUsers(String name) throws Exception {
    assertRejected(account(false, true, "ORG_RESPONSIBLE"), "ORG_RESPONSIBLE", name);
  }

  @ParameterizedTest
  @CsvSource({"devolverse el rol", "alta", "invitacion", "reenvio", "edicion", "eliminacion"})
  void aResponsibleWithoutAStoredOrganizationCannotManageUsers(String name) throws Exception {
    assertRejected(account(true, false, "ORG_RESPONSIBLE"), "ORG_RESPONSIBLE", name);
  }

  @ParameterizedTest
  @CsvSource({"alta", "invitacion", "reenvio", "edicion", "eliminacion", "desbloqueo"})
  void aDemotedAdministratorCannotManageUsers(String name) throws Exception {
    assertRejected(account(true, true, "VIEWER"), "PRISMA_ADMIN", name);
  }

  @ParameterizedTest
  @CsvSource({"alta", "invitacion", "reenvio", "edicion", "eliminacion", "desbloqueo"})
  void aDisabledAdministratorCannotManageUsers(String name) throws Exception {
    assertRejected(account(false, true, "PRISMA_ADMIN"), "PRISMA_ADMIN", name);
  }

  @Test
  void anAdministratorDemotedToResponsibleCannotUnlock() throws Exception {
    assertRejected(account(true, true, "ORG_RESPONSIBLE"), "PRISMA_ADMIN", "desbloqueo");
  }

  @Test
  void aTokenWithoutAStoredRecordCannotManageUsers() throws Exception {
    assertRejected(
        new Account(UUID.randomUUID(), "nadie@prisma.test", UUID.randomUUID()),
        "PRISMA_ADMIN",
        "eliminacion");
  }

  @ParameterizedTest
  @CsvSource({"alta", "invitacion", "reenvio", "edicion", "eliminacion"})
  void aCurrentResponsibleStillManagesTheirOrganization(String name) throws Exception {
    Account actor = account(true, true, "ORG_RESPONSIBLE");
    Account target = account(true, true, "VIEWER");

    int result = status(operation(name, actor, target), actor, "ORG_RESPONSIBLE");

    assertEquals(name.equals("eliminacion") ? 204 : 200, result);
  }

  // La cuenta semilla recién instalada no está vinculada a Keycloak hasta su primer ingreso.
  @ParameterizedTest
  @CsvSource({"alta", "invitacion"})
  void anAccountNotYetLinkedStillManagesUsers(String name) throws Exception {
    jdbc.update("UPDATE prisma.users SET keycloak_id = NULL WHERE email = ?", SEED_EMAIL);
    acceptTerms(
        jdbc.queryForObject("SELECT id FROM prisma.users WHERE email = ?", UUID.class, SEED_EMAIL));

    Account seed = new Account(null, SEED_EMAIL, UUID.randomUUID());

    // Alta e invitación no usan ni actor ni destino.
    assertEquals(200, status(operation(name, null, null), seed, "PRISMA_ADMIN"));
  }
}
