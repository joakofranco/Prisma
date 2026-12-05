package uy.edu.prisma.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UrlPathHelper;
import uy.edu.prisma.application.AgreementService;
import uy.edu.prisma.web.dto.Dto.ApiErrorDto;

/**
 * Sin la aceptación de la versión vigente de los términos (RNF-PRV-03), una sesión solo puede leer
 * el texto, aceptarlo, y mantener o cerrar la sesión. Todo lo demás se rechaza con 403 y código
 * {@code AGREEMENT_REQUIRED}.
 *
 * <p>Deniega por defecto: un endpoint nuevo queda cubierto sin tocar nada. Alcanza a cualquier
 * sesión autenticada, sin importar el rol ni cómo se validó el token; una que no corresponda a
 * ninguna ficha de usuario no puede aceptar y queda bloqueada. Las peticiones sin autenticar no las
 * decide este filtro.
 *
 * <p>No es un bean a propósito: Spring Boot lo registraría además como filtro del contenedor.
 */
class AgreementGateFilter extends OncePerRequestFilter {

  static final String CODE = "AGREEMENT_REQUIRED";
  static final String MESSAGE =
      "Tenés que aceptar los términos de uso y la política de privacidad vigentes para usar PRISMA";

  /** Excepciones para una sesión sin aceptación: método y ruta exactos. */
  static final Set<String> ALLOWED =
      Set.of(
          // El texto, el estado propio y la aceptación.
          "GET /api/agreement",
          "GET /api/agreement/status",
          "POST /api/agreement/acceptance",
          // Versión y entorno.
          "GET /api/version",
          // Sesión: configuración del cierre por inactividad y registro de ingreso y cierre.
          "GET /api/settings/session",
          "POST /api/account/session-event");

  private final AgreementService agreement;
  private final ObjectMapper objectMapper;

  AgreementGateFilter(AgreementService agreement, ObjectMapper objectMapper) {
    this.agreement = agreement;
    this.objectMapper = objectMapper;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    if (authentication == null
        || !authentication.isAuthenticated()
        || authentication instanceof AnonymousAuthenticationToken
        || isExempt(request)
        || agreement.hasAccepted(email(authentication))) {
      chain.doFilter(request, response);
      return;
    }
    response.setStatus(HttpStatus.FORBIDDEN.value());
    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
    response.setCharacterEncoding(StandardCharsets.UTF_8.name());
    objectMapper.writeValue(response.getOutputStream(), new ApiErrorDto(MESSAGE, CODE, null));
  }

  private static boolean isExempt(HttpServletRequest request) {
    String path = UrlPathHelper.defaultInstance.getPathWithinApplication(request);
    return ALLOWED.contains(request.getMethod() + " " + path) || isPublicInfrastructure(path);
  }

  // Lo que SecurityConfig ya deja abierto sin token (salud, métricas y documentación de la API):
  // mandar un token no puede dar menos que no mandarlo.
  private static boolean isPublicInfrastructure(String path) {
    return path.equals("/actuator")
        || path.startsWith("/actuator/")
        || path.equals("/api/v1/docs")
        || path.startsWith("/api/v1/docs/")
        || path.equals("/swagger-ui.html")
        || path.startsWith("/swagger-ui/");
  }

  // La misma identidad que usa CurrentUserService: el claim "email" del JWT.
  private static String email(Authentication authentication) {
    return authentication.getPrincipal() instanceof Jwt jwt ? jwt.getClaimAsString("email") : null;
  }
}
