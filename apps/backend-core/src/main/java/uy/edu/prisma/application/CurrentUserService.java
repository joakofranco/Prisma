package uy.edu.prisma.application;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import uy.edu.prisma.domain.entity.Organization;
import uy.edu.prisma.domain.entity.User;
import uy.edu.prisma.domain.entity.UserRole;
import uy.edu.prisma.domain.repository.UserRepository;

/** Resuelve el usuario de base de datos asociado al JWT autenticado. */
@Service
public class CurrentUserService {

  private static final Logger log = LoggerFactory.getLogger(CurrentUserService.class);

  private final UserRepository userRepository;

  public CurrentUserService(UserRepository userRepository) {
    this.userRepository = userRepository;
  }

  public Optional<User> currentUser() {
    return currentJwt().flatMap(this::userFor);
  }

  /**
   * La ficha de {@code prisma.users} que corresponde a un token. Es el único lugar donde se decide
   * a quién pertenece una sesión: todo lo que necesite saberlo tiene que pasar por acá.
   *
   * <p>Manda la cuenta de Keycloak (claim {@code sub}): si hay una ficha vinculada a ella, es esa,
   * diga lo que diga el correo del token. El correo solo sirve para llegar a una ficha que todavía
   * no está vinculada (la cuenta semilla antes de su primer ingreso, o altas anteriores al
   * vínculo), y únicamente si el token lo trae verificado ({@code email_verified}) y la ficha está
   * habilitada. Una ficha vinculada a otra cuenta no se alcanza nunca por el correo.
   *
   * <p>No modifica nada: el vínculo se guarda en AccountService.
   */
  public Optional<User> userFor(Jwt jwt) {
    Optional<UUID> subject = keycloakSubject(jwt);
    if (subject.isPresent()) {
      List<User> linked = userRepository.findByKeycloakId(subject.get());
      if (linked.size() > 1) {
        // Datos inconsistentes: elegir una sería adivinar quién es.
        log.error(
            "La cuenta de Keycloak {} está vinculada a {} fichas de usuario: no se resuelve"
                + " ninguna (ver docs/operacion/RUNBOOK.md)",
            subject.get(),
            linked.size());
        return Optional.empty();
      }
      if (!linked.isEmpty()) {
        return Optional.of(linked.get(0));
      }
    }
    return unlinkedRecordFor(jwt);
  }

  private Optional<User> unlinkedRecordFor(Jwt jwt) {
    String email = jwt.getClaimAsString("email");
    if (email == null || email.isBlank() || !Boolean.TRUE.equals(jwt.getClaim("email_verified"))) {
      return Optional.empty();
    }
    return userRepository
        .findByEmail(email)
        .filter(u -> u.getKeycloakId() == null && Boolean.TRUE.equals(u.getEnabled()));
  }

  /**
   * Id de la cuenta de Keycloak del JWT autenticado (claim {@code sub}), si es un UUID válido.
   * Sirve para vincular una fila de {@code prisma.users} con su cuenta de Keycloak cuando todavía
   * no lo está (ver AccountService.linkKeycloakAccountIfMissing).
   */
  public Optional<UUID> currentKeycloakSubject() {
    return currentJwt().flatMap(CurrentUserService::keycloakSubject);
  }

  private static Optional<Jwt> currentJwt() {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    if (authentication != null
        && authentication.isAuthenticated()
        && authentication.getPrincipal() instanceof Jwt jwt) {
      return Optional.of(jwt);
    }
    return Optional.empty();
  }

  private static Optional<UUID> keycloakSubject(Jwt jwt) {
    String subject = jwt.getSubject();
    if (subject == null) {
      return Optional.empty();
    }
    try {
      return Optional.of(UUID.fromString(subject));
    } catch (IllegalArgumentException e) {
      return Optional.empty();
    }
  }

  /** Id del usuario actual o {@code null} si no es trazable. */
  public UUID currentUserId() {
    return currentUser().map(User::getId).orElse(null);
  }

