package uy.edu.prisma.config;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.oauth2.server.resource.web.access.BearerTokenAccessDeniedHandler;
import org.springframework.security.web.access.AccessDeniedHandler;

/**
 * Respuesta a un token válido al que la cadena de seguridad le niega el paso por su ficha (ver
 * {@link StoredAccountAuthorities}). Los rechazos por rol de un {@code @PreAuthorize} no llegan
 * acá: los responde GlobalExceptionHandler.
 *
 * <ul>
 *   <li>Cuenta deshabilitada: <b>401</b>, la credencial dejó de servir. La SPA intenta renovar el
 *       token y, como Keycloak ya no se lo renueva a una cuenta deshabilitada, cierra la sesión.
 *   <li>Sin ficha: <b>403</b>, renovar el token no cambiaría nada.
 * </ul>
 */
final class AccountAccessDeniedHandler implements AccessDeniedHandler {

  private static final String DISABLED_MESSAGE = "Tu cuenta está deshabilitada";
  private static final String NO_RECORD_MESSAGE =
      "Tu cuenta de acceso no corresponde a ningún usuario de PRISMA";

  private final AccessDeniedHandler fallback = new BearerTokenAccessDeniedHandler();

  @Override
  public void handle(
      HttpServletRequest request, HttpServletResponse response, AccessDeniedException denied)
      throws IOException, ServletException {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    if (!(authentication instanceof JwtAuthenticationToken)
        || has(authentication, StoredAccountAuthorities.ACTIVE_ACCOUNT)) {
      fallback.handle(request, response, denied);
    } else if (has(authentication, StoredAccountAuthorities.DISABLED_ACCOUNT)) {
      response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer error=\"invalid_token\"");
      write(response, HttpServletResponse.SC_UNAUTHORIZED, "ACCOUNT_DISABLED", DISABLED_MESSAGE);
    } else {
      write(response, HttpServletResponse.SC_FORBIDDEN, "ACCESS_DENIED", NO_RECORD_MESSAGE);
    }
  }

  private static boolean has(Authentication authentication, String authority) {
    return authentication.getAuthorities().stream()
        .anyMatch(a -> authority.equals(a.getAuthority()));
  }

  // Los textos son constantes sin comillas ni barras: no necesitan escaparse.
  private static void write(HttpServletResponse response, int status, String code, String message)
      throws IOException {
    response.setStatus(status);
    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
    response.setCharacterEncoding(StandardCharsets.UTF_8.name());
    response
        .getWriter()
        .write("{\"message\":\"" + message + "\",\"code\":\"" + code + "\",\"details\":null}");
  }
}
