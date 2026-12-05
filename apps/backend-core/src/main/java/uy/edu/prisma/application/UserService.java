package uy.edu.prisma.application;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import uy.edu.prisma.config.PasswordHasher;
import uy.edu.prisma.domain.PasswordPolicy;
import uy.edu.prisma.domain.entity.*;
import uy.edu.prisma.domain.exception.ConflictException;
import uy.edu.prisma.domain.exception.InvalidRequestException;
import uy.edu.prisma.domain.exception.ResourceNotFoundException;
import uy.edu.prisma.domain.repository.*;
import uy.edu.prisma.infrastructure.KeycloakAdminClient;
import uy.edu.prisma.infrastructure.KeycloakAdminClient.EmailDeliveryException;
import uy.edu.prisma.web.dto.Dto.CreateUserDto;
import uy.edu.prisma.web.dto.Dto.InviteUserDto;
import uy.edu.prisma.web.dto.Dto.PaginatedDto;
import uy.edu.prisma.web.dto.Dto.UserDto;

@Service
@Transactional
public class UserService {

  private final UserRepository userRepo;
  private final OrganizationRepository orgRepo;
  private final PasswordHasher passwordHasher;
  private final AuditLogService auditLog;
  private final KeycloakAdminClient keycloakAdmin;
  private final CurrentUserService currentUser;
  private final EmailSettingsService emailSettings;
  private final String invitationClientId;
  private final String invitationRedirectUri;

  /**
   * Vigencia del enlace de invitación: 72 horas. El correo muestra este valor (ver
   * infra/keycloak/themes/prisma/email/html/executeActions.ftl, que lo recibe de Keycloak).
   */
  static final int INVITATION_LIFESPAN_SECONDS = 72 * 60 * 60;

  /** Lo que el invitado hace desde el enlace: verificar su email y crear su contraseña. */
  static final List<String> INVITATION_ACTIONS = List.of("VERIFY_EMAIL", "UPDATE_PASSWORD");

  public UserService(
      UserRepository userRepo,
      OrganizationRepository orgRepo,
      PasswordHasher passwordHasher,
      AuditLogService auditLog,
      KeycloakAdminClient keycloakAdmin,
      CurrentUserService currentUser,
      EmailSettingsService emailSettings,
      @Value("${prisma.invitations.client-id:prisma-frontend}") String invitationClientId,
      @Value("${prisma.invitations.redirect-uri:http://localhost:8080}")
          String invitationRedirectUri) {
    this.userRepo = userRepo;
    this.orgRepo = orgRepo;
    this.passwordHasher = passwordHasher;
    this.auditLog = auditLog;
    this.keycloakAdmin = keycloakAdmin;
    this.currentUser = currentUser;
    this.emailSettings = emailSettings;
    this.invitationClientId = invitationClientId;
    this.invitationRedirectUri = invitationRedirectUri;
  }

  // Aislamiento multi-tenant, mismo criterio que OrganizationService.list: PRISMA_ADMIN ve todos
  // los usuarios; AUDITOR ve los de las organizaciones que audita; el resto solo los de su propia
  // organización. Antes devolvía TODOS los usuarios de la plataforma sin importar el rol --
  // cualquier usuario autenticado podía enumerar emails, roles y organizaciones ajenas.
  @Transactional(readOnly = true)
  public PaginatedDto<UserDto> list(String search, int page, int pageSize) {
    PageRequest pageable = PageRequest.of(page, pageSize, Sort.by("createdAt").descending());
    // PRI-368: sin tildes, mayúsculas ni puntos; busca email, nombre completo y organización.
    String pattern = SearchText.pattern(search);
    Page<User> result;
    if (currentUser.isPrismaAdmin()) {
      result = userRepo.search(pattern, pageable);
    } else {
      Set<UUID> allowedOrgIds = currentUser.organizationIds();
      result =
          allowedOrgIds.isEmpty()
              ? Page.empty(pageable)
              : userRepo.searchByOrganizationIdIn(allowedOrgIds, pattern, pageable);
    }
    List<User> users = result.getContent();
    Map<UUID, LockState> locks = lockStates(users);
    UUID actorId = currentUser.currentUserId();
    return new PaginatedDto<>(
        users.stream().map(u -> toDto(u, locks.get(u.getId()), actorId)).toList(),
        result.getTotalElements(),
        page,
        pageSize);
  }

  @Transactional(readOnly = true)
  public UserDto getById(UUID id) {
    User user =
        userRepo.findById(id).orElseThrow(() -> new ResourceNotFoundException("Usuario", id));
    assertUserAccess(user);
    return toDto(user, lockStates(List.of(user)).get(user.getId()), currentUser.currentUserId());
  }

  private static final Logger log = LoggerFactory.getLogger(UserService.class);

  // Cuánto se espera, como máximo, a Keycloak para saber si una cuenta está bloqueada: la lista de
  // usuarios no puede quedar colgada porque Keycloak tarde o no responda.
  private static final long LOCK_LOOKUP_TIMEOUT_MS = 2000;
  private static final ExecutorService LOCK_LOOKUPS = Executors.newVirtualThreadPerTaskExecutor();

  /** Bloqueo de una cuenta por intentos fallidos (null = no se sabe). */
  private record LockState(Boolean locked, OffsetDateTime until) {
    static final LockState UNKNOWN = new LockState(null, null);
  }

