package uy.edu.prisma;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import uy.edu.prisma.infrastructure.KeycloakAdminClient;

/**
 * El camino de autenticación de Keycloak (RS256, claves por JWKS, issuer de confianza) queda
 * igualmente cubierto por RNF-PRV-03. Además levanta la aplicación con otro archivo de texto:
 * cambiar el archivo y su versión alcanza para que quien había aceptado tenga que volver a hacerlo.
 */
@Testcontainers
@SpringBootTest(classes = PrismaApplication.class)
@AutoConfigureMockMvc
class AgreementGateKeycloakIT {

  private static final String ISSUER = "https://prisma.test/auth/realms/prisma";
  private static final String SEED_EMAIL = "admin@prisma.local";
  private static final UUID SEED_ID = UUID.fromString("b0000000-0000-0000-0000-000000000001");
  private static final RSAKey KEY = newKey();
  private static final HttpServer JWKS = startJwks();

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
    registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> ISSUER);
    registry.add("prisma.keycloak.trusted-issuers", () -> ISSUER);
    registry.add(
        "prisma.keycloak.jwks-uri",
        () -> "http://127.0.0.1:" + JWKS.getAddress().getPort() + "/certs");
    registry.add("prisma.agreement.location", () -> "classpath:agreement/aprobado-9.9.md");
  }

  @AfterAll
  static void stopJwks() {
    JWKS.stop(0);
  }

  @Autowired private MockMvc mockMvc;
  @Autowired private JdbcTemplate jdbc;

  @MockitoBean private KeycloakAdminClient keycloakAdmin;

  private static RSAKey newKey() {
    try {
      return new RSAKeyGenerator(2048).keyID("prueba").generate();
    } catch (JOSEException e) {
      throw new IllegalStateException(e);
    }
  }

  private static HttpServer startJwks() {
    try {
      HttpServer server =
          HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
      byte[] body = new JWKSet(KEY.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
      server.createContext(
          "/certs",
          exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
              out.write(body);
            }
          });
      server.start();
      return server;
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String token(String email) throws JOSEException {
    SignedJWT signed =
        new SignedJWT(
            new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(KEY.getKeyID()).build(),
            new JWTClaimsSet.Builder()
                .issuer(ISSUER)
                .subject(UUID.randomUUID().toString())
                .expirationTime(Date.from(Instant.now().plusSeconds(600)))
                .claim("email", email)
                .claim("email_verified", true)
                .claim("realm_access", Map.of("roles", List.of("PRISMA_ADMIN")))
                .build());
    signed.sign(new RSASSASigner(KEY));
    return "Bearer " + signed.serialize();
  }

  @Test
  void aNewVersionOfTheFileAsksToAcceptAgain() throws Exception {
    // Quien aceptó la versión anterior.
    jdbc.update(
        "INSERT INTO prisma.agreement_acceptances (user_id, version, content_sha256)"
            + " VALUES (?, '0.1', ?)",
        SEED_ID,
        "0".repeat(64));
    String authorization = token(SEED_EMAIL);

    mockMvc
        .perform(get("/api/users").header(HttpHeaders.AUTHORIZATION, authorization))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("AGREEMENT_REQUIRED"));
    mockMvc
        .perform(get("/api/agreement"))
        .andExpect(jsonPath("$.version").value("9.9"))
        .andExpect(jsonPath("$.preliminary").value(false));
    mockMvc
        .perform(
            post("/api/agreement/acceptance")
                .header(HttpHeaders.AUTHORIZATION, authorization)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":\"9.9\"}"))
        .andExpect(status().isOk());
    mockMvc
        .perform(get("/api/users").header(HttpHeaders.AUTHORIZATION, authorization))
        .andExpect(status().isOk());
  }
}
