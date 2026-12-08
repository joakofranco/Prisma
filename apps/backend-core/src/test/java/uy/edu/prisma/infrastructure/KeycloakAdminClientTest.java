package uy.edu.prisma.infrastructure;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.json.JsonMapper;
import uy.edu.prisma.config.KeycloakAdminConfig.KeycloakAdminProperties;
import uy.edu.prisma.domain.exception.InvalidRequestException;

/**
 * Cada método público de {@link KeycloakAdminClient} propaga las excepciones (a diferencia de
 * {@link AiEvidenceClient}, que es best-effort) -- ver el javadoc de la clase: dejar un usuario "a
 * medias" en Keycloak es justo el bug que este cliente corrige, así que un fallo debe notarse.
 */
class KeycloakAdminClientTest {

  private static final String BASE_URL = "http://keycloak.test";
  private static final KeycloakAdminProperties PROPERTIES =
      new KeycloakAdminProperties(BASE_URL, "prisma", "prisma-backend", "secret");

  private MockRestServiceServer server;
  private KeycloakAdminClient client;

  @BeforeEach
  void setUp() {
    RestClient.Builder builder =
        RestClient.builder()
            .baseUrl(BASE_URL)
            .configureMessageConverters(
                converters ->
                    converters.withJsonConverter(
                        new JacksonJsonHttpMessageConverter(
                            JsonMapper.builder().configureForJackson2().build())));
    server = MockRestServiceServer.bindTo(builder).build();
    client = new KeycloakAdminClient(builder.build(), PROPERTIES);
  }

  private void expectAdminTokenForPublicHost(String token, String proto, String host) {
    server
        .expect(requestTo(BASE_URL + "/realms/prisma/protocol/openid-connect/token"))
        .andExpect(method(HttpMethod.POST))
        .andExpect(header("X-Forwarded-Proto", proto))
        .andExpect(header("X-Forwarded-Host", host))
        .andRespond(
            withSuccess(
                "{\"access_token\":\"" + token + "\",\"expires_in\":300}",
                MediaType.APPLICATION_JSON));
  }

  private void expectAdminToken() {
    server
        .expect(requestTo(BASE_URL + "/realms/prisma/protocol/openid-connect/token"))
        .andExpect(method(HttpMethod.POST))
        .andRespond(
            withSuccess(
                "{\"access_token\":\"tok\",\"expires_in\":300}", MediaType.APPLICATION_JSON));
  }

  @Test
  void createUserAssignsRolesAndReturnsKeycloakId() {
    UUID keycloakId = UUID.randomUUID();
    expectAdminToken();
    server
        .expect(requestTo(BASE_URL + "/admin/realms/prisma/users"))
        .andExpect(method(HttpMethod.POST))
        .andRespond(
            withStatus(HttpStatus.CREATED)
                .location(
                    java.net.URI.create(BASE_URL + "/admin/realms/prisma/users/" + keycloakId)));
    server
        .expect(
            requestTo(
                BASE_URL + "/admin/realms/prisma/users/" + keycloakId + "/role-mappings/realm"))
        .andExpect(method(HttpMethod.GET))
        .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
    server
        .expect(requestTo(BASE_URL + "/admin/realms/prisma/roles/AUDITOR"))
        .andExpect(method(HttpMethod.GET))
        .andRespond(
            withSuccess("{\"id\":\"role-1\",\"name\":\"AUDITOR\"}", MediaType.APPLICATION_JSON));
    server
        .expect(
            requestTo(
                BASE_URL + "/admin/realms/prisma/users/" + keycloakId + "/role-mappings/realm"))
        .andExpect(method(HttpMethod.POST))
        .andRespond(withSuccess());

    UUID result = client.createUser("a@test.com", "Ana", "Test", "Passw0rd!", Set.of("AUDITOR"));

    assertEquals(keycloakId, result);
    server.verify();
  }

  @Test
  void createUserThrowsWhenLocationHeaderMissing() {
    expectAdminToken();
    server
        .expect(requestTo(BASE_URL + "/admin/realms/prisma/users"))
        .andExpect(method(HttpMethod.POST))
        .andRespond(withStatus(HttpStatus.CREATED)); // sin header Location

    assertThrows(
        IllegalStateException.class,
        () -> client.createUser("a@test.com", "Ana", "Test", "Passw0rd!", Set.of()));
  }

