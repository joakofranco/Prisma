package uy.edu.prisma.config;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import uy.edu.prisma.application.CurrentUserService;
import uy.edu.prisma.domain.entity.User;
import uy.edu.prisma.domain.entity.UserRole;

/**
 * Los permisos de un token: lo que dice el token contrastado con la ficha de {@code prisma.users}
 * (la resuelve {@link CurrentUserService#userFor}). El token sigue siendo válido hasta que vence
 * aunque la ficha haya cambiado, así que:
 *
 * <ul>
 *   <li>con la ficha habilitada, {@link #ACTIVE_ACCOUNT} más un {@code ROLE_*} por cada rol que
 *       está <b>a la vez</b> en {@code realm_access.roles} y guardado en la ficha;
 *   <li>con la ficha deshabilitada, solo {@link #DISABLED_ACCOUNT};
 *   <li>sin ficha (eliminada, o una cuenta de Keycloak que PRISMA no conoce), nada.
 * </ul>
 *
 * <p>{@link SecurityConfig} exige {@link #ACTIVE_ACCOUNT} en todo lo que no es público. Se consulta
 * en cada petición: no hay caché entre peticiones.
 */
final class StoredAccountAuthorities implements Converter<Jwt, Collection<GrantedAuthority>> {

  // Sin el prefijo ROLE_: ningún nombre de rol que venga en un token puede producir estas dos.
  static final String ACTIVE_ACCOUNT = "PRISMA_ACCOUNT_ACTIVE";
  static final String DISABLED_ACCOUNT = "PRISMA_ACCOUNT_DISABLED";

  private final CurrentUserService currentUser;

  StoredAccountAuthorities(CurrentUserService currentUser) {
    this.currentUser = currentUser;
  }

  @Override
  public Collection<GrantedAuthority> convert(Jwt jwt) {
    Optional<User> record = currentUser.userFor(jwt);
    if (record.isEmpty()) {
      return List.of();
    }
    User user = record.get();
    if (!Boolean.TRUE.equals(user.getEnabled())) {
      return List.of(new SimpleGrantedAuthority(DISABLED_ACCOUNT));
    }
    Set<String> stored = user.getRoles().stream().map(UserRole::name).collect(Collectors.toSet());
    List<GrantedAuthority> authorities = new ArrayList<>();
    authorities.add(new SimpleGrantedAuthority(ACTIVE_ACCOUNT));
    tokenRoles(jwt).stream()
        .filter(stored::contains)
        .distinct()
        .forEach(role -> authorities.add(new SimpleGrantedAuthority("ROLE_" + role)));
    return authorities;
  }

  private static List<String> tokenRoles(Jwt jwt) {
    List<String> roles = new ArrayList<>();
    Map<String, Object> realmAccess = jwt.getClaimAsMap("realm_access");
    if (realmAccess != null && realmAccess.get("roles") instanceof Iterable<?> iterable) {
      for (Object role : iterable) {
        if (role != null) {
          roles.add(role.toString());
        }
      }
    }
    return roles;
  }
}