  /**
   * Estado de bloqueo (RF-AUTH-08) de cada usuario que ya tiene cuenta en Keycloak, para que la
   * pantalla de usuarios muestre el estado real y no solo «puede iniciar sesión». Keycloak no tiene
   * una consulta en lote: se hace una por usuario, en paralelo y con tope de espera. Si una falla o
   * tarda de más, ese usuario queda con el estado desconocido (la lista igual se devuelve).
   */
  private Map<UUID, LockState> lockStates(List<User> users) {
    Map<UUID, CompletableFuture<LockState>> lookups = new HashMap<>();
    for (User u : users) {
      UUID keycloakId = u.getKeycloakId();
      if (keycloakId == null) {
        continue;
      }
      lookups.put(
          u.getId(),
          CompletableFuture.supplyAsync(() -> lockStateOf(keycloakId), LOCK_LOOKUPS)
              .completeOnTimeout(LockState.UNKNOWN, LOCK_LOOKUP_TIMEOUT_MS, TimeUnit.MILLISECONDS));
    }
    Map<UUID, LockState> states = new HashMap<>();
    lookups.forEach((id, future) -> states.put(id, future.join()));
    return states;
  }

  private LockState lockStateOf(UUID keycloakId) {
    try {
      var status = keycloakAdmin.loginFailureStatus(keycloakId);
      if (!status.disabled()) {
        return new LockState(false, null);
      }
      OffsetDateTime until =
          status.failedLoginNotBefore() > 0
              ? OffsetDateTime.ofInstant(
                  Instant.ofEpochSecond(status.failedLoginNotBefore()), ZoneOffset.UTC)
              : null;
      return new LockState(true, until);
    } catch (RuntimeException e) {
      log.warn("No se pudo consultar el bloqueo de la cuenta {}: {}", keycloakId, e.getMessage());
      return LockState.UNKNOWN;
    }
  }

  // Un usuario siempre puede ver su propia ficha (p.ej. "Mi Cuenta"); fuera de eso, mismo criterio
  // que CurrentUserService.assertOrganizationAccess pero contra la organización del usuario
  // consultado en vez de una organización pasada como parámetro.
  private void assertUserAccess(User target) {
    if (currentUser.isPrismaAdmin()) {
      return;
    }
    UUID myId = currentUser.currentUserId();
    if (myId != null && myId.equals(target.getId())) {
      return;
    }
    // Alcanza con que compartan alguna organización.
    Set<UUID> mine = currentUser.organizationIds();
    if (target.organizationIds().stream().noneMatch(mine::contains)) {
      throw new org.springframework.security.access.AccessDeniedException(
          "No tiene acceso a los datos de este usuario");
    }
  }

  // La cadena de seguridad ya concede solo los roles guardados de una cuenta habilitada (ver
  // StoredAccountAuthorities). Toda escritura sobre usuarios lo vuelve a exigir acá, sobre lo
  // guardado en prisma.users: que quien la pide siga habilitado y sea PRISMA_ADMIN, o
  // ORG_RESPONSIBLE con organización. Va antes de leer o tocar nada: si no, un responsable
  // degradado
  // podría devolverse el rol. El alcance de cada rol lo acotan después las reglas de cada
  // operación.
  private void assertActorMayManageUsers() {
    boolean allowed =
        enabledActor()
            .map(
                actor ->
                    actor.getRoles().contains(UserRole.PRISMA_ADMIN)
                        || (actor.getRoles().contains(UserRole.ORG_RESPONSIBLE)
                            && !actor.getOrganizations().isEmpty()))
            .orElse(false);
    if (!allowed) {
      throw new org.springframework.security.access.AccessDeniedException(
          "Tu cuenta ya no tiene permiso para gestionar usuarios");
    }
  }

  /** Lo mismo, para las operaciones reservadas al administrador de la plataforma. */
  private void assertActorIsStoredPlatformAdmin() {
    if (!enabledActor().map(a -> a.getRoles().contains(UserRole.PRISMA_ADMIN)).orElse(false)) {
      throw new org.springframework.security.access.AccessDeniedException(
          "Solo un administrador de la plataforma habilitado puede hacer esta operación");
    }
  }

  /** La ficha de quien pide, si existe y está habilitada. */
  private Optional<User> enabledActor() {
    return currentUser.currentUser().filter(actor -> Boolean.TRUE.equals(actor.getEnabled()));
  }

  // Para MODIFICAR o borrar a otro usuario (no solo verlo) un ORG_RESPONSIBLE necesita que TODAS
  // las
  // organizaciones del objetivo sean suyas: si no, podría pisar o eliminar a alguien que también
  // trabaja en otra organización (p.ej. un evaluador de varias). Esos los gestiona PRISMA_ADMIN.
  private void assertCanManage(User target) {
    assertNotPlatformAdmin(target);
    Set<UUID> theirs = target.organizationIds();
    if (theirs.isEmpty() || !currentUser.organizationIds().containsAll(theirs)) {
      throw new org.springframework.security.access.AccessDeniedException(
          "No tiene acceso a los datos de esta organización");
    }
  }

  // Quien no es PRISMA_ADMIN no puede modificar la cuenta de uno, aunque sea de su organización:
  // cambiarle la contraseña o el correo sería quedarse con la plataforma. Se decide por los roles
  // guardados en prisma.users (fuente de verdad de autorización), nunca por los que manda el
  // pedido.
  private void assertNotPlatformAdmin(User target) {
    if (target.getRoles().contains(UserRole.PRISMA_ADMIN)) {
      throw new org.springframework.security.access.AccessDeniedException(
          "Solo un administrador de la plataforma puede modificar la cuenta de otro");
    }
  }