  @Test
  void createUserRollsBackWhenRoleAssignmentFails() {
    UUID keycloakId = UUID.randomUUID();
    expectAdminToken();
    server
        .expect(requestTo(BASE_URL + "/admin/realms/prisma/users"))
        .andExpect(method(HttpMethod.POST))
        .andRespond(
            withStatus(HttpStatus.CREATED)
                .location(
                    java.net.URI.create(BASE_URL + "/admin/realms/prisma/users/" + keycloakId)));
    server
        .expect(
            requestTo(
                BASE_URL + "/admin/realms/prisma/users/" + keycloakId + "/role-mappings/realm"))
        .andExpect(method(HttpMethod.GET))
        .andRespond(withServerError());
    // No debe quedar un usuario huérfano en Keycloak si no se le pudieron asignar los roles:
    server
        .expect(requestTo(BASE_URL + "/admin/realms/prisma/users/" + keycloakId))
        .andExpect(method(HttpMethod.DELETE))
        .andRespond(withSuccess());

    assertThrows(
        RestClientException.class,
        () -> client.createUser("a@test.com", "Ana", "Test", "Passw0rd!", Set.of("AUDITOR")));
    server.verify();
  }

  // ---- Invitación (RF-USR-05, PRI-240) ----

  @Test
  void createInvitedUserSendsNoPasswordAndAnUnverifiedEmail() {
    UUID keycloakId = UUID.randomUUID();
    expectAdminToken();
    server
        .expect(requestTo(BASE_URL + "/admin/realms/prisma/users"))
        .andExpect(method(HttpMethod.POST))
        .andExpect(jsonPath("$.emailVerified").value(false))
        .andExpect(jsonPath("$.enabled").value(true))
        .andExpect(jsonPath("$.credentials").doesNotExist())
        .andRespond(
            withStatus(HttpStatus.CREATED)
                .location(
                    java.net.URI.create(BASE_URL + "/admin/realms/prisma/users/" + keycloakId)));
    server
        .expect(
            requestTo(
                BASE_URL + "/admin/realms/prisma/users/" + keycloakId + "/role-mappings/realm"))
        .andExpect(method(HttpMethod.GET))
        .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
    server
        .expect(requestTo(BASE_URL + "/admin/realms/prisma/roles/INTERNAL_EVALUATOR"))
        .andExpect(method(HttpMethod.GET))
        .andRespond(
            withSuccess(
                "{\"id\":\"role-2\",\"name\":\"INTERNAL_EVALUATOR\"}", MediaType.APPLICATION_JSON));
    server
        .expect(
            requestTo(
                BASE_URL + "/admin/realms/prisma/users/" + keycloakId + "/role-mappings/realm"))
        .andExpect(method(HttpMethod.POST))
        .andRespond(withSuccess());

    UUID result =
        client.createInvitedUser("l@test.com", "Lucía", "Fernández", Set.of("INTERNAL_EVALUATOR"));

    assertEquals(keycloakId, result);
    server.verify();
  }

  @Test
  void sendExecuteActionsEmailAsksForTheActionsWithLifespanAndRedirect() {
    UUID keycloakId = UUID.randomUUID();
    expectAdminTokenForPublicHost("tok-publico", "https", "prisma.test");
    server
        .expect(
            requestTo(
                org.hamcrest.Matchers.startsWith(
                    BASE_URL
                        + "/admin/realms/prisma/users/"
                        + keycloakId
                        + "/execute-actions-email")))
        .andExpect(method(HttpMethod.PUT))
        .andExpect(header("Authorization", "Bearer tok-publico"))
        .andExpect(header("X-Forwarded-Proto", "https"))
        .andExpect(header("X-Forwarded-Host", "prisma.test"))
        .andExpect(queryParam("lifespan", "259200"))
        .andExpect(queryParam("client_id", "prisma-frontend"))
        // La URL viaja codificada como valor de query (Keycloak la decodifica).
        .andExpect(queryParam("redirect_uri", "https%3A%2F%2Fprisma.test"))
        .andExpect(content().json("[\"VERIFY_EMAIL\",\"UPDATE_PASSWORD\"]"))
        .andRespond(withNoContent());

    client.sendExecuteActionsEmail(
        keycloakId,
        List.of("VERIFY_EMAIL", "UPDATE_PASSWORD"),
        259200,
        "prisma-frontend",
        "https://prisma.test");

    server.verify();
  }

  // ---- PRI-379: el enlace del correo tiene que salir con el host PÚBLICO, no con keycloak:8443
  // ----

