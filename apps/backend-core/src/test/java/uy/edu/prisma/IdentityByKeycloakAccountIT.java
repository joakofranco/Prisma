package uy.edu.prisma;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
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
 * La ficha de quien pide es la de su cuenta de Keycloak ({@code sub}), no la que tenga el correo
 * del token: el correo puede cambiar, y no tiene que dar la identidad de otra persona. Cadena de
 * seguridad, servicios y base reales; solo Keycloak está simulado.
 */
@Testcontainers
@SpringBootTest(classes = PrismaApplication.class)
@AutoConfigureMockMvc
class IdentityByKeycloakAccountIT {

  private static final UUID SEED_ID = UUID.fromString("b0000000-0000-0000-0000-000000000001");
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
  private UUID otherOrganization;

  private record Account(UUID id, String email, UUID keycloakId) {}

  @BeforeEach
  void setUp() {
    when(keycloakAdmin.createUser(any(), any(), any(), any(), any()))
        .thenAnswer(inv -> UUID.randomUUID());
    organization = organization();
    otherOrganization = organization();
    jdbc.update("UPDATE prisma.users SET keycloak_id = NULL WHERE id = ?", SEED_ID);
  }

  private UUID organization() {
    UUID id = UUID.randomUUID();
    jdbc.update("INSERT INTO prisma.organizations (id, name) VALUES (?, ?)", id, "Org " + id);
    return id;
  }

  private Account account(boolean enabled, boolean linked, String role) {
    UUID id = UUID.randomUUID();
    String email = "u" + id + "@prisma.test";
    UUID keycloakId = linked ? UUID.randomUUID() : null;
    jdbc.update(
        "INSERT INTO prisma.users (id, email, first_name, last_name, enabled, keycloak_id)"
            + " VALUES (?, ?, 'Ana', 'Perez', ?, ?)",
        id,
        email,
        enabled,
        keycloakId);
    jdbc.update("INSERT INTO prisma.user_roles (user_id, role) VALUES (?, ?)", id, role);
    jdbc.update(
        "INSERT INTO prisma.user_organizations (user_id, organization_id) VALUES (?, ?)",
        id,
        organization);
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

  private int status(
      MockHttpServletRequestBuilder request,
      String subject,
      String email,
      Boolean emailVerified,
      String tokenRole)
      throws Exception {
    return mockMvc
        .perform(
            request.with(
                jwt()
                    .jwt(
                        j -> {
                          j.subject(subject).claim("email", email);
                          if (emailVerified != null) {
                            j.claim("email_verified", emailVerified);
                          }
                        })
                    // Sin pasar por el conversor: la cuenta se da por activa y el rol por
                    // concedido, para probar los controles propios del servicio.
                    .authorities(
                        new SimpleGrantedAuthority("PRISMA_ACCOUNT_ACTIVE"),
                        new SimpleGrantedAuthority("ROLE_" + tokenRole))))
        .andReturn()
        .getResponse()
        .getStatus();
  }

  private int login(UUID subject, String email, Boolean emailVerified) throws Exception {
    return status(
        post("/api/account/session-event")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"event\":\"LOGIN\"}"),
        subject.toString(),
        email,
        emailVerified,
        "VIEWER");
  }

  private MockHttpServletRequestBuilder edit(UUID id, String email, UUID org, String... roles) {
    String list = "\"" + String.join("\",\"", roles) + "\"";
    return put("/api/users/{id}", id)
        .contentType(MediaType.APPLICATION_JSON)
        .content(
            "{\"email\":\""
                + email
                + "\",\"firstName\":\"Ana\",\"lastName\":\"Perez\",\"organizationIds\":[\""
                + org
                + "\"],\"roles\":["
                + list
                + "]}");
  }

  private UUID keycloakIdOf(UUID userId) {
    return jdbc.queryForObject(
        "SELECT keycloak_id FROM prisma.users WHERE id = ?", UUID.class, userId);
  }

  private List<String> rolesOf(UUID userId) {
    return jdbc.queryForList(
        "SELECT role FROM prisma.user_roles WHERE user_id = ? ORDER BY role", String.class, userId);
  }

  private List<UUID> organizationsOf(UUID userId) {
    return jdbc.queryForList(
        "SELECT organization_id FROM prisma.user_organizations WHERE user_id = ?",
        UUID.class,
        userId);
  }

  private List<UUID> loginActorsSince(long before) {
    return jdbc.queryForList(
        "SELECT user_id FROM audit.audit_logs WHERE action = 'LOGIN' ORDER BY created_at OFFSET ?",
        UUID.class,
        before);
  }

  private long loginCount() {
    return jdbc.queryForObject(
        "SELECT count(*) FROM audit.audit_logs WHERE action = 'LOGIN'", Long.class);
  }