  public UserDto create(CreateUserDto dto) {
    assertActorMayManageUsers();
    if (userRepo.existsByEmail(dto.email())) {
      throw new ConflictException("Ya existe un usuario con ese email: " + dto.email());
    }
    if (dto.password() == null || dto.password().isBlank()) {
      // Sin contraseña no hay forma de provisionar la cuenta en Keycloak, y sin cuenta en
      // Keycloak el usuario nunca va a poder loguearse -- exactamente el bug que esto corrige.
      throw new InvalidRequestException(
          "La contraseña es obligatoria: sin ella el usuario no puede iniciar sesión");
    }
    assertPasswordIsNotEmail(dto.password(), dto.email());
    // Un ORG_RESPONSIBLE (administrador de su propia organización) también puede dar de alta
    // usuarios desde acá, pero solo dentro de SU organización: se fuerza la propia y se rechaza
    // cualquier otra que venga en el DTO -- nunca se confía en el cliente para un campo con
    // implicancias de privilegio. Por lo mismo no puede crear un evaluador "general" (sin
    // organizaciones): ese alcance global lo asigna solo PRISMA_ADMIN, que puede elegir cualquier
    // conjunto de organizaciones (o ninguna, p.ej. para otro PRISMA_ADMIN).
    Set<UUID> organizationIds;
    if (currentUser.isPrismaAdmin()) {
      organizationIds = dto.organizationIds() == null ? Set.of() : dto.organizationIds();
    } else {
      UUID myOrganizationId = currentUser.currentTenantId();
      currentUser.assertOrganizationAccess(myOrganizationId);
      assertRolesAssignableByOrgAdmin(dto.roles());
      assertAuditorRoleUnchanged(Set.of(), dto.roles());
      assertOrganizationsWithinOwn(dto.organizationIds(), myOrganizationId);
      organizationIds = Set.of(myOrganizationId);
    }
    assertResponsibleAuditorNotIntroduced(Set.of(), parseRoles(dto.roles()));
    User user =
        User.builder()
            .email(dto.email())
            .firstName(dto.firstName())
            .lastName(dto.lastName())
            .enabled(dto.enabled() == null || dto.enabled())
            .roles(parseRoles(dto.roles()))
            .organizations(resolveOrganizations(organizationIds))
            .build();
    user.setPasswordHash(passwordHasher.hash(dto.password()));
    assertOrganizationsActive(user.getOrganizations());
    validateOrganizationsForRoles(user);
    assertRoleSegregation(user.getRoles());

    User saved = userRepo.save(user);
    // Se provisiona en Keycloak DESPUÉS del insert local: si esto lanza, la anotación
    // @Transactional de la clase hace rollback del insert también -- nunca debe quedar una fila
    // en prisma.users sin la cuenta de Keycloak que le permite loguearse. `saved` ya es la
    // instancia administrada por esta transacción: alcanza con mutarla (sin volver a llamar a
    // save(), ver el mismo problema ya resuelto en EvidenceService) para que el dirty-checking
    // de JPA persista el keycloakId al hacer commit.
    UUID keycloakId =
        keycloakAdmin.createUser(
            dto.email(),
            dto.firstName(),
            dto.lastName(),
            dto.password(),
            toRoleNames(saved.getRoles()));
    saved.setKeycloakId(keycloakId);
    // createUser() en Keycloak siempre nace habilitado (no tiene forma de pedirlo deshabilitado
    // de entrada) -- si se pidió dado de alta ya deshabilitado (caso raro, pero posible desde el
    // checkbox del formulario), un segundo llamado lo sincroniza antes de devolver la respuesta.
    if (Boolean.FALSE.equals(dto.enabled())) {
      keycloakAdmin.updateProfile(keycloakId, dto.email(), dto.firstName(), dto.lastName(), false);
    }

    UserDto result = toDto(saved);
    auditLog.record("CREATE", "user:" + result.id(), "{\"email\":\"" + result.email() + "\"}");
    return result;
  }

  /**
   * RF-USR-05 (PRI-240): invita a un evaluador interno por correo. A diferencia de {@link #create},
   * nadie le fija una contraseña: la cuenta nace sin ella en Keycloak y la persona la crea desde el
   * enlace del correo, que también le verifica el email.
   *
   * <p>El rol es siempre INTERNAL_EVALUATOR. Un ORG_RESPONSIBLE solo invita a su propia
   * organización; PRISMA_ADMIN elige una. Sin servidor de correo configurado no se invita (no
   * llegaría nada). Si Keycloak no logra enviar el correo se deshace todo: la cuenta de Keycloak se
   * borra y la excepción hace rollback de la fila local.
   */
  public UserDto invite(InviteUserDto dto) {
    assertActorMayManageUsers();
    if (userRepo.existsByEmail(dto.email())) {
      throw new ConflictException("Ya existe un usuario con ese email: " + dto.email());
    }
    UUID organizationId;
    if (currentUser.isPrismaAdmin()) {
      if (dto.organizationId() == null) {
        throw new InvalidRequestException("Elegí la organización a la que se invita");
      }
      organizationId = dto.organizationId();
    } else {
      organizationId = currentUser.currentTenantId();
      currentUser.assertOrganizationAccess(organizationId);
      assertOrganizationsWithinOwn(
          dto.organizationId() == null ? null : Set.of(dto.organizationId()), organizationId);
    }
    Set<Organization> organizations = resolveOrganizations(Set.of(organizationId));
    if (organizations.isEmpty()) {
      throw new ResourceNotFoundException("Organización", organizationId);
    }
    assertOrganizationsActive(organizations);
    assertEmailConfigured();

    User user =
        User.builder()
            .email(dto.email())
            .firstName(dto.firstName())
            .lastName(dto.lastName())
            .enabled(true)
            .roles(new HashSet<>(Set.of(UserRole.INTERNAL_EVALUATOR)))
            .organizations(organizations)
            .invitedAt(OffsetDateTime.now())
            .build();
    User saved = userRepo.save(user);
    // Mismo orden que create(): primero la fila local y después Keycloak, para que un fallo de
    // Keycloak haga rollback del insert.
    UUID keycloakId =
        keycloakAdmin.createInvitedUser(
            dto.email(), dto.firstName(), dto.lastName(), toRoleNames(saved.getRoles()));
    saved.setKeycloakId(keycloakId);
    try {
      sendInvitationEmail(keycloakId);
    } catch (ConflictException e) {
      // Sin el correo la persona no tiene cómo crear su contraseña: no se deja una cuenta que nunca
      // podría usar. El rollback deshace la fila local; la de Keycloak se borra a mano.
      keycloakAdmin.deleteUser(keycloakId);
      throw e;
    }

    UserDto result = toDto(saved);
    auditLog.record(
        "INVITE_USER",
        "user:" + result.id(),
        "{\"email\":\"" + result.email() + "\",\"organizationId\":\"" + organizationId + "\"}");
    return result;
  }