  private void sendInvitationTo(String publicUrl, java.util.function.Consumer<String> check) {
    UUID keycloakId = UUID.randomUUID();
    expectAdminToken();
    server
        .expect(
            requestTo(
                org.hamcrest.Matchers.startsWith(
                    BASE_URL
                        + "/admin/realms/prisma/users/"
                        + keycloakId
                        + "/execute-actions-email")))
        .andExpect(request -> check.accept(request.getHeaders().getFirst("X-Forwarded-Host")))
        .andExpect(
            request -> {
              String proto = request.getHeaders().getFirst("X-Forwarded-Proto");
              assertEquals(publicUrl.substring(0, publicUrl.indexOf("://")), proto);
            })
        .andRespond(withNoContent());

    client.sendExecuteActionsEmail(
        keycloakId, List.of("VERIFY_EMAIL"), 259200, "prisma-frontend", publicUrl);

    server.verify();
  }

  @Test
  void invitationLinkUsesThePublicHostWithoutTheDefaultPort() {
    sendInvitationTo(
        "https://prisma.home-uy.site", host -> assertEquals("prisma.home-uy.site", host));
  }

  @Test
  void invitationLinkKeepsANonStandardPublicPort() {
    sendInvitationTo("http://localhost:8080", host -> assertEquals("localhost:8080", host));
  }

  @Test
  void invitationWithAnInvalidPublicUrlSendsNoForwardedHeaders() {
    UUID keycloakId = UUID.randomUUID();
    server
        .expect(requestTo(BASE_URL + "/realms/prisma/protocol/openid-connect/token"))
        .andExpect(method(HttpMethod.POST))
        .andExpect(request -> assertNull(request.getHeaders().getFirst("X-Forwarded-Host")))
        .andExpect(request -> assertNull(request.getHeaders().getFirst("X-Forwarded-Proto")))
        .andRespond(
            withSuccess(
                "{\"access_token\":\"tok-normal\",\"expires_in\":300}",
                MediaType.APPLICATION_JSON));
    server
        .expect(
            requestTo(
                org.hamcrest.Matchers.startsWith(
                    BASE_URL
                        + "/admin/realms/prisma/users/"
                        + keycloakId
                        + "/execute-actions-email")))
        .andExpect(header("Authorization", "Bearer tok-normal"))
        .andExpect(request -> assertNull(request.getHeaders().getFirst("X-Forwarded-Host")))
        .andExpect(request -> assertNull(request.getHeaders().getFirst("X-Forwarded-Proto")))
        .andRespond(withNoContent());

    client.sendExecuteActionsEmail(
        keycloakId, List.of("VERIFY_EMAIL"), 259200, "prisma-frontend", "no es una url");

    server.verify();
  }

  @Test
  void consecutiveInvitationsAskForThePublicHostTokenOnlyOnce() {
    UUID first = UUID.randomUUID();
    UUID second = UUID.randomUUID();
    expectAdminTokenForPublicHost("tok-publico", "https", "prisma.home-uy.site");
    for (UUID id : List.of(first, second)) {
      server
          .expect(
              requestTo(
                  org.hamcrest.Matchers.startsWith(
                      BASE_URL + "/admin/realms/prisma/users/" + id + "/execute-actions-email")))
          .andExpect(header("Authorization", "Bearer tok-publico"))
          .andRespond(withNoContent());
    }

    client.sendExecuteActionsEmail(
        first, List.of("VERIFY_EMAIL"), 259200, "prisma-frontend", "https://prisma.home-uy.site");
    client.sendExecuteActionsEmail(
        second, List.of("VERIFY_EMAIL"), 259200, "prisma-frontend", "https://prisma.home-uy.site");

    server.verify();
  }

  @Test
  void sendExecuteActionsEmailFailureIsReportedAsEmailDelivery() {
    UUID keycloakId = UUID.randomUUID();
    expectAdminToken();
    server
        .expect(
            requestTo(
                org.hamcrest.Matchers.startsWith(
                    BASE_URL
                        + "/admin/realms/prisma/users/"
                        + keycloakId
                        + "/execute-actions-email")))
        .andRespond(withServerError());

    assertThrows(
        KeycloakAdminClient.EmailDeliveryException.class,
        () ->
            client.sendExecuteActionsEmail(
                keycloakId, List.of("UPDATE_PASSWORD"), 60, "prisma-frontend", "https://x.test"));
  }