  /**
   * PRISMA_ADMIN es el único rol verdaderamente global (no atado a organizacion alguna): administra
   * a traves de todos los tenants sin restriccion. AUDITOR NO es global -- ver {@link
   * #isAuditor()}: esta acotado a las organizaciones que se le asignaron explicitamente al
   * crearlo/editarlo (antes sí lo era, lo que dejaba a cualquier auditor auditar evaluaciones de
   * cualquier organizacion). El resto de los roles (ORG_RESPONSIBLE, INTERNAL_EVALUATOR, VIEWER)
   * estan acotados a la organizacion (tenant) del usuario.
   */
  public boolean isGlobalRole() {
    return isPrismaAdmin();
  }

  public boolean isPrismaAdmin() {
    return currentUser().map(u -> u.getRoles().contains(UserRole.PRISMA_ADMIN)).orElse(false);
  }

  public boolean isAuditor() {
    return currentUser().map(u -> u.getRoles().contains(UserRole.AUDITOR)).orElse(false);
  }

  public boolean hasRole(UserRole role) {
    return currentUser().map(u -> u.getRoles().contains(role)).orElse(false);
  }

  /** Si el usuario actual no puede auditar la organización (ver {@link User#hasAuditConflict}). */
  public boolean hasAuditConflict(Organization organization) {
    return currentUser().map(u -> u.hasAuditConflict(organization)).orElse(false);
  }

  /**
   * Para las acciones propias del auditor: 403 si el usuario actual es además responsable de la
   * organización.
   */
  public void assertNoAuditConflict(Organization organization) {
    if (hasAuditConflict(organization)) {
      throw new AccessDeniedException(
          "No podés auditar una organización de la que sos responsable");
    }
  }

  /**
   * Id de la organizacion del usuario actual SI tiene exactamente una (ORG_RESPONSIBLE, VIEWER,
   * evaluador de una sola organizacion); {@code null} si no tiene ninguna o tiene varias
   * (PRISMA_ADMIN, evaluador general, auditor de varias).
   */
  public UUID currentTenantId() {
    return currentUser().map(User::singleOrganizationId).orElse(null);
  }

  /** Ids de las organizaciones a las que el usuario actual accede (vacio si no tiene ninguna). */
  public Set<UUID> organizationIds() {
    return currentUser().map(User::organizationIds).orElse(Set.of());
  }

  /**
   * Evaluador "general": INTERNAL_EVALUATOR sin ninguna organizacion asignada. Accede a TODAS las
   * organizaciones (no a la administracion de usuarios, que sigue siendo de PRISMA_ADMIN /
   * ORG_RESPONSIBLE).
   */
  public boolean isGeneralEvaluator() {
    return currentUser()
        .map(
            u ->
                u.getRoles().contains(UserRole.INTERNAL_EVALUATOR)
                    && u.getOrganizations().isEmpty())
        .orElse(false);
  }

  /** PRISMA_ADMIN y el evaluador general acceden a todas las organizaciones, sin restriccion. */
  public boolean hasAllOrganizationsAccess() {
    return isPrismaAdmin() || isGeneralEvaluator();
  }

  /**
   * Verifica que el usuario actual pueda operar sobre datos de la organizacion dada. PRISMA_ADMIN y
   * el evaluador general siempre pasan; el resto solo si esa organizacion esta entre las suyas.
   * Lanza 403 en caso contrario, para no filtrar evaluaciones, evidencias, observaciones de
   * auditoria, planes de mejora ni reportes entre organizaciones distintas (aislamiento
   * multi-tenant, ver docs/proyecto/Proyecto.md).
   */
  public void assertOrganizationAccess(UUID organizationId) {
    if (hasAllOrganizationsAccess()) {
      return;
    }
    if (organizationId == null || !organizationIds().contains(organizationId)) {
      throw new AccessDeniedException("No tiene acceso a los datos de esta organizacion");
    }
  }
}