  /**
   * Reenvía la invitación de un usuario que todavía no ingresó (el enlace anterior pudo vencer o
   * perderse). Mismo alcance que editarlo: un ORG_RESPONSIBLE solo reenvía las de su organización.
   */
  public UserDto resendInvitation(UUID id) {
    assertActorMayManageUsers();
    User user =
        userRepo.findById(id).orElseThrow(() -> new ResourceNotFoundException("Usuario", id));
    if (!currentUser.isPrismaAdmin()) {
      assertCanManage(user);
    }
    if (!user.isInvitationPending()) {
      throw new ConflictException(
          "Este usuario no tiene una invitación pendiente: ya ingresó o se dio de alta con"
              + " contraseña temporal");
    }
    if (!Boolean.TRUE.equals(user.getEnabled())) {
      throw new InvalidRequestException(
          "El usuario está deshabilitado: habilitalo antes de reenviar la invitación");
    }
    if (user.getKeycloakId() == null) {
      throw new InvalidRequestException(
          "El usuario no tiene una cuenta de acceso: no se puede reenviar la invitación");
    }
    assertEmailConfigured();
    sendInvitationEmail(user.getKeycloakId());
    user.setInvitedAt(OffsetDateTime.now());
    auditLog.record("RESEND_INVITATION", "user:" + id, "{\"email\":\"" + user.getEmail() + "\"}");
    return toDto(user);
  }

  /** Si hay servidor de correo configurado: sin él no se puede invitar. */
  @Transactional(readOnly = true)
  public boolean canSendInvitations() {
    return emailSettings.get().configured();
  }

  private void assertEmailConfigured() {
    if (!canSendInvitations()) {
      throw new ConflictException(
          "PRISMA todavía no tiene un servidor de correo configurado: no se puede enviar la"
              + " invitación. Configuralo en Configuración › Correo electrónico, o creá el usuario"
              + " con contraseña temporal desde «Nuevo Usuario».");
    }
  }

  private void sendInvitationEmail(UUID keycloakId) {
    try {
      keycloakAdmin.sendExecuteActionsEmail(
          keycloakId,
          INVITATION_ACTIONS,
          INVITATION_LIFESPAN_SECONDS,
          invitationClientId,
          invitationRedirectUri);
    } catch (EmailDeliveryException e) {
      throw new ConflictException(
          "No se pudo enviar el correo de invitación. Revisá la configuración de correo en"
              + " Configuración › Correo electrónico y volvé a intentarlo.");
    }
  }