  @Test
  void updateProfileSendsEnabledFlag() {
    UUID keycloakId = UUID.randomUUID();
    expectAdminToken();
    server
        .expect(requestTo(BASE_URL + "/admin/realms/prisma/users/" + keycloakId))
        .andExpect(method(HttpMethod.PUT))
        .andExpect(content().contentType(MediaType.APPLICATION_JSON))
        .andRespond(withSuccess());

    assertDoesNotThrow(() -> client.updateProfile(keycloakId, "a@test.com", "Ana", "Test", false));
    server.verify();
  }

  @Test
  void assignRealmRolesRemovesAndAddsToMatchDesiredSet() {
    UUID keycloakId = UUID.randomUUID();
    expectAdminToken();
    server
        .expect(
            requestTo(
                BASE_URL + "/admin/realms/prisma/users/" + keycloakId + "/role-mappings/realm"))
        .andExpect(method(HttpMethod.GET))
        .andRespond(
            withSuccess("[{\"id\":\"r0\",\"name\":\"OLD_ROLE\"}]", MediaType.APPLICATION_JSON));
    server
        .expect(
            requestTo(
                BASE_URL + "/admin/realms/prisma/users/" + keycloakId + "/role-mappings/realm"))
        .andExpect(method(HttpMethod.DELETE))
        .andRespond(withSuccess());
    server
        .expect(requestTo(BASE_URL + "/admin/realms/prisma/roles/NEW_ROLE"))
        .andExpect(method(HttpMethod.GET))
        .andRespond(
            withSuccess("{\"id\":\"r1\",\"name\":\"NEW_ROLE\"}", MediaType.APPLICATION_JSON));
    server
        .expect(
            requestTo(
                BASE_URL + "/admin/realms/prisma/users/" + keycloakId + "/role-mappings/realm"))
        .andExpect(method(HttpMethod.POST))
        .andRespond(withSuccess());

    client.assignRealmRoles(keycloakId, Set.of("NEW_ROLE"));

    server.verify();
  }

  @Test
  void assignRealmRolesSkipsRolesAlreadyAssigned() {
    UUID keycloakId = UUID.randomUUID();
    expectAdminToken();
    server
        .expect(
            requestTo(
                BASE_URL + "/admin/realms/prisma/users/" + keycloakId + "/role-mappings/realm"))
        .andExpect(method(HttpMethod.GET))
        .andRespond(
            withSuccess("[{\"id\":\"r1\",\"name\":\"AUDITOR\"}]", MediaType.APPLICATION_JSON));

    // Ni DELETE ni POST de role-mappings deberían ejecutarse: ya está el rol que se pidió.
    client.assignRealmRoles(keycloakId, Set.of("AUDITOR"));

    server.verify();
  }

  @Test
  void assignRealmRolesRemovesAllWhenDesiredIsNull() {
    UUID keycloakId = UUID.randomUUID();
    expectAdminToken();
    server
        .expect(
            requestTo(
                BASE_URL + "/admin/realms/prisma/users/" + keycloakId + "/role-mappings/realm"))
        .andExpect(method(HttpMethod.GET))
        .andRespond(
            withSuccess("[{\"id\":\"r1\",\"name\":\"AUDITOR\"}]", MediaType.APPLICATION_JSON));
    server
        .expect(
            requestTo(
                BASE_URL + "/admin/realms/prisma/users/" + keycloakId + "/role-mappings/realm"))
        .andExpect(method(HttpMethod.DELETE))
        .andRespond(withSuccess());

    client.assignRealmRoles(keycloakId, null);

    server.verify();
  }

  @Test
  void resetPasswordSendsTemporaryCredential() {
    UUID keycloakId = UUID.randomUUID();
    expectAdminToken();
    server
        .expect(
            requestTo(BASE_URL + "/admin/realms/prisma/users/" + keycloakId + "/reset-password"))
        .andExpect(method(HttpMethod.PUT))
        .andRespond(withSuccess());

    assertDoesNotThrow(() -> client.resetPassword(keycloakId, "NuevaPass1!"));
    server.verify();
  }

  @Test
  void removeOtpCredentialsDeletesOnlyTheOtpOnesAndKeepsThePassword() {
    UUID keycloakId = UUID.randomUUID();
    String base = BASE_URL + "/admin/realms/prisma/users/" + keycloakId + "/credentials";
    expectAdminToken();
    server
        .expect(requestTo(base))
        .andExpect(method(HttpMethod.GET))
        .andRespond(
            withSuccess(
                "[{\"id\":\"c-pass\",\"type\":\"password\",\"createdDate\":1},"
                    + "{\"id\":\"c-otp1\",\"type\":\"otp\",\"userLabel\":\"viejo\"},"
                    + "{\"id\":\"c-otp2\",\"type\":\"otp\",\"userLabel\":\"nuevo\"}]",
                MediaType.APPLICATION_JSON));
    server
        .expect(requestTo(base + "/c-otp1"))
        .andExpect(method(HttpMethod.DELETE))
        .andRespond(withStatus(HttpStatus.NO_CONTENT));
    server
        .expect(requestTo(base + "/c-otp2"))
        .andExpect(method(HttpMethod.DELETE))
        .andRespond(withStatus(HttpStatus.NO_CONTENT));

    assertEquals(2, client.removeOtpCredentials(keycloakId));
    // Nunca se pidió borrar «c-pass»: MockRestServiceServer falla ante una request no esperada.
    server.verify();
  }

