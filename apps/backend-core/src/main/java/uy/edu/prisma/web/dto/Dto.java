package uy.edu.prisma.web.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public class Dto {

  // Nombre/apellido de una persona: letras (con tildes, ñ, etc.), dígitos, espacios, punto,
  // apóstrofe y guion -- "Carlos 4", "O'Brien", "Pérez-Gómez" -- pero con al menos UNA letra, para
  // que no se acepten valores que son solo números o símbolos. Cada campo se valida por separado.
  static final String PERSON_NAME_REGEX = "^(?=.*\\p{L})[\\p{L}\\p{Nd} .'’-]+$";
  static final String PERSON_NAME_MESSAGE_FIRST =
      "El nombre solo puede contener letras, números, espacios, puntos, guiones y apóstrofes, y debe incluir al menos una letra";
  static final String PERSON_NAME_MESSAGE_LAST =
      "El apellido solo puede contener letras, números, espacios, puntos, guiones y apóstrofes, y debe incluir al menos una letra";

  // El @Email de Jakarta acepta "a@b" (sin punto en el dominio); Keycloak, en cambio, lo rechaza.
  // Este patrón exige al menos un punto en el dominio para que ambos criterios coincidan.
  static final String EMAIL_MESSAGE = "El email no es válido (ej.: usuario@dominio.com)";
  static final String EMAIL_DOMAIN_REGEX = "^[^@\\s]+@[^@\\s]+\\.[^@\\s.]+$";

  // Une la organización "principal" con las auditadas de las firmas de compatibilidad (tests).
  private static Set<UUID> mergeOrganizations(UUID tenantId, Set<UUID> others) {
    Set<UUID> out = new java.util.HashSet<>();
    if (tenantId != null) out.add(tenantId);
    if (others != null) out.addAll(others);
    return out;
  }

  // Igual pero null si no hay ninguna (en un UPDATE significa "sin cambios").
  private static Set<UUID> mergeOrganizationsOrNull(UUID tenantId, Set<UUID> others) {
    Set<UUID> out = mergeOrganizations(tenantId, others);
    return out.isEmpty() ? null : out;
  }

  // Los espacios sobrantes no deben llegar a la base ni a Keycloak ("  Ana " -> "Ana").
  private static String trimOrNull(String value) {
    return value == null ? null : value.trim();
  }

  // ---- Versión de la aplicación ----
  // `development`: el entorno es de desarrollo (el frontend muestra un cartel). `commit` y
  // `buildTime` solo vienen con sesión iniciada.
  public record AppVersionDto(
      String application,
      String version,
      String environment,
      boolean development,
      String commit,
      String buildTime) {}

  // ---- Organization ----
  public record OrganizationDto(
      UUID id,
      String name,
      // Identificador (RUT u otro), opcional. `identifierIsRut`: el servicio lo validó como RUT
      // uruguayo y lo guardó normalizado. Ver V35__organization_identifier.sql.
      String identifier,
      boolean identifierIsRut,
      String sector,
      String size,
      UUID responsibleId,
      // Nombre (o email, si no tiene nombre cargado) del responsable; null si no tiene. Lo muestra
      // la pantalla de Reportes junto a los datos de la organización (PRI-367).
      String responsibleName,
      Boolean enabled,
      OffsetDateTime createdAt,
      // Modo investigación (C8): hay que avisarlo en pantalla a quienes usan la organización.
      boolean researchMode) {

    public OrganizationDto(
        UUID id,
        String name,
        String identifier,
        boolean identifierIsRut,
        String sector,
        String size,
        UUID responsibleId,
        String responsibleName,
        Boolean enabled,
        OffsetDateTime createdAt) {
      this(
          id,
          name,
          identifier,
          identifierIsRut,
          sector,
          size,
          responsibleId,
          responsibleName,
          enabled,
          createdAt,
          false);
    }
  }

  /** Cuerpo de {@code PUT /api/organizations/{id}/research-mode}. */
  public record ResearchModeDto(boolean enabled) {}

  /**
   * Traza de una llamada a la IA (modo investigación, C8). En tareas con evidencia {@code
   * retrieval} trae solo ids y puntajes (D15).
   */
  public record AiTraceDto(
      UUID id,
      String kind,
      Long seed,
      Map<String, Object> config,
      String prompt,
      String response,
      String thinking,
      List<Map<String, Object>> retrieval,
      Map<String, Object> metrics,
      OffsetDateTime createdAt) {

    // Copias defensivas (SpotBugs EI_EXPOSE_REP).
    public AiTraceDto {
      config =
          config == null ? Map.of() : Collections.unmodifiableMap(new java.util.HashMap<>(config));
      retrieval =
          retrieval == null
              ? List.of()
              : Collections.unmodifiableList(new java.util.ArrayList<>(retrieval));
      metrics =
          metrics == null
              ? Map.of()
              : Collections.unmodifiableMap(new java.util.HashMap<>(metrics));
    }

    @Override
    public Map<String, Object> config() {
      return Collections.unmodifiableMap(config);
    }

    @Override
    public List<Map<String, Object>> retrieval() {
      return Collections.unmodifiableList(retrieval);
    }

    @Override
    public Map<String, Object> metrics() {
      return Collections.unmodifiableMap(metrics);
    }
  }

  public record CreateOrganizationDto(
      @NotBlank(message = "El nombre es obligatorio") String name,
      String identifier,
      Boolean identifierIsRut,
      String sector,
      String size,
      UUID responsibleId) {}

  // Respuesta de reactivar una organización. `disabledUsers` = usuarios de la organización que
  // siguen deshabilitados (la reactivación NO los rehabilita en cascada, ver
  // OrganizationService.disableUsersOf): el front avisa al administrador para que los habilite uno
  // por uno.
  public record OrganizationReactivationDto(OrganizationDto organization, int disabledUsers) {}

  // ---- User ----
  /**
   * Resultado de desbloquear una cuenta: {@code wasLocked} es false si no había nada que limpiar.
   */
  public record UnlockUserResultDto(boolean wasLocked) {}

  public record UserDto(
      UUID id,
      String email,
      String firstName,
      String lastName,
      // Organizaciones a las que accede el usuario (ver User.organizations): una para
      // ORG_RESPONSIBLE / VIEWER, varias para AUDITOR / INTERNAL_EVALUATOR, ninguna para
      // PRISMA_ADMIN o un evaluador general.
      Set<UUID> organizationIds,
      // Nombres de esas organizaciones, ordenados -- se resuelven acá para que la tabla de usuarios
      // pueda mostrarlos sin un lookup aparte por fila.
      List<String> organizationNames,
      Set<String> roles,
      Boolean enabled,
      OffsetDateTime createdAt,
      // false = no tiene cuenta en Keycloak todavía y por lo tanto NO puede iniciar sesión
      // (p.ej. usuarios creados antes de que esto se corrigiera). El admin lo resuelve editando
      // el usuario y fijándole una contraseña.
      boolean canLogin,
      // RF-USR-05 (PRI-240): cuándo se le envió la última invitación por correo y cuándo ingresó
      // por primera vez. invitedAt != null && invitationAcceptedAt == null = invitación pendiente.
      // Ambos null = alta con contraseña temporal.
      OffsetDateTime invitedAt,
      OffsetDateTime invitationAcceptedAt,
      // Bloqueo por intentos fallidos de login (Keycloak, RF-AUTH-08): true = la cuenta está
      // bloqueada ahora mismo; false = no lo está; null = no se sabe (todavía no tiene cuenta en
      // Keycloak, o Keycloak no respondió) -- la pantalla no muestra nada en ese caso.
      // lockedUntil = hasta cuándo dura el bloqueo; solo viene si locked es true.
      Boolean locked,
      OffsetDateTime lockedUntil,
      // true = es la cuenta semilla del sistema: no se puede deshabilitar ni eliminar, y sus datos
      // solo los edita ella misma.
      boolean systemAccount,
      // true = es la cuenta de quien hace la consulta. La web no puede deducirlo: el `sub` del
      // token de Keycloak no coincide con el id de esta ficha.
      boolean ownAccount) {
    public UserDto {
      organizationIds = organizationIds == null ? Set.of() : Set.copyOf(organizationIds);
      organizationNames = organizationNames == null ? List.of() : List.copyOf(organizationNames);
      roles = roles == null ? Set.of() : Set.copyOf(roles);
    }

    // Compat: firma previa al estado de bloqueo (se desconoce).
    public UserDto(
        UUID id,
        String email,
        String firstName,
        String lastName,
        Set<UUID> organizationIds,
        List<String> organizationNames,
        Set<String> roles,
        Boolean enabled,
        OffsetDateTime createdAt,
        boolean canLogin,
        OffsetDateTime invitedAt,
        OffsetDateTime invitationAcceptedAt) {
      this(
          id,
          email,
          firstName,
          lastName,
          organizationIds,
          organizationNames,
          roles,
          enabled,
          createdAt,
          canLogin,
          invitedAt,
          invitationAcceptedAt,
          null,
          null,
          false,
          false);
    }

    // Compat: firma previa a la invitación por correo (usuario no invitado).
    public UserDto(
        UUID id,
        String email,
        String firstName,
        String lastName,
        Set<UUID> organizationIds,
        List<String> organizationNames,
        Set<String> roles,
        Boolean enabled,
        OffsetDateTime createdAt,
        boolean canLogin) {
      this(
          id,
          email,
          firstName,
          lastName,
          organizationIds,
          organizationNames,
          roles,
          enabled,
          createdAt,
          canLogin,
          null,
          null);
    }

    // Compat (tests): firma previa con una organización (`tenantId`) y las organizaciones a auditar
    // por separado; ahora ambas son simplemente "organizaciones". Los nombres quedan vacíos.
    public UserDto(
        UUID id,
        String email,
        String firstName,
        String lastName,
        UUID tenantId,
        Set<String> roles,
        Set<UUID> auditedOrganizationIds,
        Boolean enabled,
        OffsetDateTime createdAt,
        boolean canLogin) {
      this(
          id,
          email,
          firstName,
          lastName,
          mergeOrganizations(tenantId, auditedOrganizationIds),
          List.of(),
          roles,
          enabled,
          createdAt,
          canLogin);
    }

    // Compat (tests): firma previa sin organizaciones a auditar.
    public UserDto(
        UUID id,
        String email,
        String firstName,
        String lastName,
        UUID tenantId,
        Set<String> roles,
        Boolean enabled,
        OffsetDateTime createdAt,
        boolean canLogin) {
      this(
          id,
          email,
          firstName,
          lastName,
          mergeOrganizations(tenantId, null),
          List.of(),
          roles,
          enabled,
          createdAt,
          canLogin);
    }

    @Override
    public Set<String> roles() {
      return Collections.unmodifiableSet(roles);
    }

    @Override
    public Set<UUID> organizationIds() {
      return Collections.unmodifiableSet(organizationIds);
    }
  }

  // Autoservicio: cualquier usuario autenticado corrige SU PROPIO nombre y apellido (distinto de
  // que un PRISMA_ADMIN/ORG_RESPONSIBLE edite a OTRO usuario vía CreateUserDto/UserService.update).
  // No incluye email: cambiarlo tocaría el username en Keycloak (la identidad de login), que
  // amerita su propio flujo -- acá el alcance es solo corregir un nombre/apellido mal cargado.
  public record UpdateProfileDto(
      @NotBlank(message = "El nombre es obligatorio")
          @Size(min = 2, max = 100, message = "El nombre debe tener entre 2 y 100 caracteres")
          @Pattern(regexp = PERSON_NAME_REGEX, message = PERSON_NAME_MESSAGE_FIRST)
          String firstName,
      @NotBlank(message = "El apellido es obligatorio")
          @Size(min = 2, max = 100, message = "El apellido debe tener entre 2 y 100 caracteres")
          @Pattern(regexp = PERSON_NAME_REGEX, message = PERSON_NAME_MESSAGE_LAST)
          String lastName) {
    public UpdateProfileDto {
      firstName = trimOrNull(firstName);
      lastName = trimOrNull(lastName);
    }
  }

  // Autoservicio: cualquier usuario autenticado cambia SU PROPIA contraseña (distinto del reseteo
  // que hace un PRISMA_ADMIN sobre otro usuario vía UpdateUserDto/UserService.update, que no
  // necesita conocer la actual). Ver AccountService.changePassword -- currentPassword se valida
  // contra Keycloak antes de aceptar la nueva.
  public record ChangePasswordDto(
      @NotBlank(message = "La contraseña actual es obligatoria") String currentPassword,
      @NotBlank(message = "La contraseña nueva es obligatoria") @ValidPassword
          String newPassword) {}

  // El login/logout en sí los maneja Keycloak directamente (Authorization Code + PKCE, ver
  // services/auth.ts en el frontend) -- backend-core nunca ve esa request, sólo valida el JWT en
  // cada llamada posterior. Este endpoint es lo que el frontend llama a mano justo después de
  // autenticarse (o justo antes de cerrar sesión) para que quede una entrada en la bitácora; ver
  // AccountService.recordSessionEvent.
  public record SessionEventDto(@NotBlank(message = "El evento es obligatorio") String event) {}

  /**
   * «Invitar evaluador» (RF-USR-05, PRI-240). El rol es siempre INTERNAL_EVALUATOR y no viaja.
   * {@code organizationId}: solo lo elige PRISMA_ADMIN; para un ORG_RESPONSIBLE el backend usa su
   * propia organización y rechaza cualquier otra.
   */
  public record InviteUserDto(
      @NotBlank(message = "El email es obligatorio")
          @Size(max = 254, message = "El email no puede superar los 254 caracteres")
          @Email(message = EMAIL_MESSAGE)
          @Pattern(regexp = EMAIL_DOMAIN_REGEX, message = EMAIL_MESSAGE)
          String email,
      @NotBlank(message = "El nombre es obligatorio")
          @Size(min = 2, max = 100, message = "El nombre debe tener entre 2 y 100 caracteres")
          @Pattern(regexp = PERSON_NAME_REGEX, message = PERSON_NAME_MESSAGE_FIRST)
          String firstName,
      @NotBlank(message = "El apellido es obligatorio")
          @Size(min = 2, max = 100, message = "El apellido debe tener entre 2 y 100 caracteres")
          @Pattern(regexp = PERSON_NAME_REGEX, message = PERSON_NAME_MESSAGE_LAST)
          String lastName,
      UUID organizationId) {
    public InviteUserDto {
      email = trimOrNull(email);
      firstName = trimOrNull(firstName);
      lastName = trimOrNull(lastName);
    }
  }

  /** {@code emailConfigured}: hay servidor de correo, así que se puede invitar por email. */
  public record InvitationAvailabilityDto(boolean emailConfigured) {}

  public record CreateUserDto(
      @NotBlank(message = "El email es obligatorio")
          @Size(max = 254, message = "El email no puede superar los 254 caracteres")
          @Email(message = EMAIL_MESSAGE)
          @Pattern(regexp = EMAIL_DOMAIN_REGEX, message = EMAIL_MESSAGE)
          String email,
      @NotBlank(message = "El nombre es obligatorio")
          @Size(min = 2, max = 100, message = "El nombre debe tener entre 2 y 100 caracteres")
          @Pattern(regexp = PERSON_NAME_REGEX, message = PERSON_NAME_MESSAGE_FIRST)
          String firstName,
      @NotBlank(message = "El apellido es obligatorio")
          @Size(min = 2, max = 100, message = "El apellido debe tener entre 2 y 100 caracteres")
          @Pattern(regexp = PERSON_NAME_REGEX, message = PERSON_NAME_MESSAGE_LAST)
          String lastName,
      // Organizaciones del usuario (ver User.organizations y
      // UserService.validateOrganizationsForRoles
      // para cuántas corresponden según el rol). CREATE: null = ninguna. UPDATE: null = "sin
      // cambios"; un set vacío = "quitarle todas" (p.ej. para volver a "sin organización").
      Set<UUID> organizationIds,
      Set<String> roles,
      // Contraseña temporal en el alta, o la que se le fija al usuario en la edición (en blanco =
      // sin cambios). La comparación con el email la hace UserService.
      @ValidPassword String password,
      // CREATE (UserService.create): null equivale a "true" (una cuenta nueva nace habilitada).
      // UPDATE (UserService.update): null equivale a "sin cambios" -- deshabilitar/rehabilitar es
      // opt-in, así que un cliente viejo que todavía no manda este campo (ver los constructores de
      // compat abajo) no puede pisar el estado actual sin querer.
      Boolean enabled) {
    public CreateUserDto {
      email = trimOrNull(email);
      firstName = trimOrNull(firstName);
      lastName = trimOrNull(lastName);
      roles = roles == null ? Set.of() : Set.copyOf(roles);
      // A diferencia de `roles`, null se conserva: en un UPDATE significa "sin cambios".
      organizationIds = organizationIds == null ? null : Set.copyOf(organizationIds);
    }

    // Compat (tests): firma previa con una organización (`tenantId`) y las organizaciones a auditar
    // por separado, más "enabled". Si no hay ninguna de las dos se deja null ("sin cambios").
    public CreateUserDto(
        String email,
        String firstName,
        String lastName,
        UUID tenantId,
        Set<String> roles,
        Set<UUID> auditedOrganizationIds,
        String password,
        Boolean enabled) {
      this(
          email,
          firstName,
          lastName,
          mergeOrganizationsOrNull(tenantId, auditedOrganizationIds),
          roles,
          password,
          enabled);
    }

    // Compat (tests): firma previa sin "enabled".
    public CreateUserDto(
        String email,
        String firstName,
        String lastName,
        UUID tenantId,
        Set<String> roles,
        Set<UUID> auditedOrganizationIds,
        String password) {
      this(email, firstName, lastName, tenantId, roles, auditedOrganizationIds, password, null);
    }

    // Compat (tests): firma previa sin organizaciones a auditar NI "enabled".
    public CreateUserDto(
        String email,
        String firstName,
        String lastName,
        UUID tenantId,
        Set<String> roles,
        String password) {
      this(email, firstName, lastName, tenantId, roles, Set.of(), password, null);
    }

    @Override
    public Set<String> roles() {
      return Collections.unmodifiableSet(roles);
    }

    @Override
    public Set<UUID> organizationIds() {
      return organizationIds == null ? null : Collections.unmodifiableSet(organizationIds);
    }
  }

  // ---- Catalog ----
  public record CatalogVersionDto(String version, String label) {}

  // Los records de acá abajo (Catalog*Dto) no se usaban en ningún lado hasta que se agregó la
  // importación de catálogo (ver CatalogService.importCatalog): getByVersion() arma la respuesta
  // como Map<String,Object> a mano en vez de con estos DTOs. Se reaprovechan tal cual para el
  // body de POST /api/catalog/import -- `id` queda sin validar (se ignora al importar, un
  // catálogo nuevo todavía no tiene ids) y las anotaciones de validación no afectan ninguna otra
  // lectura existente, solo aplican cuando el record es el argumento @Valid de un @RequestBody.
  public record CatalogFunctionDto(
      UUID id,
      @NotBlank(message = "El código de la función es obligatorio") String code,
      @NotBlank(message = "El nombre de la función es obligatorio") String name,
      String description,
      @NotEmpty(message = "La función necesita al menos una categoría")
          List<@Valid CatalogCategoryDto> categories) {
    public CatalogFunctionDto {
      categories = categories == null ? List.of() : List.copyOf(categories);
    }

    @Override
    public List<CatalogCategoryDto> categories() {
      return Collections.unmodifiableList(categories);
    }
  }

  public record CatalogCategoryDto(
      UUID id,
      @NotBlank(message = "El código de la categoría es obligatorio") String code,
      @NotBlank(message = "El nombre de la categoría es obligatorio") String name,
      String description,
      @NotEmpty(message = "La categoría necesita al menos una subcategoría")
          List<@Valid CatalogSubcategoryDto> subcategories) {
    public CatalogCategoryDto {
      subcategories = subcategories == null ? List.of() : List.copyOf(subcategories);
    }

    @Override
    public List<CatalogSubcategoryDto> subcategories() {
      return Collections.unmodifiableList(subcategories);
    }
  }

  public record CatalogSubcategoryDto(
      UUID id,
      @NotBlank(message = "El código de la subcategoría es obligatorio") String code,
      @NotBlank(message = "El nombre de la subcategoría es obligatorio") String name,
      String description,
      @NotEmpty(message = "La subcategoría necesita al menos un requisito")
          List<@Valid CatalogRequirementDto> requirements) {
    public CatalogSubcategoryDto {
      requirements = requirements == null ? List.of() : List.copyOf(requirements);
    }

    @Override
    public List<CatalogRequirementDto> requirements() {
      return Collections.unmodifiableList(requirements);
    }
  }

  public record CatalogRequirementDto(
      UUID id,
      @NotBlank(message = "El código del requisito es obligatorio") String code,
      @NotBlank(message = "La descripción del requisito es obligatoria") String description,
      @NotEmpty(message = "El requisito necesita al menos un control")
          List<@Valid CatalogControlDto> controls) {
    public CatalogRequirementDto {
      controls = controls == null ? List.of() : List.copyOf(controls);
    }

    @Override
    public List<CatalogControlDto> controls() {
      return Collections.unmodifiableList(controls);
    }
  }

  public record CatalogControlDto(
      UUID id,
      @NotBlank(message = "El código del control es obligatorio") String code,
      @NotBlank(message = "La descripción del control es obligatoria") String description,
      @NotNull(message = "El nivel objetivo es obligatorio")
          @Min(value = 1, message = "El nivel objetivo debe ser entre 1 y 4")
          @Max(value = 4, message = "El nivel objetivo debe ser entre 1 y 4")
          Integer targetLevel) {}

  public record ControlGuideItemDto(
      UUID id,
      String code,
      String description,
      Integer targetLevel,
      String requirementCode,
      String interpretation,
      String example,
      String evidence) {}

  public record SaveControlGuideDto(
      @Size(max = 4000, message = "La interpretación no puede superar los 4000 caracteres")
          String interpretation,
      @Size(max = 4000, message = "El ejemplo no puede superar los 4000 caracteres") String example,
      @Size(max = 4000, message = "La evidencia no puede superar los 4000 caracteres")
          String evidence) {}

  public record DeleteControlGuidesDto(
      @NotEmpty(message = "Indique al menos un control") List<UUID> controlIds) {
    public DeleteControlGuidesDto {
      controlIds = controlIds == null ? null : List.copyOf(controlIds);
    }

    @Override
    public List<UUID> controlIds() {
      return controlIds == null ? null : Collections.unmodifiableList(controlIds);
    }
  }

  public record DeleteControlGuidesResultDto(int removed) {}

  public record ControlGuideSummaryDto(int total, int withGuide) {}

  public record ControlGuideImportResultDto(
      int parsed,
      int updated,
      List<String> notInCatalog,
      List<String> incomplete,
      int catalogWithoutGuide) {
    public ControlGuideImportResultDto {
      notInCatalog = notInCatalog == null ? List.of() : List.copyOf(notInCatalog);
      incomplete = incomplete == null ? List.of() : List.copyOf(incomplete);
    }

    @Override
    public List<String> notInCatalog() {
      return Collections.unmodifiableList(notInCatalog);
    }

    @Override
    public List<String> incomplete() {
      return Collections.unmodifiableList(incomplete);
    }
  }

  public record CatalogImportDto(
      @NotBlank(message = "La versión es obligatoria")
          @Size(max = 20, message = "La versión no puede superar los 20 caracteres")
          String version,
      @NotBlank(message = "La etiqueta es obligatoria")
          @Size(max = 200, message = "La etiqueta no puede superar los 200 caracteres")
          String label,
      @NotEmpty(message = "El catálogo necesita al menos una función")
          List<@Valid CatalogFunctionDto> functions) {
    public CatalogImportDto {
      functions = functions == null ? List.of() : List.copyOf(functions);
    }

    @Override
    public List<CatalogFunctionDto> functions() {
      return Collections.unmodifiableList(functions);
    }
  }

  // Vista plana de un control del catálogo (sin el árbol función/categoría/subcategoría): la usa el
  // selector de controles de los perfiles comunitarios, que agrupa por "dominio" (el prefijo del
  // código del requisito, p.ej. "AD" en "AD.2") en vez de por la jerarquía NIST. Un control es una
  // única fila canónica (ver V15__requirement_subcategory_many_to_many.sql), así que acá aparece
  // una sola vez aunque su requisito esté asociado a varias subcategorías.
  public record CatalogControlFlatDto(
      UUID id,
      String code,
      String description,
      Integer targetLevel,
      String requirementCode,
      String requirementDescription,
      String domain) {}

  // ---- Community Profiles ----
  // Subconjunto curado de controles del catálogo para un sector/comunidad (p.ej. "Gobierno",
  // "PYME"). El summary no trae los controlIds (para no pesar en el selector de "Nueva
  // Evaluación"); el detalle sí, para la pantalla de edición. `locked`: lo usa una evaluación
  // aprobada, así que solo admite editar la descripción y no se puede eliminar. `inUse`: lo usa
  // alguna evaluación, así que no se le puede cambiar la versión de catálogo.
  public record CommunityProfileSummaryDto(
      UUID id,
      String name,
      String description,
      String catalogVersion,
      int controlCount,
      boolean locked,
      boolean inUse) {}

  public record CommunityProfileDto(
      UUID id,
      String name,
      String description,
      String catalogVersion,
      Set<UUID> controlIds,
      OffsetDateTime createdAt,
      boolean locked,
      boolean inUse) {
    public CommunityProfileDto {
      controlIds = controlIds == null ? Set.of() : Set.copyOf(controlIds);
    }

    @Override
    public Set<UUID> controlIds() {
      return Collections.unmodifiableSet(controlIds);
    }
  }

  public record CreateCommunityProfileDto(
      @NotBlank(message = "El nombre es obligatorio") String name,
      String description,
      @NotBlank(message = "La versión del catálogo es obligatoria") String catalogVersion,
      @Size(max = 5000, message = "Un perfil no puede tener más de 5000 controles")
          Set<UUID> controlIds) {
    public CreateCommunityProfileDto {
      controlIds = controlIds == null ? Set.of() : Set.copyOf(controlIds);
    }

    @Override
    public Set<UUID> controlIds() {
      return Collections.unmodifiableSet(controlIds);
    }
  }

  // ---- Evaluation ----
  public record EvaluationDto(
      UUID id,
      String name,
      UUID organizationId,
      String organizationName,
      String catalogVersion,
      UUID communityProfileId,
      String communityProfileName,
      String status,
      Integer globalMaturity,
      UUID createdBy,
      OffsetDateTime createdAt,
      OffsetDateTime updatedAt,
      // RF-AUD-09: metadatos del sello de certificación, completados solo al aprobar (APPROVED) --
      // ver EvaluationService.sealApproval. Todos null si la evaluación nunca fue aprobada.
      UUID approvedBy,
      OffsetDateTime approvedAt,
      String certificationSeal,
      // Nombre de quien aprobó/selló la evaluación (null si approvedBy es null).
      String approvedByName,
      // Nombre de quien la creó/evaluó (null si createdBy es null -- p.ej. datos históricos de
      // antes de que se empezara a registrar). Se resuelve acá para que la grilla de evaluaciones
      // del admin no necesite un lookup aparte por fila.
      String createdByName,
      // Auditores con esta organización entre sus auditedOrganizationIds (ver User.java) -- no es
      // "quién auditó esta evaluación puntual" (eso queda en AuditObservation.createdBy una vez que
      // hay observaciones), sino "quién está habilitado para auditar cualquier evaluación de esta
      // organización". Vacío si ningún AUDITOR tiene la organización asignada todavía.
      List<String> assignedAuditorNames,
      // true = quien consulta no puede auditar esta evaluación porque además es responsable de la
      // organización (ver User.hasAuditConflict).
      boolean auditConflict) {
    public EvaluationDto {
      assignedAuditorNames =
          assignedAuditorNames == null ? List.of() : List.copyOf(assignedAuditorNames);
    }

    // Compat: firma previa sin los campos del sello de certificación, createdByName ni
    // assignedAuditorNames (usada en tests existentes).
    public EvaluationDto(
        UUID id,
        String name,
        UUID organizationId,
        String organizationName,
        String catalogVersion,
        UUID communityProfileId,
        String communityProfileName,
        String status,
        Integer globalMaturity,
        UUID createdBy,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {
      this(
          id,
          name,
          organizationId,
          organizationName,
          catalogVersion,
          communityProfileId,
          communityProfileName,
          status,
          globalMaturity,
          createdBy,
          createdAt,
          updatedAt,
          null,
          null,
          null,
          null,
          null,
          List.of(),
          false);
    }

    @Override
    public List<String> assignedAuditorNames() {
      return Collections.unmodifiableList(assignedAuditorNames);
    }
  }

  public record CreateEvaluationDto(
      @NotBlank(message = "El nombre es obligatorio") String name,
      UUID organizationId,
      String catalogVersion,
      UUID communityProfileId) {}

  // Cambio de perfil comunitario de una evaluación sin comenzar (EvaluationService.changeProfile).
  // `communityProfileId` null = volver al catálogo completo.
  public record ChangeProfileDto(UUID communityProfileId) {}

  // ---- Evaluation Response ----
  // El catalogo real modela cada control como un item de checklist (cumple / no cumple) dentro
  // de un Requisito graduado por nivel 1-4, no como una autoevaluacion de madurez 1-5 por
  // control -- ver EvaluationService.calculateMaturity para el calculo acumulativo por nivel.
  /**
   * {@code compliant} es lo que vale para el cálculo. Con {@code automatic}, es el «No cumple»
   * puesto por el Requisito (RF-EVA-05) y {@code ownCompliant} la respuesta que había dado una
   * persona ({@code null} = sin respuesta).
   */
  public record EvaluationResponseDto(
      UUID id,
      UUID evaluationId,
      UUID controlId,
      Boolean compliant,
      String observations,
      UUID respondedBy,
      OffsetDateTime respondedAt,
      boolean automatic,
      Boolean ownCompliant) {

    public EvaluationResponseDto(
        UUID id,
        UUID evaluationId,
        UUID controlId,
        Boolean compliant,
        String observations,
        UUID respondedBy,
        OffsetDateTime respondedAt) {
      this(
          id,
          evaluationId,
          controlId,
          compliant,
          observations,
          respondedBy,
          respondedAt,
          false,
          null);
    }
  }

  public record SaveResponseDto(UUID controlId, Boolean compliant, String observations) {}

  // Comentario por subcategoria de una evaluacion (RF-EVA-06). Un comentario vacio lo elimina.
  public record SubcategoryCommentDto(
      UUID subcategoryId,
      String comment,
      UUID updatedBy,
      OffsetDateTime updatedAt,
      String updatedByName) {}

  // Observación cargada en la respuesta de un control, con quién la escribió. Sin autor o fecha
  // cuando no se puede saber. Solo el nombre: ni correo ni otros datos de la cuenta.
  public record ResponseObservationDto(
      UUID controlId, String observations, String authorName, OffsetDateTime writtenAt) {}

  public record SaveSubcategoryCommentDto(@Size(max = 5000) String comment) {}

  // Comentarios propios del Responsable de Organización. `mine`: lo escribió quien consulta (solo
  // entonces puede editarlo o eliminarlo).
  public record OrgCommentDto(
      UUID id,
      UUID controlId,
      UUID subcategoryId,
      String comment,
      String authorName,
      OffsetDateTime createdAt,
      OffsetDateTime updatedAt,
      boolean mine) {}

  public record CreateOrgCommentDto(
      UUID controlId, UUID subcategoryId, @NotBlank @Size(max = 5000) String comment) {}

  public record UpdateOrgCommentDto(@NotBlank @Size(max = 5000) String comment) {}

  // ---- Guardado por lote (autoguardado y «Guardar progreso») ----
  /** AUTO no deja entrada en la bitácora; MANUAL deja una con todo lo todavía no registrado. */
  public enum SaveMode {
    AUTO,
    MANUAL
  }

  /** Un valor de una respuesta tal como el cliente cree que puede estar en el servidor. */
  public record ResponseStateDto(boolean answered, boolean compliant, String observations) {}

  /**
   * {@code noteOnly}: observación de un control marcado automáticamente que no tiene respuesta
   * propia ({@code compliant} se ignora).
   *
   * <p>{@code expected}: los valores del servidor sobre los que el cliente puede escribir (el que
   * conoce y los que envió sin recibir confirmación). Si el valor actual no es ninguno de ellos ni
   * el nuevo, alguien lo cambió después: se informa como conflicto y no se pisa. {@code null} = sin
   * control.
   */
  public record ResponseChangeDto(
      @NotNull UUID controlId,
      @NotNull Boolean compliant,
      String observations,
      List<ResponseStateDto> expected,
      Boolean noteOnly) {

    public ResponseChangeDto(
        UUID controlId, Boolean compliant, String observations, List<ResponseStateDto> expected) {
      this(controlId, compliant, observations, expected, null);
    }

    // Copias defensivas (SpotBugs EI_EXPOSE_REP); null se conserva porque significa «sin control».
    public ResponseChangeDto {
      expected = readOnlyCopy(expected);
    }

    @Override
    public List<ResponseStateDto> expected() {
      return readOnlyCopy(expected);
    }
  }

  /** Igual que {@link ResponseChangeDto}; en {@code expected}, "" significa «sin comentario». */
  public record SubcategoryCommentChangeDto(
      @NotNull UUID subcategoryId, @Size(max = 5000) String comment, List<String> expected) {

    public SubcategoryCommentChangeDto {
      expected = readOnlyCopy(expected);
    }

    @Override
    public List<String> expected() {
      return readOnlyCopy(expected);
    }
  }

  public record SaveProgressDto(
      @NotNull SaveMode mode,
      @Size(max = 2000) List<@Valid @NotNull ResponseChangeDto> responses,
      @Size(max = 500) List<@Valid @NotNull SubcategoryCommentChangeDto> subcategoryComments) {

    public SaveProgressDto {
      responses = readOnlyCopy(responses);
      subcategoryComments = readOnlyCopy(subcategoryComments);
    }

    @Override
    public List<@Valid @NotNull ResponseChangeDto> responses() {
      return readOnlyCopy(responses);
    }

    @Override
    public List<@Valid @NotNull SubcategoryCommentChangeDto> subcategoryComments() {
      return readOnlyCopy(subcategoryComments);
    }
  }

  /** Copia de solo lectura que admite null y elementos null (los rechaza la validación). */
  private static <T> List<T> readOnlyCopy(List<T> list) {
    return list == null ? null : Collections.unmodifiableList(new java.util.ArrayList<>(list));
  }

  /** Lo que hay en el servidor para algo que no se guardó por conflicto. */
  public record SaveConflictDto(
      UUID controlId,
      UUID subcategoryId,
      EvaluationResponseDto response,
      String comment,
      String changedByName,
      OffsetDateTime changedAt) {}

  /**
   * Cómo quedó un control que el guardado dejó (o sacó) de la marca automática. {@code response}
   * {@code null} = sin respuesta en el servidor. {@code replacedAnswerOf}: nombre de otra persona
   * cuyo «Cumple» quedó reemplazado por la marca en este guardado.
   */
  public record SyncedResponseDto(
      UUID controlId, EvaluationResponseDto response, String replacedAnswerOf) {}

  public record SaveProgressResultDto(
      int changed,
      boolean auditEntryRecorded,
      List<SaveConflictDto> conflicts,
      List<SyncedResponseDto> synced) {

    public SaveProgressResultDto(
        int changed, boolean auditEntryRecorded, List<SaveConflictDto> conflicts) {
      this(changed, auditEntryRecorded, conflicts, List.of());
    }

    public SaveProgressResultDto {
      conflicts = readOnlyCopy(conflicts);
      synced = readOnlyCopy(synced);
    }

    @Override
    public List<SyncedResponseDto> synced() {
      return readOnlyCopy(synced);
    }

    @Override
    public List<SaveConflictDto> conflicts() {
      return readOnlyCopy(conflicts);
    }
  }

  // ---- Maturity Result ----
  /**
   * Resultado de una subcategoría. {@code targetLevel} y {@code gap} dependen del perfil de la
   * evaluación; ambos {@code null} = «No exigido» por el perfil.
   */
  public record MaturityResultDto(
      UUID functionId,
      String functionName,
      UUID categoryId,
      String categoryName,
      UUID subcategoryId,
      String subcategoryName,
      Integer currentLevel,
      Integer targetLevel,
      Integer gap,
      Integer nextLevel,
      List<MissingControlDto> missingControls) {
    public MaturityResultDto {
      missingControls = missingControls == null ? List.of() : List.copyOf(missingControls);
    }

    public MaturityResultDto(
        UUID functionId,
        String functionName,
        UUID categoryId,
        String categoryName,
        UUID subcategoryId,
        String subcategoryName,
        Integer currentLevel,
        Integer targetLevel,
        Integer gap) {
      this(
          functionId,
          functionName,
          categoryId,
          categoryName,
          subcategoryId,
          subcategoryName,
          currentLevel,
          targetLevel,
          gap,
          null,
          List.of());
    }

    @Override
    public List<MissingControlDto> missingControls() {
      return Collections.unmodifiableList(missingControls);
    }
  }

  public record MissingControlDto(
      UUID id, String code, String description, int targetLevel, String status) {}

  // ---- Dashboard ----
  /** RF-VIZ-07 (PRI-321): tendencia de UNA organización, un punto por evaluación finalizada. */
  public record MaturityTrendDto(
      UUID organizationId, String organizationName, List<MaturityTrendPointDto> points) {
    public MaturityTrendDto {
      points = points == null ? List.of() : List.copyOf(points);
    }
  }

  /**
   * Una evaluación aprobada (o archivada tras aprobarse). {@code profileId} null = sin perfil
   * comunitario («Catálogo completo»). {@code compliancePercent}: controles cumplidos sobre los del
   * alcance, con un decimal. {@code maturityAverage}: madurez global sin redondear, con dos
   * decimales; {@code globalMaturity} es el nivel entero oficial.
   */
  public record MaturityTrendPointDto(
      UUID evaluationId,
      String evaluationName,
      // Estado de la evaluación y si el valor es provisorio (en curso, en auditoría o devuelta:
      // avance declarado, todavía no validado por el auditor).
      String status,
      boolean provisional,
      // Fecha del punto: la de aprobación, o «ahora» para una provisoria.
      OffsetDateTime date,
      OffsetDateTime approvedAt,
      UUID profileId,
      String profileName,
      int compliantControls,
      int totalControls,
      double compliancePercent,
      double maturityAverage,
      Integer globalMaturity) {}

  /**
   * RF-VIZ-07 (PRI-321): avance semana a semana de una evaluación, reconstruido con la bitácora de
   * respuestas. {@code last30DaysDelta}: controles cumplidos ganados (o perdidos, negativo) en los
   * últimos 30 días.
   */
  public record EvaluationProgressDto(
      UUID evaluationId,
      String evaluationName,
      String status,
      String statusLabel,
      String profileName,
      OffsetDateTime startedAt,
      int compliantControls,
      int answeredControls,
      int totalControls,
      int last30DaysDelta,
      // Controles respondidos ganados en los últimos 30 días: el trabajo, aunque no cambie
      // «Cumple».
      int last30DaysAnsweredDelta,
      // Escala usada: DAY, WEEK o MONTH (AUTO la elige según lo que dura la historia).
      String granularity,
      // El primero es un período vacío anterior al inicio: la curva arranca en 0.
      List<ProgressPeriodDto> periods,
      List<ProgressStatusEventDto> statusEvents) {
    public EvaluationProgressDto {
      periods = periods == null ? List.of() : List.copyOf(periods);
      statusEvents = statusEvents == null ? List.of() : List.copyOf(statusEvents);
    }
  }

  /**
   * Un período (día, semana o mes): estado al cerrarlo, actividad (respuestas guardadas, aunque
   * repitan el valor, y evidencias subidas) y qué controles cambiaron.
   */
  public record ProgressPeriodDto(
      java.time.LocalDate periodStart,
      java.time.LocalDate periodEnd,
      int compliantControls,
      int answeredControls,
      int totalControls,
      int responseActivity,
      int evidenceActivity,
      List<ControlChangeDto> gained,
      List<ControlChangeDto> lost) {
    public ProgressPeriodDto {
      gained = gained == null ? List.of() : List.copyOf(gained);
      lost = lost == null ? List.of() : List.copyOf(lost);
    }
  }

  /** Un control que pasó a «Cumple» (gained) o dejó de cumplirse (lost) en esa semana. */
  public record ControlChangeDto(
      UUID controlId,
      String code,
      String description,
      String functionName,
      OffsetDateTime changedAt,
      String changedBy) {}

  /** Cambio de estado de la evaluación (marca vertical en el gráfico de avance). */
  public record ProgressStatusEventDto(String status, String label, OffsetDateTime occurredAt) {}

  /** RF-VIZ-06 (PRI-320): evaluación finalizada que se puede elegir para comparar. */
  public record ComparisonCandidateDto(
      UUID id,
      String name,
      String profileName,
      OffsetDateTime approvedAt,
      Integer globalMaturity) {}

  /** Una de las dos evaluaciones comparadas, con su medición (la misma de la tendencia). */
  public record ComparedEvaluationDto(
      UUID id,
      String name,
      String profileName,
      OffsetDateTime approvedAt,
      Integer globalMaturity,
      double maturityAverage,
      int compliantControls,
      int totalControls,
      double compliancePercent) {}

  /** Nivel promedio de una función en A y en B (0–4, dos decimales); null si no la tiene. */
  public record FunctionDeltaDto(
      UUID functionId, String functionName, Double levelA, Double levelB, Double delta) {}

  /**
   * Nivel de una subcategoría en A y en B. {@code levelA} o {@code levelB} null = está en una sola
   * evaluación (perfiles distintos): sin delta. {@code targetLevel}: el objetivo según el perfil de
   * B (el de A si solo está en A); null = «No exigido».
   */
  public record SubcategoryDeltaDto(
      UUID subcategoryId,
      String code,
      String name,
      UUID functionId,
      String functionName,
      String categoryName,
      Integer levelA,
      Integer levelB,
      Integer delta,
      Integer targetLevel) {}

  /**
   * RF-VIZ-06 (PRI-320): comparativo entre dos evaluaciones de la MISMA organización. {@code
   * reading}: una frase con lo principal (cambio global, mayor mejora y mayor baja).
   */
  public record EvaluationComparisonDto(
      UUID organizationId,
      String organizationName,
      ComparedEvaluationDto evaluationA,
      ComparedEvaluationDto evaluationB,
      boolean sameProfile,
      int subcategoriesUp,
      int subcategoriesDown,
      int subcategoriesSame,
      int onlyInA,
      int onlyInB,
      String reading,
      List<FunctionDeltaDto> functions,
      List<SubcategoryDeltaDto> subcategories) {
    public EvaluationComparisonDto {
      functions = functions == null ? List.of() : List.copyOf(functions);
      subcategories = subcategories == null ? List.of() : List.copyOf(subcategories);
    }
  }

  public record DashboardStatsDto(
      long totalEvaluations,
      long activeOrganizations,
      double avgMaturityLevel,
      long pendingImprovements,
      Map<String, Long> evaluationsByStatus) {
    public DashboardStatsDto {
      evaluationsByStatus =
          evaluationsByStatus == null ? Map.of() : Map.copyOf(evaluationsByStatus);
    }

    @Override
    public Map<String, Long> evaluationsByStatus() {
      return Collections.unmodifiableMap(evaluationsByStatus);
    }
  }

  /** Madurez de una función (0 a 4, un decimal): promedio de sus subcategorías. */
  public record MaturityByFunctionDto(UUID functionId, String code, String name, double level) {}

  public record MaturityOrganizationOptionDto(UUID id, String name) {}

  public record MaturityEvaluationOptionDto(
      UUID id, String name, String status, OffsetDateTime createdAt) {}

  /**
   * Tarjeta «Madurez por Función» del panel. Sin ninguna evaluación con resultados en el alcance,
   * las listas vienen vacías y la selección en {@code null}: la pantalla oculta la tarjeta.
   */
  public record MaturityByFunctionViewDto(
      UUID organizationId,
      String organizationName,
      UUID evaluationId,
      String evaluationName,
      List<MaturityOrganizationOptionDto> organizations,
      List<MaturityEvaluationOptionDto> evaluations,
      List<MaturityByFunctionDto> functions) {
    public MaturityByFunctionViewDto {
      organizations = organizations == null ? List.of() : List.copyOf(organizations);
      evaluations = evaluations == null ? List.of() : List.copyOf(evaluations);
      functions = functions == null ? List.of() : List.copyOf(functions);
    }
  }

  // ---- Evidence ----
  /** Control al que está vinculada una evidencia. */
  public record EvidenceControlDto(UUID id, String code, String description) {}

  public record EvidenceDto(
      UUID id,
      UUID evaluationId,
      // Controles vinculados, ordenados por código; vacío = evidencia sin control asignado.
      List<EvidenceControlDto> controls,
      String fileName,
      Long fileSize,
      String fileType,
      String fileHash,
      String description,
      UUID uploadedBy,
      OffsetDateTime uploadedAt,
      boolean aiIndexed,
      String scanStatus,
      // QUEUED / INDEXING / INDEXED / ERROR / NOT_INDEXABLE y, si corresponde, el motivo.
      String indexStatus,
      String indexError,
      // Si quien consulta puede eliminarla por quién es (RF-EVI-08). El estado de la evaluación se
      // evalúa aparte.
      boolean canDelete,
      // En cuarentena porque el antivirus no puede revisarlo entero; indexError dice por qué y
      // notAnalyzableCause (LIMITS / ENCRYPTED / UNREADABLE), de qué tipo es el motivo.
      boolean notAnalyzable,
      String notAnalyzableCause) {

    public EvidenceDto {
      controls = controls == null ? List.of() : List.copyOf(controls);
    }

    @Override
    public List<EvidenceControlDto> controls() {
      return Collections.unmodifiableList(controls);
    }

    public EvidenceDto(
        UUID id,
        UUID evaluationId,
        List<EvidenceControlDto> controls,
        String fileName,
        Long fileSize,
        String fileType,
        String fileHash,
        String description,
        UUID uploadedBy,
        OffsetDateTime uploadedAt,
        boolean aiIndexed,
        String scanStatus) {
      this(
          id,
          evaluationId,
          controls,
          fileName,
          fileSize,
          fileType,
          fileHash,
          description,
          uploadedBy,
          uploadedAt,
          aiIndexed,
          scanStatus,
          aiIndexed ? "INDEXED" : "NOT_INDEXABLE",
          null,
          false,
          false,
          null);
    }
  }

  /** Reglas de carga de evidencias: extensiones permitidas, sin punto, y tamaño máximo en bytes. */
  public record EvidenceRulesDto(List<String> allowedExtensions, long maxSizeBytes) {
    public EvidenceRulesDto {
      allowedExtensions = List.copyOf(allowedExtensions);
    }
  }

  public record UploadEvidenceResponseDto(
      UUID id,
      String fileName,
      Long fileSize,
      String scanStatus,
      boolean notAnalyzable,
      String notAnalyzableCause) {}

  // ---- Evidence RAG (citas para el auditor) ----
  // Recuperación pura: ningún campo acá representa un veredicto. location es "Página N"
  // (PDF) o "Fragmento N" (DOCX/TXT) según lo que haya podido extraer backend-ai.
  public record EvidenceCitationDto(
      UUID evidenceId,
      String fileName,
      String location,
      String snippet,
      double score,
      // Id estable del fragmento (lo devuelve backend-ai) y, si la cita está guardada, su id, su
      // estado (PENDING/ACCEPTED/REJECTED), su posición y el control al que pertenece.
      String fragmentId,
      UUID citationId,
      String status,
      Integer position,
      UUID controlId,
      boolean stale,
      // true = el fragmento sale de evidencia SIN control asignado (global): «sin control
      // asignado».
      boolean unassigned) {

    public EvidenceCitationDto withUnassigned(boolean value) {
      return new EvidenceCitationDto(
          evidenceId,
          fileName,
          location,
          snippet,
          score,
          fragmentId,
          citationId,
          status,
          position,
          controlId,
          stale,
          value);
    }

    public EvidenceCitationDto(
        UUID evidenceId, String fileName, String location, String snippet, double score) {
      this(
          evidenceId,
          fileName,
          location,
          snippet,
          score,
          null,
          null,
          null,
          null,
          null,
          false,
          false);
    }

    public EvidenceCitationDto(
        UUID evidenceId,
        String fileName,
        String location,
        String snippet,
        double score,
        String fragmentId,
        UUID citationId,
        String status,
        Integer position,
        UUID controlId,
        boolean stale) {
      this(
          evidenceId,
          fileName,
          location,
          snippet,
          score,
          fragmentId,
          citationId,
          status,
          position,
          controlId,
          stale,
          false);
    }
  }

  // ---- Audit Observations ----
  public record AuditObservationDto(
      UUID id,
      UUID evaluationId,
      UUID controlId,
      UUID subcategoryId,
      String type,
      String description,
      String status,
      UUID createdBy,
      OffsetDateTime createdAt,
      // Nombre del auditor que la registró -- es la "estampa" de quién trabajó esta auditoría:
      // null si createdBy es null (dato histórico) o no se pudo resolver.
      String createdByName,
      // Código del control y de la subcategoría a los que está atada (null si no lo está): la
      // organización que lee las observaciones al volver la evaluación no tiene el catálogo a mano.
      String controlCode,
      String subcategoryCode,
      // Evidencia citada de la que sale la observación (RF-EVI-15) y su nombre de archivo: la
      // organización que la lee al volver la evaluación ve de qué documento habla (null si no
      // viene de una cita o si la evidencia se borró).
      UUID evidenceId,
      String evidenceFileName) {
    // Compat: firma previa sin subcategoryId ni createdByName (usada en tests existentes).
    public AuditObservationDto(
        UUID id,
        UUID evaluationId,
        UUID controlId,
        String type,
        String description,
        String status,
        UUID createdBy,
        OffsetDateTime createdAt) {
      this(
          id,
          evaluationId,
          controlId,
          null,
          type,
          description,
          status,
          createdBy,
          createdAt,
          null,
          null,
          null,
          null,
          null);
    }
  }

  public record CreateAuditObservationDto(
      UUID evaluationId,
      UUID controlId,
      UUID subcategoryId,
      String type,
      @NotBlank(message = "La descripción es obligatoria") String description,
      String status,
      // Evidencia citada de la que sale la observación (opcional, RF-EVI-15): tiene que ser de la
      // misma evaluación.
      UUID evidenceId,
      // Presente cuando la observación se crea desde «Registrar como observación» de una cita: al
      // guardarla se registra la diferencia entre el texto precargado y el final (C4b).
      @Valid CitationSourceDto citation) {

    public CreateAuditObservationDto(
        UUID evaluationId,
        UUID controlId,
        UUID subcategoryId,
        String type,
        String description,
        String status,
        UUID evidenceId) {
      this(evaluationId, controlId, subcategoryId, type, description, status, evidenceId, null);
    }

    public CreateAuditObservationDto(
        UUID evaluationId,
        UUID controlId,
        UUID subcategoryId,
        String type,
        String description,
        String status) {
      this(evaluationId, controlId, subcategoryId, type, description, status, null, null);
    }
  }

  // La cita de la que sale una observación y el texto que la app precargó en el formulario.
  public record CitationSourceDto(
      @Size(max = 255, message = "El nombre del archivo es demasiado largo") String fileName,
      @Size(max = 255, message = "La ubicación es demasiado larga") String location,
      @NotBlank(message = "El fragmento es obligatorio")
          @Size(max = 20000, message = "El fragmento es demasiado largo")
          String snippet,
      Double score,
      @NotBlank(message = "El texto precargado es obligatorio")
          @Size(max = 40000, message = "El texto precargado es demasiado largo")
          String prefillText,
      // Id de la cita guardada de la que sale (para enlazar su traza, C8); opcional.
      UUID citationId) {

    public CitationSourceDto(
        String fileName, String location, String snippet, Double score, String prefillText) {
      this(fileName, location, snippet, score, prefillText, null);
    }
  }

  public record UpdateAuditObservationDto(
      UUID controlId,
      UUID subcategoryId,
      String type,
      String description,
      String status,
      UUID evidenceId) {

    public UpdateAuditObservationDto(
        UUID controlId, UUID subcategoryId, String type, String description, String status) {
      this(controlId, subcategoryId, type, description, status, null);
    }
  }

  // ---- Audit control verdicts (dictamen) ----
  // verdict: VALIDATED | NOT_VALIDATED | NEEDS_MORE_EVIDENCE.
  public record ControlVerdictDto(
      UUID controlId,
      String verdict,
      UUID setBy,
      String setByName,
      OffsetDateTime updatedAt,
      // MANUAL (lo fijó el auditor) o CITATION (se aceptó una cita de la IA); sourceRef es la cita.
      String source,
      Map<String, Object> sourceRef) {

    public ControlVerdictDto(
        UUID controlId, String verdict, UUID setBy, String setByName, OffsetDateTime updatedAt) {
      this(controlId, verdict, setBy, setByName, updatedAt, "MANUAL", null);
    }

    // Copia defensiva (SpotBugs EI_EXPOSE_REP).
    public ControlVerdictDto {
      sourceRef =
          sourceRef == null
              ? null
              : Collections.unmodifiableMap(new java.util.HashMap<>(sourceRef));
    }

    @Override
    public Map<String, Object> sourceRef() {
      return sourceRef == null ? null : Collections.unmodifiableMap(sourceRef);
    }
  }

  // Qué pasó con el dictamen de un control al decidir una cita. changed=false: ya estaba Validado.
  // verdict=null y changed=true: se REVIRTIÓ (se rechazó la única cita de respaldo y el dictamen
  // venía de la cita: vuelve a «Sin dictamen»).
  public record VerdictChangeDto(UUID controlId, String verdict, String source, boolean changed) {}

  public record CitationFeedbackResultDto(List<VerdictChangeDto> verdicts) {

    public CitationFeedbackResultDto {
      verdicts =
          verdicts == null
              ? List.of()
              : Collections.unmodifiableList(new java.util.ArrayList<>(verdicts));
    }

    @Override
    public List<VerdictChangeDto> verdicts() {
      return Collections.unmodifiableList(verdicts);
    }
  }

  public record SetControlVerdictDto(
      @NotBlank(message = "El dictamen es obligatorio") String verdict) {}

  // ---- Marca "para revisar" por control (PRI-352) ----
  public record ControlFlagDto(
      UUID controlId, UUID flaggedBy, String flaggedByName, OffsetDateTime flaggedAt) {}

  // ---- Improvement Plans ----
  public record ImprovementPlanDto(
      UUID id,
      UUID evaluationId,
      UUID controlId,
      String action,
      String responsible,
      String priority,
      String status,
      String dueDate,
      Long dueInDays,
      String comments,
      OffsetDateTime createdAt) {}

  public record PlanBaselineItemDto(
      UUID id,
      String controlCode,
      String action,
      String status,
      String baselineDueDate,
      String dueDate,
      Integer dueDateShiftDays,
      boolean replanned,
      String baselinePriority,
      String priority,
      boolean priorityChanged,
      String baselineResponsible,
      String responsible,
      boolean responsibleChanged,
      String completedAt,
      String compliance,
      Integer delayDays) {}

  public record PlanBaselineSummaryDto(
      int total,
      int replanned,
      Integer averageShiftDays,
      int priorityChanged,
      int responsibleChanged,
      int onTime,
      int late,
      int delayed,
      int plannedDue,
      int completed,
      Integer plannedPercent,
      Integer actualPercent,
      Integer deviationPoints) {}

  public record PlanBaselineDto(PlanBaselineSummaryDto summary, List<PlanBaselineItemDto> items) {
    public PlanBaselineDto {
      items = items == null ? List.of() : List.copyOf(items);
    }

    @Override
    public List<PlanBaselineItemDto> items() {
      return Collections.unmodifiableList(items);
    }
  }

  public record ReportSignatureDto(
      String role,
      String signerName,
      String signerEmail,
      String signerUserId,
      String signedAt,
      boolean integrityValid,
      boolean trusted,
      boolean coversWholeDocument) {}

  public record ReportVerificationDto(
      boolean sealingAvailable,
      boolean signed,
      boolean sealedByPrisma,
      boolean signedByUser,
      boolean intact,
      boolean registered,
      String registeredAt,
      String registeredUserId,
      boolean userMatchesRegistry,
      boolean valid,
      String sha256,
      String message,
      List<ReportSignatureDto> signatures) {
    public ReportVerificationDto {
      signatures = signatures == null ? List.of() : List.copyOf(signatures);
    }

    @Override
    public List<ReportSignatureDto> signatures() {
      return Collections.unmodifiableList(signatures);
    }
  }

  public record CreateImprovementPlanDto(
      UUID evaluationId,
      UUID controlId,
      @NotBlank(message = "La acción es obligatoria") String action,
      String responsible,
      String priority,
      String dueDate,
      @Size(max = 2000, message = "Los comentarios no pueden superar los 2000 caracteres")
          String comments,
      // Guía de IA (trabajo asíncrono) con la que se arma la acción: al crearla se marca como
      // usada y se registra el feedback en el servidor. guideEdited = la persona la modificó.
      UUID guideId,
      Boolean guideEdited) {

    public CreateImprovementPlanDto(
        UUID evaluationId,
        UUID controlId,
        String action,
        String responsible,
        String priority,
        String dueDate,
        String comments) {
      this(evaluationId, controlId, action, responsible, priority, dueDate, comments, null, null);
    }
  }

  public record UpdateImprovementPlanDto(
      String action,
      String responsible,
      String priority,
      String dueDate,
      String status,
      @Size(max = 2000, message = "Los comentarios no pueden superar los 2000 caracteres")
          String comments) {}

  // Sugerencia generada por reglas (RF-PLN-01), todavia no persistida como ImprovementPlan:
  // el usuario la revisa/edita en el frontend y recien ahi se crea via POST /api/improvement.
  public record SuggestedImprovementDto(
      UUID controlId,
      UUID subcategoryId,
      String functionName,
      String categoryName,
      String subcategoryName,
      List<String> subcategoryNames,
      String controlCode,
      String action,
      int currentLevel,
      int targetLevel,
      String priority,
      String suggestedDueDate) {
    public SuggestedImprovementDto {
      subcategoryNames = subcategoryNames == null ? List.of() : List.copyOf(subcategoryNames);
    }

    @Override
    public List<String> subcategoryNames() {
      return Collections.unmodifiableList(subcategoryNames);
    }
  }

  // Pedido on-demand (un click por brecha, no se genera para toda la lista de sugerencias de
  // una) de una guía práctica para cerrarla -- ver ImprovementPlanController/AiEvidenceClient.
  // No lleva evaluationId/organizationId: es puramente contexto de catálogo (control + ubicación
  // + niveles), que el frontend ya tiene de la sugerencia sin necesitar volver a resolverlo acá.
  public record RemediationTipsRequestDto(
      @NotBlank(message = "El código del control es obligatorio") String controlCode,
      @NotBlank(message = "La descripción del control es obligatoria") String description,
      String functionName,
      String categoryName,
      String subcategoryName,
      @Min(0) @Max(4) int currentLevel,
      @Min(0) @Max(4) int targetLevel) {}

  // Pedido de una guía de IA asíncrona: se identifica por el control del catálogo (el código y la
  // descripción los resuelve el servidor). evaluationId es opcional y, si viene, define la
  // organización dueña del trabajo.
  public record GuideJobRequestDto(
      @NotNull(message = "El control es obligatorio") UUID controlId,
      UUID evaluationId,
      String functionName,
      String categoryName,
      String subcategoryName,
      @Min(0) @Max(4) int currentLevel,
      @Min(0) @Max(4) int targetLevel) {}

  public record AiJobAcceptedDto(UUID jobId, String status) {}

  // Guía ya generada y guardada (C5). Para usarla en una acción se manda guideId al crearla.
  public record GeneratedGuideDto(
      UUID id, UUID controlId, String summary, List<String> tips, String model) {

    public GeneratedGuideDto {
      tips =
          tips == null ? List.of() : Collections.unmodifiableList(new java.util.ArrayList<>(tips));
    }

    @Override
    public List<String> tips() {
      return Collections.unmodifiableList(tips);
    }
  }

  // Estado de un trabajo de IA. queuePosition solo mientras está en cola (1 = el próximo); guide
  // solo cuando terminó bien; errorCode/errorMessage cuando falló (o en el último reintento).
  public record AiJobDto(
      UUID id,
      String type,
      String status,
      Integer queuePosition,
      int attempts,
      int maxAttempts,
      String errorCode,
      String errorMessage,
      OffsetDateTime createdAt,
      OffsetDateTime startedAt,
      OffsetDateTime finishedAt,
      GeneratedGuideDto guide,
      // Control de la guía (para ubicar el trabajo en una pantalla con varios) y lote al que
      // pertenece, si fue pedido como lote.
      UUID controlId,
      UUID batchId) {

    public AiJobDto(
        UUID id,
        String type,
        String status,
        Integer queuePosition,
        int attempts,
        int maxAttempts,
        String errorCode,
        String errorMessage,
        OffsetDateTime createdAt,
        OffsetDateTime startedAt,
        OffsetDateTime finishedAt,
        GeneratedGuideDto guide) {
      this(
          id,
          type,
          status,
          queuePosition,
          attempts,
          maxAttempts,
          errorCode,
          errorMessage,
          createdAt,
          startedAt,
          finishedAt,
          guide,
          null,
          null);
    }
  }

  // Lote de guías (F3): un GUIDE por control, con prioridad de lote. Los controles que ya tenían un
  // trabajo activo reutilizan ese trabajo (no se duplica).
  public record GuideBatchRequestDto(
      @NotEmpty(message = "Elegí al menos un control")
          @Size(max = 100, message = "Demasiados controles")
          List<@Valid GuideJobRequestDto> items) {
    public GuideBatchRequestDto {
      items = items == null ? List.of() : List.copyOf(items);
    }
  }

  public record BatchItemDto(UUID controlId, UUID jobId, String status) {}

  public record GuideBatchAcceptedDto(UUID batchId, List<BatchItemDto> jobs) {

    public GuideBatchAcceptedDto {
      jobs =
          jobs == null ? List.of() : Collections.unmodifiableList(new java.util.ArrayList<>(jobs));
    }

    @Override
    public List<BatchItemDto> jobs() {
      return Collections.unmodifiableList(jobs);
    }
  }

  public record BatchCancelDto(int cancelled) {}

  // Sugerencia de control para una evidencia sin control asignado (C1 / D7). Solo sugerencia.
  public record EvidenceSuggestionDto(
      UUID id,
      UUID evidenceId,
      String fileName,
      UUID controlId,
      String controlCode,
      String controlDescription,
      double score,
      int rank,
      String status,
      // false mientras AI_CLASSIFY_MIN_SCORE no esté definido: el puntaje no tiene un umbral
      // calibrado con datos reales y la sugerencia se muestra «sin confianza calibrada» (3.4).
      boolean calibrated) {

    public EvidenceSuggestionDto(
        UUID id,
        UUID evidenceId,
        String fileName,
        UUID controlId,
        String controlCode,
        String controlDescription,
        double score,
        int rank,
        String status) {
      this(
          id,
          evidenceId,
          fileName,
          controlId,
          controlCode,
          controlDescription,
          score,
          rank,
          status,
          false);
    }
  }

  /** Respuesta de reintentar la preclasificación: {@code queued=false} = ya había un trabajo. */
  public record ClassificationRetryDto(boolean queued) {}

  public record SuggestionDecisionDto(
      @NotNull(message = "La decisión es obligatoria")
          @Pattern(regexp = "ACCEPTED|REJECTED", message = "Decisión inválida")
          String decision) {}

  // generated=false es el texto de reemplazo cuando la IA falla: el frontend no lo ofrece para
  // usar en la acción ni lo registra como retroalimentación (PRI-370).
  public record RemediationTipsDto(String summary, List<String> tips, boolean generated) {
    public RemediationTipsDto {
      tips = tips == null ? List.of() : List.copyOf(tips);
    }

    public RemediationTipsDto(String summary, List<String> tips) {
      this(summary, tips, true);
    }

    @Override
    public List<String> tips() {
      return Collections.unmodifiableList(tips);
    }
  }

  // Qué se hizo con una guía de IA (PRI-370). Sin evaluación ni organización a propósito: es
  // material para fine-tuning y se referencia solo el control del catálogo.
  public record AiSuggestionFeedbackDto(
      @NotNull(message = "El control es obligatorio") UUID controlId,
      @Min(0) @Max(4) int currentLevel,
      @Min(0) @Max(4) int targetLevel,
      String originalSummary,
      List<String> originalTips,
      @NotNull(message = "El resultado es obligatorio")
          @Pattern(
              regexp = "ACCEPTED_UNEDITED|ACCEPTED_EDITED|REJECTED",
              message = "Resultado inválido")
          String outcome,
      @Size(max = 20000, message = "El texto editado es demasiado largo") String editedText) {
    public AiSuggestionFeedbackDto {
      originalTips = originalTips == null ? List.of() : List.copyOf(originalTips);
    }

    @Override
    public List<String> originalTips() {
      return Collections.unmodifiableList(originalTips);
    }
  }

  public record AiSuggestionFeedbackBatchDto(
      @NotEmpty(message = "Debe enviar al menos un registro")
          @Size(max = 200, message = "Demasiados registros")
          List<@Valid AiSuggestionFeedbackDto> items) {
    public AiSuggestionFeedbackBatchDto {
      items = items == null ? List.of() : List.copyOf(items);
    }

    @Override
    public List<AiSuggestionFeedbackDto> items() {
      return Collections.unmodifiableList(items);
    }
  }

  // Decisión del auditor sobre una cita de la IA (PRI-359). La evaluación solo sirve para validar
  // acceso y estado (IN_AUDIT): no se guarda, a propósito, igual que la organización y el usuario.
  public record CitationFeedbackItemDto(
      @NotNull(message = "El control es obligatorio") UUID controlId,
      @Size(max = 255, message = "El nombre del archivo es demasiado largo") String fileName,
      @Size(max = 255, message = "La ubicación es demasiado larga") String location,
      @NotBlank(message = "El fragmento es obligatorio")
          @Size(max = 20000, message = "El fragmento es demasiado largo")
          String snippet,
      Double score,
      @NotNull(message = "La decisión es obligatoria")
          @Pattern(regexp = "ACCEPTED|REJECTED", message = "Decisión inválida")
          String decision,
      // Evidencia de la que sale la cita: se guarda como respaldo del dictamen (source_ref).
      UUID evidenceId,
      // Cita guardada sobre la que se decide (C2): se actualiza su estado en la misma transacción.
      UUID citationId) {

    public CitationFeedbackItemDto(
        UUID controlId,
        String fileName,
        String location,
        String snippet,
        Double score,
        String decision,
        UUID evidenceId) {
      this(controlId, fileName, location, snippet, score, decision, evidenceId, null);
    }

    public CitationFeedbackItemDto(
        UUID controlId,
        String fileName,
        String location,
        String snippet,
        Double score,
        String decision) {
      this(controlId, fileName, location, snippet, score, decision, null, null);
    }
  }

  public record CitationFeedbackBatchDto(
      @NotNull(message = "La evaluación es obligatoria") UUID evaluationId,
      @NotEmpty(message = "Debe enviar al menos un registro")
          @Size(max = 100, message = "Demasiados registros")
          List<@Valid CitationFeedbackItemDto> items,
      // true = el auditor confirmó reemplazar un dictamen puesto a mano («No validado» o «Requiere
      // más evidencia») al aceptar una cita (C4a). Sin esto el servidor responde 409.
      Boolean confirmVerdictOverride) {
    public CitationFeedbackBatchDto {
      items = items == null ? List.of() : List.copyOf(items);
    }

    public CitationFeedbackBatchDto(UUID evaluationId, List<CitationFeedbackItemDto> items) {
      this(evaluationId, items, null);
    }

    @Override
    public List<CitationFeedbackItemDto> items() {
      return Collections.unmodifiableList(items);
    }
  }

  // ---- Configuración de email (SMTP del realm de Keycloak) ----
  // Sin esta configuración, "¿Olvidaste tu contraseña?" en el login de Keycloak no envía nada
  // (falla en silencio del lado de Keycloak) -- ver EmailSettingsService.
  public record EmailSettingsDto(
      String host,
      Integer port,
      String from,
      String fromDisplayName,
      boolean authEnabled,
      String username,
      boolean starttls,
      boolean ssl,
      // true si ya hay al menos host+from guardados -- la pantalla de administración lo usa para
      // distinguir "todavía no se configuró nada" de "hay una configuración guardada".
      boolean configured) {}

  public record UpdateEmailSettingsDto(
      @NotBlank(message = "El servidor SMTP es obligatorio") String host,
      @NotNull(message = "El puerto es obligatorio")
          @Min(value = 1, message = "Puerto inválido")
          @Max(value = 65535, message = "Puerto inválido")
          Integer port,
      @NotBlank(message = "La dirección de remitente es obligatoria") String from,
      String fromDisplayName,
      boolean authEnabled,
      String username,
      // Keycloak enmascara el password guardado como "**********" al leerlo (no hay forma de
      // recuperar el valor real) -- por eso SIEMPRE hay que reingresarlo acá para guardar
      // cualquier cambio, incluso si sólo se está tocando otro campo. Obligatorio si
      // authEnabled=true (validado en EmailSettingsService, no acá: depende de otro campo del
      // mismo DTO).
      String password,
      boolean starttls,
      boolean ssl) {}

  // Envía un correo de prueba con la configuración SMTP YA GUARDADA (no permite probar valores
  // sin guardar) para que el admin pueda verificar que el servidor realmente puede enviar antes
  // de confiar en "¿Olvidaste tu contraseña?" en producción.
  public record TestEmailSettingsDto(
      @NotBlank(message = "El email de destino es obligatorio") @Email(message = "Email inválido")
          String recipientEmail) {}

  // RF-PLN-03: plazos por defecto (meses) del plan de mejora por prioridad. El rango y el orden
  // (Alta <= Media <= Baja) los valida PlanDeadlineSettingsService.
  public record PlanDeadlinesDto(Integer highMonths, Integer mediumMonths, Integer lowMonths) {}

  // ---- Lanzador de servicios de la infraestructura (solo PRISMA_ADMIN y solo desde la VPN) ----
  public record PlatformServiceDto(
      UUID id,
      String key,
      String name,
      String description,
      String category,
      String url,
      String defaultUrl) {}

  public record UpdatePlatformServiceUrlDto(String url) {}

  public record ReplaceServicesHostDto(String host) {}

  // ---- Configuración de alertas del sistema (solo PRISMA_ADMIN) ----
  public record AlertSettingsDto(
      String recipients,
      String smtpHost,
      int smtpPort,
      String from,
      boolean authEnabled,
      String username,
      boolean passwordSet,
      boolean requireTls,
      boolean configured,
      OffsetDateTime updatedAt,
      String warning) {}

  public record UpdateAlertSettingsDto(
      String recipients,
      String smtpHost,
      Integer smtpPort,
      String from,
      boolean authEnabled,
      String username,
      String password,
      boolean requireTls) {}

  public record AlertTestResultDto(boolean smtpReachable, boolean alertSent, String message) {}

  public record SessionSettingsDto(Integer idleTimeoutMinutes, Integer warningSeconds) {}

  // ---- Audit log (bitácora de acciones del sistema, distinta de AuditObservation/"Auditoría"
  // MCU) ----
  public record AuditLogDto(
      UUID id,
      UUID userId,
      // Email/nombre resueltos por AuditLogService desde userId -- null si el usuario ya no
      // existe (borrado después de haber quedado registrado acá; el log es append-only y no se
      // toca) o si la acción no tuvo un usuario autenticado detrás.
      String userEmail,
      String userFullName,
      UUID tenantId,
      // Idem: null si la organización ya no existe, o si la acción no tiene tenant (p.ej. la
      // ejecutó un PRISMA_ADMIN sobre algo global).
      String tenantName,
      String action,
      // "tipo:id" crudo (p.ej. "user:38dab301-..."), tal cual lo graba AuditLogService.record --
      // se mantiene para trazabilidad exacta (tooltip en el frontend).
      String resource,
      // Nombre real de la entidad referenciada por "resource" (p.ej. "Jane Doe" para un
      // "user:<id>"), resuelto por AuditLogService -- null si el tipo no tiene una entidad propia
      // (p.ej. "email-settings") o si ya no existe (borrada después de quedar en la bitácora).
      String resourceName,
      String payload,
      String ipAddress,
      String userAgent,
      OffsetDateTime createdAt) {}

  // ---- Evaluation audit cycles (RF-AUD-10) ----
  // Historial de transiciones de estado de UNA evaluación puntual, agrupado por "ciclo" de
  // auditoría -- ver AuditLogService.getEvaluationAuditTrail. A diferencia de AuditLogDto (bitácora
  // global, solo para PRISMA_ADMIN/ORG_RESPONSIBLE), esto lo puede consultar cualquiera con acceso
  // a la organización de la evaluación, en particular el AUDITOR.
  public record EvaluationAuditCycleEventDto(
      UUID id,
      String action,
      // Estado al que pasó la evaluación en este evento; null para eventos que no son de cambio
      // de estado (p.ej. "CERTIFY").
      String status,
      UUID performedBy,
      String performedByName,
      OffsetDateTime occurredAt,
      // 0 = autoevaluación inicial, antes del primer envío a auditoría. Se incrementa cada vez que
      // la evaluación vuelve a READY_FOR_AUDIT -- un reenvío tras ser devuelta es un ciclo nuevo.
      int cycleNumber) {}

  // ---- API error ----
  public record ApiErrorDto(String message, String code, Map<String, List<String>> details) {
    public ApiErrorDto {
      details = details == null ? Map.of() : Map.copyOf(details);
    }
  }

  public record EvaluationOverviewDto(
      UUID evaluationId,
      String evaluationName,
      String catalogVersion,
      String catalogLabel,
      UUID communityProfileId,
      String communityProfileName,
      int subcategoryCount,
      int requirementCount,
      int controlCount,
      OverviewPriorityCountsDto priorityCounts,
      List<OverviewFunctionDto> functions) {
    public EvaluationOverviewDto {
      functions = functions == null ? List.of() : List.copyOf(functions);
    }

    @Override
    public List<OverviewFunctionDto> functions() {
      return Collections.unmodifiableList(functions);
    }
  }

  public record OverviewPriorityCountsDto(int alta, int media, int baja, int sinPrioridad) {}

  public record OverviewFunctionDto(
      UUID id, String code, String name, List<OverviewCategoryDto> categories) {
    public OverviewFunctionDto {
      categories = categories == null ? List.of() : List.copyOf(categories);
    }

    @Override
    public List<OverviewCategoryDto> categories() {
      return Collections.unmodifiableList(categories);
    }
  }

  public record OverviewCategoryDto(
      UUID id, String code, String name, List<OverviewSubcategoryDto> subcategories) {
    public OverviewCategoryDto {
      subcategories = subcategories == null ? List.of() : List.copyOf(subcategories);
    }

    @Override
    public List<OverviewSubcategoryDto> subcategories() {
      return Collections.unmodifiableList(subcategories);
    }
  }

  public record OverviewSubcategoryDto(
      UUID id,
      String code,
      String name,
      String description,
      String priority,
      List<OverviewRequirementDto> requirements,
      List<OverviewControlDto> controls) {
    public OverviewSubcategoryDto {
      requirements = requirements == null ? List.of() : List.copyOf(requirements);
      controls = controls == null ? List.of() : List.copyOf(controls);
    }

    @Override
    public List<OverviewRequirementDto> requirements() {
      return Collections.unmodifiableList(requirements);
    }

    @Override
    public List<OverviewControlDto> controls() {
      return Collections.unmodifiableList(controls);
    }
  }

  public record OverviewRequirementDto(UUID id, String code, String description) {}

  public record OverviewControlDto(
      UUID id, String code, String description, int targetLevel, String requirementCode) {}

  // ---- Paginated ----
  public record PaginatedDto<T>(List<T> data, long total, int page, int pageSize) {
    public PaginatedDto {
      data = data == null ? List.of() : List.copyOf(data);
    }

    @Override
    public List<T> data() {
      return Collections.unmodifiableList(data);
    }
  }
}