  public UserDto update(UUID id, CreateUserDto dto) {
    assertActorMayManageUsers();
    User user =
        userRepo.findById(id).orElseThrow(() -> new ResourceNotFoundException("Usuario", id));
    // Quién pide y con qué alcance se resuelve antes de modificar nada: a una ficha sin vincular se
    // la reconoce por el correo del token, así que si cambia el propio, después de aplicarlo ya no
    // se
    // la encontraría.
    UUID actorId = currentUser.currentUserId();
    boolean byPlatformAdmin = currentUser.isPrismaAdmin();
    // Mismo criterio que delete(): deshabilitarse a uno mismo deja fuera del sistema en el acto,
    // sin nadie que pueda revertirlo desde la app (ni siquiera volviendo a loguearse); y
    // deshabilitar al administrador global sembrado podría dejar la plataforma sin ningún
    // PRISMA_ADMIN utilizable si era el único habilitado.
    if (Boolean.FALSE.equals(dto.enabled())) {
      if (id.equals(actorId)) {
        throw new InvalidRequestException("No podés deshabilitar tu propia cuenta");
      }
      if (SYSTEM_ADMIN_ID.equals(id)) {
        throw new InvalidRequestException(
            "No se puede deshabilitar al administrador global del sistema");
      }
    }
    if (SYSTEM_ADMIN_ID.equals(id)) {
      assertSystemAccountUpdateAllowed(user, dto, actorId);
    }
    // Mismo criterio que create(): un ORG_RESPONSIBLE solo puede editar usuarios cuyas
    // organizaciones sean todas suyas, no puede reubicarlos en otra, y no puede otorgar (ni quitar
    // de sí mismo, aunque no debería tenerlo) el rol global PRISMA_ADMIN.
    if (!byPlatformAdmin) {
      assertCanManage(user);
      assertRolesAssignableByOrgAdmin(dto.roles());
      assertEvaluatorRoleNotSelfGranted(user, dto.roles(), actorId);
      assertAuditorRoleUnchanged(user.getRoles(), dto.roles());
      assertAuditorCredentialsUnchanged(user, dto);
      assertAuditorEnabledUnchanged(user, dto);
      assertOrganizationsWithinOwn(dto.organizationIds(), currentUser.currentTenantId());
    }
    assertResponsibleAuditorNotIntroduced(user.getRoles(), parseRoles(dto.roles()));
    // El email también es el username en Keycloak (ver KeycloakAdminClient.createUser): antes
    // acá nunca se aplicaba dto.email() al usuario, así que el campo Email del panel de edición
    // era puramente cosmético -- el PUT devolvía 200 pero el email nunca cambiaba ni en Postgres
    // ni en Keycloak (keycloakAdmin.updateProfile() más abajo terminaba reenviando el email
    // VIEJO, porque user.getEmail() todavía no se había tocado).
    if (dto.email() != null && !dto.email().equalsIgnoreCase(user.getEmail())) {
      if (userRepo.existsByEmail(dto.email())) {
        throw new ConflictException("Ya existe un usuario con ese email: " + dto.email());
      }
      user.setEmail(dto.email());
    }
    user.setFirstName(dto.firstName());
    user.setLastName(dto.lastName());
    if (dto.enabled() != null) {
      user.setEnabled(dto.enabled());
    }
    if (dto.roles() != null) {
      user.setRoles(parseRoles(dto.roles()));
    }
    // Solo PRISMA_ADMIN cambia las organizaciones de un usuario (un ORG_RESPONSIBLE no puede
    // moverlo ni quitarle las que tiene en otras organizaciones). null = sin cambios; un set vacío
    // = quitarle todas ("sin organización").
    if (byPlatformAdmin && dto.organizationIds() != null) {
      Set<Organization> requested = resolveOrganizations(dto.organizationIds());
      // Las que el usuario YA tenía no se vuelven a chequear (puede seguir en una organización que
      // después quedó inactiva); solo se rechaza SUMARLE una inactiva.
      Set<UUID> alreadyThere = user.organizationIds();
      assertOrganizationsActive(
          requested.stream().filter(o -> !alreadyThere.contains(o.getId())).toList());
      user.setOrganizations(requested);
    }
    validateOrganizationsForRoles(user);
    assertRoleSegregation(user.getRoles());
    boolean passwordProvided = dto.password() != null && !dto.password().isBlank();
    if (passwordProvided) {
      // Contra el email que va a quedar, no el que tenía.
      assertPasswordIsNotEmail(dto.password(), user.getEmail());
      user.setPasswordHash(passwordHasher.hash(dto.password()));
    }

    if (user.getKeycloakId() != null) {
      if (passwordProvided) {
        // Va antes que el perfil y los roles: la contraseña es lo que Keycloak más puede rechazar
        // (política e historial) y el rollback local no deshace lo que ya se hubiera cambiado allá.
        //
        // Permanente, no resetPassword() (que deja temporary=true): esto es un admin
        // restableciéndole la clave a un usuario YA activo desde el panel, no el alta inicial de
        // una cuenta nueva. Con temporary=true, Keycloak ignora la clave que el admin acaba de
        // fijar en el próximo login e igual lo obliga a elegir otra en una pantalla de Keycloak
        // aparte -- para quien prueba el restablecimiento (loguearse con la clave que el admin
        // fijó) esto se ve exactamente como "no funciona", porque esa clave nunca llega a ser la
        // que de verdad habilita el acceso.
        keycloakAdmin.setPermanentPassword(user.getKeycloakId(), dto.password());
      }
      keycloakAdmin.updateProfile(
          user.getKeycloakId(),
          user.getEmail(),
          user.getFirstName(),
          user.getLastName(),
          user.getEnabled());
      keycloakAdmin.assignRealmRoles(user.getKeycloakId(), toRoleNames(user.getRoles()));
      if (passwordProvided) {
        removeMfaIfAdminResetsPassword(user);
      }
    } else if (passwordProvided) {
      // Auto-sanación: usuarios creados antes de este fix (o cuya creación en Keycloak falló en
      // su momento) quedan con keycloakId null -- si el admin ahora les fija una contraseña acá,
      // se aprovecha para provisionarlos en Keycloak recién en este momento.
      UUID keycloakId =
          keycloakAdmin.createUser(
              user.getEmail(),
              user.getFirstName(),
              user.getLastName(),
              dto.password(),
              toRoleNames(user.getRoles()));
      user.setKeycloakId(keycloakId);
    }
    // Si no tiene keycloakId y no vino contraseña, no hay nada para provisionar todavía: el
    // usuario sigue sin poder loguearse hasta que se le fije una contraseña.

    // `user` ya es la instancia administrada de este findById(): no hace falta un save()
    // explícito, el dirty-checking de JPA persiste los cambios al hacer commit.
    UserDto result = toDto(user, null, actorId);
    auditLog.record("UPDATE", "user:" + id, null);
    return result;
  }

  /**
   * Reglas de la cuenta semilla: sus datos (incluida la contraseña) solo los edita ella misma, y ni
   * siquiera ella puede cambiar su correo o quitarse el rol de administrador de la plataforma. Con
   * eso siempre queda una cuenta conocida capaz de administrar el sistema.
   */
  private void assertSystemAccountUpdateAllowed(User account, CreateUserDto dto, UUID actorId) {
    if (!SYSTEM_ADMIN_ID.equals(actorId)) {
      throw new InvalidRequestException(
          "Los datos del administrador global del sistema solo los puede editar su propia cuenta");
    }
    if (dto.email() != null && !dto.email().equalsIgnoreCase(account.getEmail())) {
      throw new InvalidRequestException(
          "No se puede cambiar el correo del administrador global del sistema");
    }
    if (!dto.roles().contains(UserRole.PRISMA_ADMIN.name())) {
      throw new InvalidRequestException(
          "No se puede quitar el rol de administrador al administrador global del sistema");
    }
  }