  // El responsable pone en su cuenta de Keycloak el correo de un administrador sin vincular.
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void anotherEmailDoesNotGiveTheIdentityOfAnAdministrator(boolean victimLinked) throws Exception {
    Account attacker = account(true, true, "ORG_RESPONSIBLE");
    Account victim = account(true, victimLinked, "PRISMA_ADMIN");

    int result =
        status(
            edit(attacker.id(), attacker.email(), organization, "ORG_RESPONSIBLE", "PRISMA_ADMIN"),
            attacker.keycloakId().toString(),
            victim.email(),
            false,
            "ORG_RESPONSIBLE");

    assertEquals(403, result);
    assertEquals(List.of("ORG_RESPONSIBLE"), rolesOf(attacker.id()));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aLoginWithAnotherEmailStaysOnTheOwnRecord(boolean emailVerified) throws Exception {
    Account attacker = account(true, true, "VIEWER");
    Account victim = account(true, false, "PRISMA_ADMIN");
    long before = loginCount();

    assertEquals(204, login(attacker.keycloakId(), victim.email(), emailVerified));

    assertNull(keycloakIdOf(victim.id()));
    assertEquals(List.of(attacker.id()), loginActorsSince(before));
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(booleans = false)
  void anUnverifiedEmailDoesNotReachAnUnlinkedRecord(Boolean emailVerified) throws Exception {
    Account victim = account(true, false, "PRISMA_ADMIN");

    assertEquals(403, login(UUID.randomUUID(), victim.email(), emailVerified));

    assertNull(keycloakIdOf(victim.id()));
  }

  @Test
  void aDisabledUnlinkedRecordIsNotLinked() throws Exception {
    Account disabled = account(false, false, "VIEWER");

    assertEquals(403, login(UUID.randomUUID(), disabled.email(), true));

    assertNull(keycloakIdOf(disabled.id()));
  }

  @Test
  void aLinkedRecordIsNeitherGivenNorLinkedToAnotherAccount() throws Exception {
    Account victim = account(true, true, "VIEWER");

    assertEquals(403, login(UUID.randomUUID(), victim.email(), true));

    assertEquals(victim.keycloakId(), keycloakIdOf(victim.id()));
  }

  // Dos fichas con la misma cuenta (solo posible por datos anteriores): no se elige una.
  @Test
  void anAccountLinkedToTwoRecordsResolvesToNone() throws Exception {
    Account first = account(true, true, "VIEWER");
    Account second = account(true, false, "PRISMA_ADMIN");
    jdbc.update(
        "UPDATE prisma.users SET keycloak_id = ? WHERE id = ?", first.keycloakId(), second.id());

    assertEquals(403, login(first.keycloakId(), first.email(), true));
    assertEquals(403, login(first.keycloakId(), second.email(), true));
  }

  @Test
  void theFirstLoginOfTheSeedAccountLinksIt() throws Exception {
    UUID subject = UUID.randomUUID();

    assertEquals(204, login(subject, SEED_EMAIL, true));
    assertEquals(subject, keycloakIdOf(SEED_ID));

    // Ya vinculada, se la reconoce por la cuenta aunque el token traiga otro correo.
    long before = loginCount();
    assertEquals(204, login(subject, "otro@prisma.test", false));
    assertEquals(List.of(SEED_ID), loginActorsSince(before));
  }

  // Modo local sin Keycloak: el `sub` puede no ser un UUID, así que no hay con qué vincular.
  @Test
  void aTokenWithoutAKeycloakSubjectReachesOnlyUnlinkedRecords() throws Exception {
    Account unlinked = account(true, false, "VIEWER");
    Account linked = account(true, true, "VIEWER");
    MockHttpServletRequestBuilder event =
        post("/api/account/session-event")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"event\":\"LOGIN\"}");

    assertEquals(204, status(event, "dev", unlinked.email(), true, "VIEWER"));
    assertNull(keycloakIdOf(unlinked.id()));
    assertEquals(403, status(event, "dev", linked.email(), true, "VIEWER"));
  }

  @Test
  void aUserWhoseEmailWasChangedKeepsTheirRecord() throws Exception {
    Account admin = account(true, true, "PRISMA_ADMIN");
    Account member = account(true, true, "VIEWER");
    String newEmail = "n" + UUID.randomUUID() + "@prisma.test";

    assertEquals(
        200,
        status(
            edit(member.id(), newEmail, organization, "VIEWER"),
            admin.keycloakId().toString(),
            admin.email(),
            true,
            "PRISMA_ADMIN"));

    long before = loginCount();
    // Token anterior al cambio y token posterior (el correo cambiado queda sin verificar).
    assertEquals(204, login(member.keycloakId(), member.email(), true));
    assertEquals(204, login(member.keycloakId(), newEmail, false));
    assertEquals(List.of(member.id(), member.id()), loginActorsSince(before));
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void anAdministratorChangesTheirOwnEmailAndOrganizationsTogether(boolean linked)
      throws Exception {
    Account admin = account(true, linked, "PRISMA_ADMIN");
    String subject = (linked ? admin.keycloakId() : UUID.randomUUID()).toString();
    String newEmail = "n" + UUID.randomUUID() + "@prisma.test";

    assertEquals(
        200,
        status(
            edit(admin.id(), newEmail, otherOrganization, "PRISMA_ADMIN"),
            subject,
            admin.email(),
            true,
            "PRISMA_ADMIN"));

    assertEquals(List.of(otherOrganization), organizationsOf(admin.id()));
    if (linked) {
      assertEquals(
          admin.id(),
          jdbc.queryForObject(
              "SELECT user_id FROM audit.audit_logs WHERE action = 'UPDATE' AND resource = ?",
              UUID.class,
              "user:" + admin.id()));
    }
  }
}