  // ---- PRI-233: bloqueo de cuenta por intentos fallidos ----

  private String bruteForceUrl(UUID keycloakId) {
    return BASE_URL + "/admin/realms/prisma/attack-detection/brute-force/users/" + keycloakId;
  }

  @Test
  void loginFailureStatusReadsTheLockAndTheFailureCount() {
    UUID keycloakId = UUID.randomUUID();
    expectAdminToken();
    server
        .expect(requestTo(bruteForceUrl(keycloakId)))
        .andExpect(method(HttpMethod.GET))
        .andRespond(
            withSuccess(
                "{\"numFailures\":10,\"disabled\":true,\"lastIPFailure\":\"10.0.0.1\","
                    + "\"lastFailure\":1793999000000,\"extra\":\"ignorado\"}",
                MediaType.APPLICATION_JSON));

    var status = client.loginFailureStatus(keycloakId);

    assertTrue(status.disabled());
    assertEquals(10, status.numFailures());
    server.verify();
  }

  @Test
  void loginFailureStatusOfAUserWithoutFailuresIsNotLocked() {
    UUID keycloakId = UUID.randomUUID();
    expectAdminToken();
    server
        .expect(requestTo(bruteForceUrl(keycloakId)))
        .andRespond(
            withSuccess(
                "{\"numFailures\":0,\"disabled\":false,\"lastFailure\":0}",
                MediaType.APPLICATION_JSON));

    var status = client.loginFailureStatus(keycloakId);

    assertFalse(status.disabled());
    assertEquals(0, status.numFailures());
  }

  @Test
  void clearLoginFailuresDeletesTheBruteForceRecordOfThatUserOnly() {
    UUID keycloakId = UUID.randomUUID();
    expectAdminToken();
    server
        .expect(requestTo(bruteForceUrl(keycloakId)))
        .andExpect(method(HttpMethod.DELETE))
        .andExpect(header("Authorization", "Bearer tok"))
        .andRespond(withStatus(HttpStatus.NO_CONTENT));

    assertDoesNotThrow(() -> client.clearLoginFailures(keycloakId));
    server.verify();
  }

  @Test
  void unlockErrorsFromKeycloakArePropagated() {
    UUID keycloakId = UUID.randomUUID();
    expectAdminToken();
    server
        .expect(requestTo(bruteForceUrl(keycloakId)))
        .andRespond(withStatus(HttpStatus.FORBIDDEN));

    assertThrows(Exception.class, () -> client.clearLoginFailures(keycloakId));
  }

  @Test
  void removeOtpCredentialsReturnsZeroWhenTheUserHasNoOtp() {
    UUID keycloakId = UUID.randomUUID();
    expectAdminToken();
    server
        .expect(requestTo(BASE_URL + "/admin/realms/prisma/users/" + keycloakId + "/credentials"))
        .andExpect(method(HttpMethod.GET))
        .andRespond(
            withSuccess("[{\"id\":\"c-pass\",\"type\":\"password\"}]", MediaType.APPLICATION_JSON));

    assertEquals(0, client.removeOtpCredentials(keycloakId));
    server.verify();
  }

  @Test
  void removeOtpCredentialsPropagatesKeycloakErrors() {
    UUID keycloakId = UUID.randomUUID();
    expectAdminToken();
    server
        .expect(requestTo(BASE_URL + "/admin/realms/prisma/users/" + keycloakId + "/credentials"))
        .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

    assertThrows(Exception.class, () -> client.removeOtpCredentials(keycloakId));
  }

  @Test
  void verifyPasswordReturnsTrueWhenKeycloakIssuesToken() {
    server
        .expect(requestTo(BASE_URL + "/realms/prisma/protocol/openid-connect/token"))
        .andExpect(method(HttpMethod.POST))
        .andRespond(
            withSuccess(
                "{\"access_token\":\"tok\",\"expires_in\":300}", MediaType.APPLICATION_JSON));

    assertTrue(client.verifyPassword("a@test.com", "Passw0rd!"));
    server.verify();
  }