  /**
   * PRI-365: cuando un PRISMA_ADMIN restablece la contraseña de OTRO usuario, se le quita el MFA
   * registrado, para que quien perdió el acceso a su autenticador no dependa de que alguien entre a
   * la consola de Keycloak (recuperar la contraseña por correo ahora exige el OTP actual, así que
   * no puede resolverlo solo). Con la MFA obligatoria activa, en su próximo inicio de sesión
   * Keycloak le exige registrar uno nuevo.
   *
   * <p>Solo PRISMA_ADMIN: un ORG_RESPONSIBLE que restablece una clave NO toca el MFA. Y no aplica a
   * la propia cuenta del administrador (se quedaría sin MFA por editarse a sí mismo; para eso está
   * «Mi cuenta»). Si Keycloak falla, la excepción se propaga: la contraseña ya cambió pero el admin
   * se entera de que el MFA no se pudo quitar y puede reintentar.
   */
  private void removeMfaIfAdminResetsPassword(User user) {
    if (!currentUser.isPrismaAdmin()) {
      return;
    }
    boolean isOwnAccount =
        currentUser.currentUser().map(u -> u.getId().equals(user.getId())).orElse(false);
    if (isOwnAccount) {
      return;
    }
    int removed = keycloakAdmin.removeOtpCredentials(user.getKeycloakId());
    if (removed > 0) {
      auditLog.record(
          "REMOVE_MFA", "user:" + user.getId(), "{\"removedCredentials\":" + removed + "}");
    }
  }

  /**
   * Desbloquea la cuenta de un usuario que Keycloak bloqueó por demasiados intentos fallidos
   * (PRI-233, RF-AUTH-08). Solo el administrador global (lo exige el controlador). Es idempotente:
   * si la cuenta no estaba bloqueada no cambia nada y lo dice.
   *
   * @return {@code true} si había intentos fallidos o un bloqueo que se limpiaron
   */
  public boolean unlock(UUID id) {
    // Además de lo que exige el controlador, contra la ficha.
    assertActorIsStoredPlatformAdmin();
    User user =
        userRepo.findById(id).orElseThrow(() -> new ResourceNotFoundException("Usuario", id));
    if (user.getKeycloakId() == null) {
      throw new InvalidRequestException(
          "El usuario no tiene una cuenta de acceso todavía: no hay nada que desbloquear");
    }
    var status = keycloakAdmin.loginFailureStatus(user.getKeycloakId());
    boolean wasLocked = status.disabled() || status.numFailures() > 0;
    if (wasLocked) {
      keycloakAdmin.clearLoginFailures(user.getKeycloakId());
    }
    auditLog.record("UNLOCK_USER", "user:" + id, "{\"wasLocked\":" + wasLocked + "}");
    return wasLocked;
  }

  // Id fija del usuario semilla (ver V4__seed_admin_user.sql) -- es el administrador global del
  // sistema, no un PRISMA_ADMIN cualquiera: sin esta cuenta no queda nadie que pueda dar de alta
  // organizaciones ni el resto de los usuarios desde cero, así que no se permite borrarla sin
  // importar quién lo pida.
  private static final UUID SYSTEM_ADMIN_ID =
      UUID.fromString("b0000000-0000-0000-0000-000000000001");

  public void delete(UUID id) {
    assertActorMayManageUsers();
    User user =
        userRepo.findById(id).orElseThrow(() -> new ResourceNotFoundException("Usuario", id));
    // Antes no se chequeaba ninguna de las dos cosas: un PRISMA_ADMIN podía borrarse a sí mismo
    // (quedando deslogueado en el acto, sin forma de deshacerlo desde la app) o borrar al
    // administrador global sembrado, dejando la plataforma sin ningún PRISMA_ADMIN utilizable si
    // era el único que quedaba.
    if (id.equals(currentUser.currentUserId())) {
      throw new InvalidRequestException("No podés eliminar tu propia cuenta");
    }
    if (SYSTEM_ADMIN_ID.equals(id)) {
      throw new InvalidRequestException("No se puede eliminar al administrador global del sistema");
    }
    // Un ORG_RESPONSIBLE solo puede borrar usuarios de su propia organización -- sin este chequeo
    // alcanzaría con conocer/adivinar el id de un usuario de OTRA organización para borrarlo,
    // aunque nunca hubiera podido verlo ni gestionarlo por ningún otro camino de la app.
    if (!currentUser.isPrismaAdmin()) {
      assertCanManage(user);
      assertNotAuditor(user);
    }
    // Borrar a alguien con datos asociados perdería el historial de quién hizo qué (o la base lo
    // rechazaría por la FK): lo correcto en ese caso es deshabilitarlo.
    List<String> dependents = dependentData(id);
    if (!dependents.isEmpty()) {
      throw new ConflictException(
          "No se puede eliminar el usuario porque tiene datos asociados ("
              + String.join(", ", dependents)
              + "). Deshabilítelo en su lugar para conservar el historial.");
    }
    UUID keycloakId = user.getKeycloakId();
    userRepo.delete(user);
    // El DELETE se envía ya: si la base lo rechaza, falla acá.
    userRepo.flush();
    auditLog.record("DELETE", "user:" + id, null);
    if (keycloakId != null) {
      // La cuenta de acceso se borra recién con la fila borrada en firme: el rollback no la podría
      // restaurar, y quedaría una ficha que nunca más puede iniciar sesión.
      afterCommit(() -> keycloakAdmin.deleteUser(keycloakId)); // best-effort
    }
  }

