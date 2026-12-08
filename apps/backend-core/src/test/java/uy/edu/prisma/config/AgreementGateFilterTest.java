package uy.edu.prisma.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.ServletException;
import java.io.IOException;
import java.util.Arrays;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import uy.edu.prisma.application.AgreementService;

/** Qué peticiones decide el filtro de los términos y cuáles deja para la autorización. */
class AgreementGateFilterTest {

  private final AgreementService agreement = mock(AgreementService.class);
  private final AgreementGateFilter filter = new AgreementGateFilter(agreement, new ObjectMapper());
  private final Jwt jwt = Jwt.withTokenValue("t").header("alg", "none").subject("s").build();
  private final MockFilterChain chain = new MockFilterChain();
  private final MockHttpServletResponse response = new MockHttpServletResponse();

  @AfterEach
  void clear() {
    SecurityContextHolder.clearContext();
  }

  private void send(String... authorities) throws ServletException, IOException {
    SecurityContextHolder.getContext()
        .setAuthentication(
            new JwtAuthenticationToken(
                jwt, Arrays.stream(authorities).map(SimpleGrantedAuthority::new).toList()));
    filter.doFilter(new MockHttpServletRequest("GET", "/api/users"), response, chain);
  }

  @Test
  void anActiveAccountWithoutAcceptanceIsRejected() throws Exception {
    send(StoredAccountAuthorities.ACTIVE_ACCOUNT);

    assertEquals(403, response.getStatus());
    assertNull(chain.getRequest());
  }

  @Test
  void anActiveAccountThatAcceptedGoesOn() throws Exception {
    when(agreement.hasAccepted(jwt)).thenReturn(true);

    send(StoredAccountAuthorities.ACTIVE_ACCOUNT);

    assertNotNull(chain.getRequest());
  }

  @ParameterizedTest
  @ValueSource(strings = {StoredAccountAuthorities.DISABLED_ACCOUNT, "SCOPE_read"})
  void aSessionThatIsNotAnActiveAccountIsLeftToAuthorization(String authority) throws Exception {
    send(authority);

    assertNotNull(chain.getRequest());
    verifyNoInteractions(agreement);
  }
}