  @Test
  void verifyPasswordReturnsFalseOnBadRequest() {
    server
        .expect(requestTo(BASE_URL + "/realms/prisma/protocol/openid-connect/token"))
        .andRespond(
            withStatus(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"error\":\"invalid_grant\"}"));

    assertFalse(client.verifyPassword("a@test.com", "mala"));
  }

  @Test
  void verifyPasswordReturnsFalseOnUnauthorized() {
    server
        .expect(requestTo(BASE_URL + "/realms/prisma/protocol/openid-connect/token"))
        .andRespond(
            withStatus(HttpStatus.UNAUTHORIZED)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"error\":\"invalid_grant\"}"));

    assertFalse(client.verifyPassword("a@test.com", "mala"));
  }

  @Test
  void verifyPasswordPropagatesServerErrors() {
    server
        .expect(requestTo(BASE_URL + "/realms/prisma/protocol/openid-connect/token"))
        .andRespond(withServerError());

    assertThrows(RestClientException.class, () -> client.verifyPassword("a@test.com", "x"));
  }

  @Test
  void createUserTranslatesInvalidEmailFromKeycloakInto400Message() {
    expectAdminToken();
    server
        .expect(requestTo(BASE_URL + "/admin/realms/prisma/users"))
        .andExpect(method(HttpMethod.POST))
        .andRespond(
            withStatus(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"field\":\"email\",\"errorMessage\":\"error-invalid-email\"}"));

    InvalidRequestException ex =
        assertThrows(
            InvalidRequestException.class,
            () -> client.createUser("mal@x", "Ana", "Test", "Passw0rd!", Set.of()));
    assertEquals("El email no es válido", ex.getMessage());
  }

  @Test
  void updateProfileTranslatesInvalidEmailFromKeycloak() {
    UUID keycloakId = UUID.randomUUID();
    expectAdminToken();
    server
        .expect(requestTo(BASE_URL + "/admin/realms/prisma/users/" + keycloakId))
        .andRespond(
            withStatus(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"field\":\"email\",\"errorMessage\":\"error-invalid-email\"}"));

    InvalidRequestException ex =
        assertThrows(
            InvalidRequestException.class,
            () -> client.updateProfile(keycloakId, "mal@x", "Ana", "Test", true));
    assertEquals("El email no es válido", ex.getMessage());
  }

  @Test
  void setPasswordTranslatesPolicyViolationFromKeycloak() {
    UUID keycloakId = UUID.randomUUID();
    expectAdminToken();
    server
        .expect(
            requestTo(BASE_URL + "/admin/realms/prisma/users/" + keycloakId + "/reset-password"))
        .andRespond(
            withStatus(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body(
                    "{\"error\":\"invalid_password\",\"error_description\":\"Invalid password\"}"));

    InvalidRequestException ex =
        assertThrows(
            InvalidRequestException.class, () -> client.setPermanentPassword(keycloakId, "x"));
    assertTrue(ex.getMessage().contains("política de seguridad"));
  }

  // Códigos devueltos por Keycloak 26.7.5 ante cada regla de passwordPolicy.
  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.CsvSource(
      delimiter = '|',
      value = {
        "invalidPasswordMinLengthMessage|La contraseña debe tener al menos 12 caracteres",
        "invalidPasswordMinUpperCaseCharsMessage|La contraseña debe incluir al menos una mayúscula",
        "invalidPasswordMinLowerCaseCharsMessage|La contraseña debe incluir al menos una minúscula",
        "invalidPasswordMinDigitsMessage|La contraseña debe incluir al menos un número",
        "invalidPasswordMinSpecialCharsMessage|La contraseña debe incluir al menos un símbolo",
        "invalidPasswordNotUsernameMessage|La contraseña no puede ser igual al email",
        "invalidPasswordNotEmailMessage|La contraseña no puede ser igual al email",
        "invalidPasswordHistoryMessage|La contraseña no puede repetir ninguna de las últimas 5"
            + " (incluida la actual)",
        "invalidPasswordBlacklistedMessage|La contraseña no cumple la política de seguridad del"
            + " sistema"
      })
  void eachPasswordPolicyRejectionHasItsOwnMessage(String error, String message) {
    UUID keycloakId = UUID.randomUUID();
    expectAdminToken();
    server
        .expect(
            requestTo(BASE_URL + "/admin/realms/prisma/users/" + keycloakId + "/reset-password"))
        .andRespond(
            withStatus(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"error\":\"" + error + "\",\"error_description\":\"Contraseña\"}"));

    InvalidRequestException ex =
        assertThrows(
            InvalidRequestException.class, () -> client.setPermanentPassword(keycloakId, "x"));
    assertEquals(message, ex.getMessage());
  }

  @Test
  void createUserTranslatesUnknownKeycloak400IntoGenericMessage() {
    expectAdminToken();
    server
        .expect(requestTo(BASE_URL + "/admin/realms/prisma/users"))
        .andRespond(withStatus(HttpStatus.BAD_REQUEST));

    assertThrows(
        InvalidRequestException.class,
        () -> client.createUser("a@test.com", "Ana", "Test", "Passw0rd!", Set.of()));
  }

  @Test
  void createUserStillPropagatesServerErrors() {
    expectAdminToken();
    server.expect(requestTo(BASE_URL + "/admin/realms/prisma/users")).andRespond(withServerError());

    assertThrows(
        RestClientException.class,
        () -> client.createUser("a@test.com", "Ana", "Test", "Passw0rd!", Set.of()));
  }

  @Test
  void deleteUserSucceeds() {
    UUID keycloakId = UUID.randomUUID();
    expectAdminToken();
    server
        .expect(requestTo(BASE_URL + "/admin/realms/prisma/users/" + keycloakId))
        .andExpect(method(HttpMethod.DELETE))
        .andRespond(withSuccess());

    assertDoesNotThrow(() -> client.deleteUser(keycloakId));
    server.verify();
  }

  @Test
  void deleteUserSwallowsErrorsFromKeycloak() {
    UUID keycloakId = UUID.randomUUID();
    expectAdminToken();
    server
        .expect(requestTo(BASE_URL + "/admin/realms/prisma/users/" + keycloakId))
        .andExpect(method(HttpMethod.DELETE))
        .andRespond(withServerError());

    // No debe bloquear el borrado del usuario local por un problema del lado de Keycloak.
    assertDoesNotThrow(() -> client.deleteUser(keycloakId));
  }

  @Test
  void adminTokenIsCachedAcrossCallsWithinExpiry() {
    UUID keycloakId1 = UUID.randomUUID();
    UUID keycloakId2 = UUID.randomUUID();
    expectAdminToken(); // una sola vez: la segunda llamada reutiliza el token cacheado
    server
        .expect(requestTo(BASE_URL + "/admin/realms/prisma/users/" + keycloakId1))
        .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer tok"))
        .andRespond(withSuccess());
    server
        .expect(requestTo(BASE_URL + "/admin/realms/prisma/users/" + keycloakId2))
        .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer tok"))
        .andRespond(withSuccess());

    client.deleteUser(keycloakId1);
    client.deleteUser(keycloakId2);

    server.verify();
  }

  @Test
  void fetchLoginFailuresFiltersOutEventsAtOrBeforeSince() {
    expectAdminToken();
    server
        .expect(requestTo(BASE_URL + "/admin/realms/prisma/events?type=LOGIN_ERROR&max=100"))
        .andExpect(method(HttpMethod.GET))
        .andRespond(
            withSuccess(
                """
                [
                  {"time": 1000, "type": "LOGIN_ERROR", "ipAddress": "1.1.1.1", "error": "invalid_user_credentials", "details": {"username": "old@test.com"}},
                  {"time": 2000, "type": "LOGIN_ERROR", "ipAddress": "2.2.2.2", "error": "user_not_found", "details": {"username": "new@test.com"}}
                ]
                """,
                MediaType.APPLICATION_JSON));

    List<KeycloakAdminClient.LoginFailureEvent> result = client.fetchLoginFailures(1000);

    assertEquals(1, result.size());
    assertEquals("new@test.com", result.get(0).username());
    assertEquals("2.2.2.2", result.get(0).ipAddress());
    assertEquals("user_not_found", result.get(0).error());
    assertEquals(2000, result.get(0).time());
    server.verify();
  }

  @Test
  void fetchLoginFailuresReturnsEmptyWhenKeycloakHasNoEvents() {
    expectAdminToken();
    server
        .expect(requestTo(BASE_URL + "/admin/realms/prisma/events?type=LOGIN_ERROR&max=100"))
        .andExpect(method(HttpMethod.GET))
        .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

    List<KeycloakAdminClient.LoginFailureEvent> result = client.fetchLoginFailures(0);

    assertTrue(result.isEmpty());
  }

  // testSmtpConnection: Keycloak (26.x) manda SIEMPRE el correo de prueba al "usuario actualmente
  // logueado" -- acá, la cuenta de servicio service-account-prisma-backend -- e ignora cualquier
  // parámetro de destinatario (ver el javadoc del método). Por eso el cliente le cambia el email a
  // esa cuenta antes de pedir la prueba y SIEMPRE lo restaura después.

  private static final String SA_USERNAME = "service-account-prisma-backend";
  private static final UUID SA_ID = UUID.randomUUID();

  private void expectFindServiceAccount(String currentEmail) {
    String body =
        currentEmail == null
            ? "[{\"id\":\"" + SA_ID + "\"}]"
            : "[{\"id\":\"" + SA_ID + "\",\"email\":\"" + currentEmail + "\"}]";
    server
        .expect(
            requestTo(
                BASE_URL + "/admin/realms/prisma/users?username=" + SA_USERNAME + "&exact=true"))
        .andExpect(method(HttpMethod.GET))
        .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
  }

  private void expectGetServiceAccountEmail(String currentEmail) {
    String body =
        currentEmail == null
            ? "{\"id\":\"" + SA_ID + "\"}"
            : "{\"id\":\"" + SA_ID + "\",\"email\":\"" + currentEmail + "\"}";
    server
        .expect(requestTo(BASE_URL + "/admin/realms/prisma/users/" + SA_ID))
        .andExpect(method(HttpMethod.GET))
        .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
  }

  private void expectSetServiceAccountEmail(String email) {
    server
        .expect(requestTo(BASE_URL + "/admin/realms/prisma/users/" + SA_ID))
        .andExpect(method(HttpMethod.PUT))
        .andExpect(jsonPath("$.email").value(email))
        .andRespond(withSuccess());
  }

  @Test
  void testSmtpConnectionEnviaAlDestinatarioPedidoYRestauraElEmailAnterior() {
    expectAdminToken();
    expectFindServiceAccount("anterior@prisma.uy");
    expectGetServiceAccountEmail("anterior@prisma.uy");
    expectSetServiceAccountEmail("destino@cualquiera.com");
    server
        .expect(requestTo(BASE_URL + "/admin/realms/prisma/testSMTPConnection"))
        .andExpect(method(HttpMethod.POST))
        .andRespond(withSuccess());
    expectSetServiceAccountEmail("anterior@prisma.uy");

    client.testSmtpConnection(Map.of("host", "smtp.test"), "destino@cualquiera.com");

    server.verify();
  }

  @Test
  void testSmtpConnectionSinEmailPrevioLoRestauraVacioYNoNulo() {
    expectAdminToken();
    expectFindServiceAccount(null);
    expectGetServiceAccountEmail(null);
    expectSetServiceAccountEmail("destino@cualquiera.com");
    server
        .expect(requestTo(BASE_URL + "/admin/realms/prisma/testSMTPConnection"))
        .andExpect(method(HttpMethod.POST))
        .andRespond(withSuccess());
    expectSetServiceAccountEmail("");

    client.testSmtpConnection(Map.of("host", "smtp.test"), "destino@cualquiera.com");

    server.verify();
  }

  @Test
  void testSmtpConnectionSiKeycloakFallaIgualRestauraElEmailYPropagaElError() {
    expectAdminToken();
    expectFindServiceAccount("anterior@prisma.uy");
    expectGetServiceAccountEmail("anterior@prisma.uy");
    expectSetServiceAccountEmail("destino@cualquiera.com");
    server
        .expect(requestTo(BASE_URL + "/admin/realms/prisma/testSMTPConnection"))
        .andExpect(method(HttpMethod.POST))
        .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));
    expectSetServiceAccountEmail("anterior@prisma.uy");

    assertThrows(
        InvalidRequestException.class,
        () -> client.testSmtpConnection(Map.of("host", "smtp.test"), "destino@cualquiera.com"));

    server.verify();
  }

  @Test
  void testSmtpConnectionSinCuentaDeServicioLanzaSinLlamarAKeycloakDeMas() {
    expectAdminToken();
    server
        .expect(
            requestTo(
                BASE_URL + "/admin/realms/prisma/users?username=" + SA_USERNAME + "&exact=true"))
        .andExpect(method(HttpMethod.GET))
        .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));

    assertThrows(
        InvalidRequestException.class,
        () -> client.testSmtpConnection(Map.of("host", "smtp.test"), "destino@cualquiera.com"));

    server.verify();
  }
}