  /** Ejecuta la acción si la transacción en curso se confirma; sin transacción, en el momento. */
  private static void afterCommit(Runnable action) {
    if (!TransactionSynchronizationManager.isSynchronizationActive()) {
      action.run();
      return;
    }
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          @Override
          public void afterCommit() {
            action.run();
          }
        });
  }

  /**
   * Descripción legible de cada tipo de dato que referencia al usuario; vacía si no hay ninguno.
   * Están todas las claves foráneas a prisma.users de las migraciones, salvo las de sus propios
   * roles y organizaciones (se borran con él). Una migración que agregue otra tiene que sumarla
   * acá.
   */
  private List<String> dependentData(UUID userId) {
    List<String> out = new ArrayList<>();
    addIfAny(out, userRepo.countEvaluationsCreatedBy(userId), "evaluaciones creadas");
    addIfAny(out, userRepo.countResponsesBy(userId), "respuestas de evaluación");
    addIfAny(out, userRepo.countEvidenceUploadedBy(userId), "evidencias subidas");
    addIfAny(out, userRepo.countAuditObservationsBy(userId), "observaciones de auditoría");
    addIfAny(out, userRepo.countOrganizationsResponsibleFor(userId), "organización a su cargo");
    addIfAny(out, userRepo.countEvaluationsApprovedBy(userId), "evaluaciones aprobadas");
    addIfAny(out, userRepo.countSubcategoryCommentsBy(userId), "comentarios de subcategoría");
    // La clave es ON DELETE SET NULL y el nombre queda en el comentario, pero quien comentó se
    // deshabilita: no se elimina.
    addIfAny(out, userRepo.countOrgCommentsBy(userId), "comentarios del responsable");
    addIfAny(out, userRepo.countControlVerdictsBy(userId), "dictámenes de auditoría");
    addIfAny(out, userRepo.countControlFlagsBy(userId), "controles marcados para revisar");
    // Estas dos claves son ON DELETE SET NULL: la base dejaría borrar, pero se perdería quién
    // decidió.
    addIfAny(out, userRepo.countCitationDecisionsBy(userId), "decisiones sobre citas");
    addIfAny(
        out,
        userRepo.countSuggestionDecisionsBy(userId),
        "decisiones sobre sugerencias de control");
    return out;
  }

  private static void assertPasswordIsNotEmail(String password, String email) {
    if (PasswordPolicy.isSameAsEmail(password, email)) {
      throw new InvalidRequestException(PasswordPolicy.SAME_AS_EMAIL_MESSAGE);
    }
  }

  private static void addIfAny(List<String> out, long count, String label) {
    if (count > 0) out.add(count + " " + label);
  }

  private UserDto toDto(User u) {
    return toDto(u, null, currentUser.currentUserId());
  }

  private UserDto toDto(User u, LockState lock, UUID actorId) {
    return new UserDto(
        u.getId(),
        u.getEmail(),
        u.getFirstName(),
        u.getLastName(),
        u.organizationIds(),
        u.getOrganizations().stream().map(Organization::getName).sorted().toList(),
        u.getRoles().stream().map(UserRole::name).collect(Collectors.toSet()),
        u.getEnabled(),
        u.getCreatedAt(),
        u.getKeycloakId() != null,
        u.getInvitedAt(),
        u.getInvitationAcceptedAt(),
        lock != null ? lock.locked() : null,
        lock != null ? lock.until() : null,
        SYSTEM_ADMIN_ID.equals(u.getId()),
        u.getId() != null && u.getId().equals(actorId));
  }

  private Set<String> toRoleNames(Set<UserRole> roles) {
    return roles.stream().map(UserRole::name).collect(Collectors.toSet());
  }

  private Set<UserRole> parseRoles(Set<String> roles) {
    if (roles == null) return new HashSet<>();
    return roles.stream().map(r -> UserRole.valueOf(r)).collect(Collectors.toSet());
  }

  private Set<Organization> resolveOrganizations(Set<UUID> ids) {
    if (ids == null || ids.isEmpty()) {
      return new HashSet<>();
    }
    // Igual que con tenantId más arriba: un id que no resuelve a ninguna organización real se
    // ignora en silencio en vez de romper la operación completa (findAllById simplemente no lo
    // trae).
    return new HashSet<>(orgRepo.findAllById(ids));
  }

  // Ver el comentario en create(): un administrador de organización (ORG_RESPONSIBLE) no puede
  // otorgarle el rol global PRISMA_ADMIN a nadie -- ese rol se reserva para quien ya lo tiene y
  // solo se asigna desde una cuenta PRISMA_ADMIN existente, nunca de forma auto-otorgada.
  private void assertRolesAssignableByOrgAdmin(Set<String> roles) {
    if (roles != null && roles.contains(UserRole.PRISMA_ADMIN.name())) {
      throw new org.springframework.security.access.AccessDeniedException(
          "No podés asignar el rol de administrador de la plataforma");
    }
  }

  // Responder la autoevaluación es del evaluador interno: un responsable que pudiera darse ese rol
  // esquivaría los límites del suyo. Quien no es PRISMA_ADMIN no se lo agrega a su propia cuenta;
  // conservarlo o quitárselo sigue permitido, igual que dárselo a otros.
  private void assertEvaluatorRoleNotSelfGranted(User target, Set<String> requested, UUID actorId) {
    if (!target.getRoles().contains(UserRole.INTERNAL_EVALUATOR)
        && requested.contains(UserRole.INTERNAL_EVALUATOR.name())
        && target.getId().equals(actorId)) {
      throw new org.springframework.security.access.AccessDeniedException(
          "No podés darte el rol de evaluador interno: solo un administrador de la plataforma puede"
              + " asignártelo");
    }
  }

  // Independencia del auditor: quien no es PRISMA_ADMIN no da ni quita el rol AUDITOR, ni a otros
  // ni a sí mismo (si no, un responsable podría auditar su propia organización). Se compara contra
  // los roles guardados; en un alta no hay ninguno. Un pedido sin `roles` llega como set vacío, así
  // que sobre un auditor cuenta como quitárselo.
  private void assertAuditorRoleUnchanged(Set<UserRole> stored, Set<String> requested) {
    if (stored.contains(UserRole.AUDITOR) != requested.contains(UserRole.AUDITOR.name())) {
      throw new org.springframework.security.access.AccessDeniedException(
          "Solo un administrador de la plataforma puede dar o quitar el rol de auditor");
    }
  }

  // Con el correo o la contraseña de un auditor se puede actuar en su nombre: solo los cambia un
  // PRISMA_ADMIN (o el propio auditor, desde «Mi Cuenta», en el caso de la contraseña).
  private void assertAuditorCredentialsUnchanged(User target, CreateUserDto dto) {
    if (!target.getRoles().contains(UserRole.AUDITOR)) {
      return;
    }
    boolean emailChange = dto.email() != null && !dto.email().equalsIgnoreCase(target.getEmail());
    boolean passwordChange = dto.password() != null && !dto.password().isBlank();
    if (emailChange || passwordChange) {
      throw new org.springframework.security.access.AccessDeniedException(
          "Solo un administrador de la plataforma puede cambiar el correo o la contraseña de un"
              + " auditor");
    }
  }

  // Independencia del auditor: si no, un responsable podría apartar al auditor de su organización.
  // Un pedido sin `enabled`, o con el valor que ya tiene, no cambia nada.
  private void assertAuditorEnabledUnchanged(User target, CreateUserDto dto) {
    if (target.getRoles().contains(UserRole.AUDITOR)
        && dto.enabled() != null
        && !dto.enabled().equals(target.getEnabled())) {
      throw new org.springframework.security.access.AccessDeniedException(
          "Solo un administrador de la plataforma puede habilitar o deshabilitar a un auditor");
    }
  }

  private void assertNotAuditor(User target) {
    if (target.getRoles().contains(UserRole.AUDITOR)) {
      throw new org.springframework.security.access.AccessDeniedException(
          "Solo un administrador de la plataforma puede eliminar a un auditor");
    }
  }

  // Un administrador de organización solo puede asignar SU PROPIA organización -- de lo contrario
  // podría dar acceso a una organización ajena, la misma fuga que
  // CurrentUserService.assertOrganizationAccess evita en el resto de la app. null / vacío = no pide
  // ninguna distinta (se usa la propia).
  private void assertOrganizationsWithinOwn(Set<UUID> requested, UUID ownOrganizationId) {
    if (requested == null || requested.isEmpty()) {
      return;
    }
    if (!requested.stream().allMatch(id -> id.equals(ownOrganizationId))) {
      throw new org.springframework.security.access.AccessDeniedException(
          "Solo podés asignar tu propia organización");
    }
  }

  // No se puede asignar a un usuario una organización inactiva: ahí no hay actividad nueva (ver
  // OrganizationService.delete, que además deshabilita a sus usuarios).
  private void assertOrganizationsActive(Collection<Organization> organizations) {
    for (Organization o : organizations) {
      if (!Boolean.TRUE.equals(o.getEnabled())) {
        throw new InvalidRequestException(
            "No se puede asignar la organización «" + o.getName() + "» porque está inactiva");
      }
    }
  }

  // Cuántas organizaciones corresponden según los roles (la membresía es la misma M:N para todos,
  // lo que cambia es cuántas se exigen):
  //   * ORG_RESPONSIBLE / VIEWER: exactamente una.
  //   * AUDITOR: al menos una -- sin ninguna auditaría "nada" (ver CurrentUserService).
  //   * INTERNAL_EVALUATOR: cualquier cantidad; SIN ninguna es un evaluador "general" que accede a
  //     todas las organizaciones (CurrentUserService.isGeneralEvaluator).
  // PRISMA_ADMIN es global: sus otros roles son irrelevantes y no se le exige nada.
  private void validateOrganizationsForRoles(User user) {
    Set<UserRole> roles = user.getRoles();
    if (roles.contains(UserRole.PRISMA_ADMIN)) {
      return;
    }
    int count = user.getOrganizations().size();
    if ((roles.contains(UserRole.ORG_RESPONSIBLE) || roles.contains(UserRole.VIEWER))
        && count != 1) {
      throw new InvalidRequestException(
          "El responsable de organización y el visualizador deben pertenecer a exactamente una organización");
    }
    if (roles.contains(UserRole.AUDITOR) && count == 0) {
      throw new InvalidRequestException(
          "El auditor debe tener asignada al menos una organización para auditar");
    }
  }

  // Conflicto de interés: nadie puede pasar a ser a la vez responsable de organización y auditor,
  // lo pida quien lo pida y tenga los demás roles que tenga. Las cuentas que ya tienen ambos no se
  // tocan y se siguen editando: solo se rechaza introducir la combinación.
  private void assertResponsibleAuditorNotIntroduced(
      Set<UserRole> stored, Set<UserRole> requested) {
    if (User.combinesResponsibleAndAuditor(requested)
        && !User.combinesResponsibleAndAuditor(stored)) {
      throw new ConflictException(
          "Un usuario no puede tener a la vez los roles de responsable de organización y auditor:"
              + " quien responde por una organización no puede auditarla (conflicto de interés)");
    }
  }

  // RF-USR-04: segregación de funciones -- un mismo usuario no puede ser a la vez quien ejecuta la
  // autoevaluación (INTERNAL_EVALUATOR) y quien la audita de forma independiente (AUDITOR). El
  // modelo de roles es global al usuario (no por evaluación), así que la regla se aplica a nivel
  // de usuario: ninguna combinación de alta/edición puede dejarlo con ambos roles a la vez.
  private void assertRoleSegregation(Set<UserRole> roles) {
    if (roles.contains(UserRole.AUDITOR) && roles.contains(UserRole.INTERNAL_EVALUATOR)) {
      throw new ConflictException(
          "Un usuario no puede tener simultáneamente el rol de auditor y el de evaluador interno"
              + " (segregación de funciones)");
    }
  }
}
