package uy.edu.prisma.config;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import uy.edu.prisma.application.CurrentUserService;
import uy.edu.prisma.domain.entity.User;
import uy.edu.prisma.domain.entity.UserRole;

class SecurityConfigTest {

  private final SecurityConfig config = new SecurityConfig();
  private final CurrentUserService currentUser = mock(CurrentUserService.class);

  private Jwt jwt(Map<String, Object> claims) {
    return Jwt.withTokenValue("t").header("alg", "none").claims(c -> c.putAll(claims)).build();
  }

  private Collection<GrantedAuthority> authorities(Jwt token) {
    JwtAuthenticationConverter converter = config.jwtAuthenticationConverter(currentUser);
    assertNotNull(converter);
    return converter.convert(token).getAuthorities();
  }

  private void storedRecord(boolean enabled, UserRole... roles) {
    User user = User.builder().enabled(enabled).roles(Set.copyOf(Arrays.asList(roles))).build();
    when(currentUser.userFor(any())).thenReturn(Optional.of(user));
  }

  private static Jwt withRoles(Jwt.Builder builder, String... roles) {
    return builder.claim("realm_access", Map.of("roles", List.of(roles))).build();
  }

  private Jwt tokenWithRoles(String... roles) {
    return withRoles(Jwt.withTokenValue("t").header("alg", "none"), roles);
  }

  private Set<String> names(Jwt token) {
    return authorities(token).stream()
        .map(GrantedAuthority::getAuthority)
        .filter(name -> !name.startsWith("FACTOR_"))
        .collect(Collectors.toSet());
  }

  @Test
  void grantsOnlyTheRolesThatAreInTheTokenAndStored() {
    storedRecord(true, UserRole.PRISMA_ADMIN, UserRole.VIEWER);

    assertEquals(
        Set.of(StoredAccountAuthorities.ACTIVE_ACCOUNT, "ROLE_PRISMA_ADMIN"),
        names(tokenWithRoles("PRISMA_ADMIN", "AUDITOR", "offline_access")));
  }

  @Test
  void aDisabledRecordGetsNoRoles() {
    storedRecord(false, UserRole.PRISMA_ADMIN);

    assertEquals(
        Set.of(StoredAccountAuthorities.DISABLED_ACCOUNT), names(tokenWithRoles("PRISMA_ADMIN")));
  }

  @Test
  void aTokenWithoutARecordGetsNothing() {
    when(currentUser.userFor(any())).thenReturn(Optional.empty());

    assertTrue(names(tokenWithRoles("PRISMA_ADMIN")).isEmpty());
  }

  @Test
  void missingRealmAccessYieldsNoRoles() {
    storedRecord(true, UserRole.PRISMA_ADMIN);

    assertEquals(
        Set.of(StoredAccountAuthorities.ACTIVE_ACCOUNT), names(jwt(Map.of("scope", "openid"))));
  }

  @Test
  void nonIterableRolesAreIgnored() {
    storedRecord(true, UserRole.PRISMA_ADMIN);

    assertEquals(
        Set.of(StoredAccountAuthorities.ACTIVE_ACCOUNT),
        names(jwt(Map.of("realm_access", Map.of("roles", "PRISMA_ADMIN")))));
  }

  // ---- trustedIssuerValidator: con KC_HOSTNAME dinamico el claim "iss" varia segun el host
  // usado para loguearse (prisma.local, localhost, ...), así que se valida contra una lista.

  @Test
  void trustedIssuerValidatorAcceptsAnyIssuerFromTheConfiguredList() {
    OAuth2TokenValidator<Jwt> validator =
        SecurityConfig.trustedIssuerValidator(
            "https://prisma.local/auth/realms/prisma,https://localhost/auth/realms/prisma");

    Jwt viaPrismaLocal = jwt(Map.of("iss", "https://prisma.local/auth/realms/prisma"));
    Jwt viaLocalhost = jwt(Map.of("iss", "https://localhost/auth/realms/prisma"));

    assertFalse(validator.validate(viaPrismaLocal).hasErrors());
    assertFalse(validator.validate(viaLocalhost).hasErrors());
  }

  @Test
  void trustedIssuerValidatorRejectsAnUntrustedIssuer() {
    OAuth2TokenValidator<Jwt> validator =
        SecurityConfig.trustedIssuerValidator("https://prisma.local/auth/realms/prisma");

    Jwt untrusted = jwt(Map.of("iss", "https://evil.example/auth/realms/prisma"));

    OAuth2TokenValidatorResult result = validator.validate(untrusted);
    assertTrue(result.hasErrors());
  }

  @Test
  void trustedIssuerValidatorTrimsWhitespaceAroundEachEntry() {
    OAuth2TokenValidator<Jwt> validator =
        SecurityConfig.trustedIssuerValidator(
            " https://prisma.local/auth/realms/prisma , https://localhost/auth/realms/prisma ");

    Jwt token = jwt(Map.of("iss", "https://localhost/auth/realms/prisma"));

    assertFalse(validator.validate(token).hasErrors());
  }
}
