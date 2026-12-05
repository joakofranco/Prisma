package uy.edu.prisma.application;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import uy.edu.prisma.config.PasswordHasher;
import uy.edu.prisma.domain.entity.Organization;
import uy.edu.prisma.domain.entity.User;
import uy.edu.prisma.domain.entity.UserRole;
import uy.edu.prisma.domain.exception.ConflictException;
import uy.edu.prisma.domain.exception.InvalidRequestException;
import uy.edu.prisma.domain.exception.ResourceNotFoundException;
import uy.edu.prisma.domain.repository.OrganizationRepository;
import uy.edu.prisma.domain.repository.UserRepository;
import uy.edu.prisma.infrastructure.KeycloakAdminClient;
import uy.edu.prisma.web.dto.Dto.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class UserServiceTest {

  @Mock private UserRepository userRepo;
  @Mock private OrganizationRepository orgRepo;
  @Mock private PasswordHasher passwordHasher;
  @Mock private AuditLogService auditLog;
  @Mock private KeycloakAdminClient keycloakAdmin;
  @Mock private CurrentUserService currentUser;
  @Mock private EmailSettingsService emailSettings;

  private UserService service;
  private User user;
  private Organization tenant;

  @BeforeEach
  void setUp() {
    service =
        new UserService(
            userRepo,
            orgRepo,
            passwordHasher,
            auditLog,
            keycloakAdmin,
            currentUser,
            emailSettings,
            "prisma-frontend",
            "https://prisma.test");
    emailConfigured(true);
    // Los tests existentes asumen la vista sin restricciones de PRISMA_ADMIN; los tests de
    // aislamiento multi-tenant de mas abajo pisan este stub con isPrismaAdmin=false.
    actAsPlatformAdmin();

    tenant =
        Organization.builder()
            .id(UUID.randomUUID())
            .name("Acme")
            .identifier("NIT-1")
            .sector("TECH")
            .size("SMALL")
            .enabled(true)
            .build();

    user =
        User.builder()
            .id(UUID.randomUUID())
            .email("u@test.com")
            .firstName("Jane")
            .lastName("Doe")
            .organizations(new java.util.HashSet<>(Set.of(tenant)))
            .enabled(true)
            .roles(Set.of(UserRole.VIEWER))
            .createdAt(OffsetDateTime.now())
            .build();
  }

  /** Ficha guardada de quien pide, habilitada. */
  private static User storedActor(UserRole role, Organization... organizations) {
    return User.builder()
        .id(UUID.randomUUID())
        .email("actor@test.com")
        .roles(new java.util.HashSet<>(Set.of(role)))
        .organizations(new java.util.HashSet<>(Set.of(organizations)))
        .build();
  }

  private void actingAs(User actor) {
    when(currentUser.currentUser()).thenReturn(Optional.of(actor));
  }

  private void actAsPlatformAdmin() {
    when(currentUser.isPrismaAdmin()).thenReturn(true);
    actingAs(storedActor(UserRole.PRISMA_ADMIN));
  }

  @Test
  void listReturnsPaginatedResults() {
    PageRequest pr = PageRequest.of(0, 10, Sort.by("createdAt").descending());
    when(userRepo.search(any(), any())).thenReturn(new PageImpl<>(List.of(user), pr, 1));

    PaginatedDto<UserDto> result = service.list("jane", 0, 10);

    assertEquals(1, result.total());
    assertEquals(1, result.data().size());
    assertEquals(0, result.page());
    assertEquals(10, result.pageSize());
    UserDto dto = result.data().get(0);
    assertEquals(user.getId(), dto.id());
    assertEquals("u@test.com", dto.email());
    assertEquals("Jane", dto.firstName());
    assertEquals("Doe", dto.lastName());
    assertEquals(Set.of(tenant.getId()), dto.organizationIds());
    assertEquals(List.of("Acme"), dto.organizationNames());
    assertEquals(Set.of("VIEWER"), dto.roles());
    assertTrue(dto.enabled());
    assertEquals(user.getCreatedAt(), dto.createdAt());
    assertFalse(dto.canLogin());
  }

  @Test
  void listWithNullTenantAndNullSearchMapsNulls() {
    User bare = User.builder().id(UUID.randomUUID()).email("b@test.com").build();
    PageRequest pr = PageRequest.of(0, 10, Sort.by("createdAt").descending());
    when(userRepo.search(isNull(), any())).thenReturn(new PageImpl<>(List.of(bare), pr, 1));

    PaginatedDto<UserDto> result = service.list(null, 0, 10);

    UserDto dto = result.data().get(0);
    assertTrue(dto.organizationIds().isEmpty());
    assertTrue(dto.organizationNames().isEmpty());
    assertTrue(dto.roles().isEmpty());
  }

  @Test
  void getByIdReturnsDto() {
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));

    UserDto dto = service.getById(user.getId());

    assertEquals(user.getId(), dto.id());
  }

  @Test
  void getByIdThrowsWhenMissing() {
    UUID id = UUID.randomUUID();
    when(userRepo.findById(id)).thenReturn(Optional.empty());

    assertThrows(RuntimeException.class, () -> service.getById(id));
  }

  @Test
  void listScopesToOwnTenantForNonAdminNonAuditorRoles() {
    when(currentUser.isPrismaAdmin()).thenReturn(false);
    when(currentUser.organizationIds()).thenReturn(Set.of(tenant.getId()));
    PageRequest pr = PageRequest.of(0, 10, Sort.by("createdAt").descending());
    when(userRepo.searchByOrganizationIdIn(eq(Set.of(tenant.getId())), any(), any()))
        .thenReturn(new PageImpl<>(List.of(user), pr, 1));

    PaginatedDto<UserDto> result = service.list(null, 0, 10);

    assertEquals(1, result.total());
    verify(userRepo, never()).search(any(), any());
  }

  @Test
  void listReturnsEmptyForNonAdminWithoutTenant() {
    when(currentUser.isPrismaAdmin()).thenReturn(false);
    when(currentUser.organizationIds()).thenReturn(Set.of());

    PaginatedDto<UserDto> result = service.list(null, 0, 10);

    assertEquals(0, result.total());
    verify(userRepo, never()).searchByOrganizationIdIn(any(), any(), any());
  }

  @Test
  void listScopesToAuditedOrganizationsForAuditor() {
    when(currentUser.isPrismaAdmin()).thenReturn(false);
    when(currentUser.isAuditor()).thenReturn(true);
    when(currentUser.organizationIds()).thenReturn(Set.of(tenant.getId()));
    PageRequest pr = PageRequest.of(0, 10, Sort.by("createdAt").descending());
    when(userRepo.searchByOrganizationIdIn(eq(Set.of(tenant.getId())), any(), any()))
        .thenReturn(new PageImpl<>(List.of(user), pr, 1));

    PaginatedDto<UserDto> result = service.list(null, 0, 10);

    assertEquals(1, result.total());
  }

  @Test
  void getByIdAllowsViewingOwnRecordEvenOutsideTenant() {
    when(currentUser.isPrismaAdmin()).thenReturn(false);
    when(currentUser.currentUserId()).thenReturn(user.getId());
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));

    UserDto dto = service.getById(user.getId());

    assertEquals(user.getId(), dto.id());
  }

  @Test
  void getByIdDeniesAccessToUserOutsideTenant() {
    when(currentUser.isPrismaAdmin()).thenReturn(false);
    when(currentUser.isAuditor()).thenReturn(false);
    when(currentUser.currentUserId()).thenReturn(UUID.randomUUID());
    when(currentUser.organizationIds()).thenReturn(Set.of(UUID.randomUUID()));
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));

    assertThrows(
        org.springframework.security.access.AccessDeniedException.class,
        () -> service.getById(user.getId()));
  }

  @Test
  void createProvisionsUserInKeycloakAndPersistsWithRolesAndTenant() {
    when(userRepo.existsByEmail("new@test.com")).thenReturn(false);
    when(orgRepo.findById(tenant.getId())).thenReturn(Optional.of(tenant));
    when(orgRepo.findAllById(Set.of(tenant.getId()))).thenReturn(List.of(tenant));
    when(userRepo.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
    UUID keycloakId = UUID.randomUUID();
    when(keycloakAdmin.createUser(
            eq("new@test.com"), eq("N"), eq("L"), eq("Secreto123!"), eq(Set.of("AUDITOR"))))
        .thenReturn(keycloakId);

    CreateUserDto dto =
        new CreateUserDto(
            "new@test.com",
            "N",
            "L",
            tenant.getId(),
            Set.of("AUDITOR"),
            Set.of(tenant.getId()),
            "Secreto123!");
    UserDto result = service.create(dto);

    assertEquals("new@test.com", result.email());
    assertEquals(Set.of("AUDITOR"), result.roles());
    assertEquals(Set.of(tenant.getId()), result.organizationIds());
    assertTrue(result.enabled());
    assertTrue(result.canLogin());
    verify(userRepo, times(1)).save(argThat(u -> u.getOrganizations().contains(tenant)));
    verify(keycloakAdmin, times(1))
        .createUser("new@test.com", "N", "L", "Secreto123!", Set.of("AUDITOR"));
  }

  @Test
  void createThrowsWhenAuditorHasNoOrganizationsAssigned() {
    when(userRepo.existsByEmail("noorg@test.com")).thenReturn(false);

    CreateUserDto dto =
        new CreateUserDto(
            "noorg@test.com", "N", "L", null, Set.of("AUDITOR"), Set.of(), "Secreto123!");

    assertThrows(RuntimeException.class, () -> service.create(dto));
    verify(userRepo, never()).save(any());
    verify(keycloakAdmin, never()).createUser(any(), any(), any(), any(), any());
  }

  @Test
  void updateThrowsWhenAddingAuditorRoleWithoutOrganizations() {
    user.setOrganizations(new java.util.HashSet<>());
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));

    CreateUserDto dto =
        new CreateUserDto("u@test.com", "Jane", "Doe", null, Set.of("AUDITOR"), null);

    assertThrows(RuntimeException.class, () -> service.update(user.getId(), dto));
    verify(keycloakAdmin, never()).assignRealmRoles(any(), any());
  }

  // RF-USR-04: segregación de funciones -- un usuario no puede ser auditor y evaluador interno
  // a la vez (ni al crearse, ni al editarse para sumar el rol que le falta).
  @Test
  void createThrowsWhenAuditorAndInternalEvaluatorAssignedTogether() {
    when(userRepo.existsByEmail("dual@test.com")).thenReturn(false);
    when(orgRepo.findById(tenant.getId())).thenReturn(Optional.of(tenant));
    when(orgRepo.findAllById(Set.of(tenant.getId()))).thenReturn(List.of(tenant));

    CreateUserDto dto =
        new CreateUserDto(
            "dual@test.com",
            "N",
            "L",
            tenant.getId(),
            Set.of("AUDITOR", "INTERNAL_EVALUATOR"),
            Set.of(tenant.getId()),
            "Secreto123!");

    assertThrows(ConflictException.class, () -> service.create(dto));
    verify(userRepo, never()).save(any());
    verify(keycloakAdmin, never()).createUser(any(), any(), any(), any(), any());
  }

  @Test
  void updateThrowsWhenAddingAuditorRoleToExistingInternalEvaluator() {
    user.setRoles(new java.util.HashSet<>(Set.of(UserRole.INTERNAL_EVALUATOR)));
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));

    CreateUserDto dto =
        new CreateUserDto(
            "u@test.com", "Jane", "Doe", null, Set.of("INTERNAL_EVALUATOR", "AUDITOR"), null);

    assertThrows(ConflictException.class, () -> service.update(user.getId(), dto));
    verify(keycloakAdmin, never()).assignRealmRoles(any(), any());
  }

  @Test
  void updateAllowsChangingBetweenAuditorAndInternalEvaluatorSeparately() {
    user.setRoles(new java.util.HashSet<>(Set.of(UserRole.AUDITOR)));
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));

    CreateUserDto dto =
        new CreateUserDto("u@test.com", "Jane", "Doe", null, Set.of("INTERNAL_EVALUATOR"), null);

    UserDto result = service.update(user.getId(), dto);

    assertEquals(Set.of("INTERNAL_EVALUATOR"), result.roles());
  }

  @Test
  void createWithoutTenantPersistsUser() {
    when(userRepo.existsByEmail("solo@test.com")).thenReturn(false);
    when(userRepo.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
    when(keycloakAdmin.createUser(any(), any(), any(), any(), any())).thenReturn(UUID.randomUUID());

    CreateUserDto dto = new CreateUserDto("solo@test.com", "N", "L", null, null, "Secreto123!");
    UserDto result = service.create(dto);

    assertTrue(result.organizationIds().isEmpty());
    assertTrue(result.roles().isEmpty());
    verify(userRepo, times(1)).save(any(User.class));
  }

  @Test
  void createThrowsWhenEmailAlreadyExists() {
    when(userRepo.existsByEmail("dup@test.com")).thenReturn(true);

    CreateUserDto dto = new CreateUserDto("dup@test.com", "N", "L", null, null, "Secreto123!");

    assertThrows(RuntimeException.class, () -> service.create(dto));
    verify(keycloakAdmin, never()).createUser(any(), any(), any(), any(), any());
  }

  @Test
  void createThrowsWhenPasswordMissing() {
    when(userRepo.existsByEmail("nopass@test.com")).thenReturn(false);

    CreateUserDto dto = new CreateUserDto("nopass@test.com", "N", "L", null, null, null);

    assertThrows(RuntimeException.class, () -> service.create(dto));
    verify(userRepo, never()).save(any());
    verify(keycloakAdmin, never()).createUser(any(), any(), any(), any(), any());
  }

  @Test
  void createRollsBackWhenKeycloakProvisioningFails() {
    when(userRepo.existsByEmail("boom@test.com")).thenReturn(false);
    when(userRepo.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
    when(keycloakAdmin.createUser(any(), any(), any(), any(), any()))
        .thenThrow(new RuntimeException("keycloak caído"));

    CreateUserDto dto = new CreateUserDto("boom@test.com", "N", "L", null, null, "Secreto123!");

    assertThrows(RuntimeException.class, () -> service.create(dto));
    // El insert local sí se llamó (dentro de la transacción), pero @Transactional revierte todo
    // el método si createUser() lanza -- acá solo podemos verificar que se intentó, el rollback
    // en sí lo garantiza Spring, no este test unitario.
    verify(userRepo, times(1)).save(any(User.class));
  }

  @Test
  void updateSyncsProfileAndRolesWhenAlreadyProvisioned() {
    UUID keycloakId = UUID.randomUUID();
    user.setKeycloakId(keycloakId);
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));
    when(orgRepo.findAllById(Set.of(tenant.getId()))).thenReturn(List.of(tenant));

    CreateUserDto dto =
        new CreateUserDto(
            "upd@test.com", "Nuevo", "Apellido", tenant.getId(), Set.of("VIEWER"), null);
    UserDto result = service.update(user.getId(), dto);

    assertEquals("upd@test.com", result.email());
    assertEquals("Nuevo", result.firstName());
    assertEquals("Apellido", result.lastName());
    assertEquals(Set.of(tenant.getId()), result.organizationIds());
    assertTrue(result.canLogin());
    // El email nuevo (no el viejo) es lo que se le manda a Keycloak: ahí es también el username,
    // así que un cambio de email tiene que sincronizar los dos a la vez en la misma llamada.
    verify(keycloakAdmin, times(1))
        .updateProfile(keycloakId, "upd@test.com", "Nuevo", "Apellido", true);
    verify(keycloakAdmin, times(1)).assignRealmRoles(keycloakId, Set.of("VIEWER"));
    verify(keycloakAdmin, never()).setPermanentPassword(any(), any());
    verify(userRepo, never()).save(any());
  }

  @Test
  void updateKeepsEmailUnchangedWhenDtoSendsTheSameOne() {
    UUID keycloakId = UUID.randomUUID();
    user.setKeycloakId(keycloakId);
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));

    // Mismo email que ya tiene el usuario (u@test.com): no debería ni consultar existsByEmail
    // (chocaría consigo mismo) ni tratarlo como un cambio real.
    CreateUserDto dto = new CreateUserDto("u@test.com", "Jane", "Doe", null, null, null);
    UserDto result = service.update(user.getId(), dto);

    assertEquals("u@test.com", result.email());
    verify(userRepo, never()).existsByEmail(any());
  }

  @Test
  void updateThrowsWhenEmailAlreadyBelongsToAnotherUser() {
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));
    when(userRepo.existsByEmail("tomado@test.com")).thenReturn(true);

    CreateUserDto dto = new CreateUserDto("tomado@test.com", "Jane", "Doe", null, null, null);

    assertThrows(ConflictException.class, () -> service.update(user.getId(), dto));
    verify(keycloakAdmin, never()).updateProfile(any(), any(), any(), any(), anyBoolean());
  }

  @Test
  void updateSetsPermanentPasswordInKeycloakWhenProvided() {
    // No resetPassword() (temporary=true): un admin restableciendo la clave de un usuario ya
    // activo desde el panel espera que esa clave habilite el acceso de inmediato, sin que
    // Keycloak la descarte y lo obligue a elegir otra en el próximo login.
    UUID keycloakId = UUID.randomUUID();
    user.setKeycloakId(keycloakId);
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));

    CreateUserDto dto = new CreateUserDto("u@test.com", "Jane", "Doe", null, null, "NuevaClave1!");
    service.update(user.getId(), dto);

    verify(keycloakAdmin, times(1)).setPermanentPassword(keycloakId, "NuevaClave1!");
    verify(keycloakAdmin, never()).resetPassword(any(), any());
  }

  // ---- RF-AUTH-02: política de contraseñas ----

  @Test
  void createRejectsAPasswordEqualToTheEmail() {
    CreateUserDto dto =
        new CreateUserDto("ana.perez-1@test.com", "N", "L", null, null, "Ana.Perez-1@test.com");

    assertThrows(InvalidRequestException.class, () -> service.create(dto));

    verify(userRepo, never()).save(any());
    verify(keycloakAdmin, never()).createUser(any(), any(), any(), any(), any());
  }

  @Test
  void updateRejectsAPasswordEqualToTheNewEmail() {
    user.setKeycloakId(UUID.randomUUID());
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));

    CreateUserDto dto =
        new CreateUserDto(
            "ana.perez-1@test.com", "Jane", "Doe", null, null, "Ana.Perez-1@test.com");

    assertThrows(InvalidRequestException.class, () -> service.update(user.getId(), dto));

    verify(keycloakAdmin, never()).setPermanentPassword(any(), any());
    verify(keycloakAdmin, never()).updateProfile(any(), any(), any(), any(), anyBoolean());
  }

  @Test
  void updateChangesNothingInKeycloakWhenItRejectsThePassword() {
    UUID keycloakId = UUID.randomUUID();
    user.setKeycloakId(keycloakId);
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));
    doThrow(new InvalidRequestException("repetida"))
        .when(keycloakAdmin)
        .setPermanentPassword(keycloakId, "NuevaClave1!");

    assertThrows(
        InvalidRequestException.class, () -> service.update(user.getId(), passwordChange()));

    verify(keycloakAdmin, never()).updateProfile(any(), any(), any(), any(), anyBoolean());
    verify(keycloakAdmin, never()).assignRealmRoles(any(), any());
    verify(keycloakAdmin, never()).removeOtpCredentials(any());
  }

  // ---- PRI-233: el administrador desbloquea una cuenta ----

  @Test
  void unlockClearsTheFailuresOfALockedAccountAndAuditsIt() {
    UUID keycloakId = UUID.randomUUID();
    user.setKeycloakId(keycloakId);
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));
    when(keycloakAdmin.loginFailureStatus(keycloakId))
        .thenReturn(new KeycloakAdminClient.LoginFailureStatus(true, 10));

    assertTrue(service.unlock(user.getId()));

    verify(keycloakAdmin).clearLoginFailures(keycloakId);
    verify(auditLog)
        .record(eq("UNLOCK_USER"), eq("user:" + user.getId()), contains("\"wasLocked\":true"));
  }

  @Test
  void unlockAlsoClearsAnAccountWithFailuresThatIsNotLockedYet() {
    UUID keycloakId = UUID.randomUUID();
    user.setKeycloakId(keycloakId);
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));
    when(keycloakAdmin.loginFailureStatus(keycloakId))
        .thenReturn(new KeycloakAdminClient.LoginFailureStatus(false, 4));

    assertTrue(service.unlock(user.getId()));

    verify(keycloakAdmin).clearLoginFailures(keycloakId);
  }

  @Test
  void unlockOfAnAccountThatWasNotLockedChangesNothingAndSaysSo() {
    UUID keycloakId = UUID.randomUUID();
    user.setKeycloakId(keycloakId);
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));
    when(keycloakAdmin.loginFailureStatus(keycloakId))
        .thenReturn(new KeycloakAdminClient.LoginFailureStatus(false, 0));

    assertFalse(service.unlock(user.getId()));

    verify(keycloakAdmin, never()).clearLoginFailures(any());
    verify(auditLog)
        .record(eq("UNLOCK_USER"), eq("user:" + user.getId()), contains("\"wasLocked\":false"));
  }

  @Test
  void unlockOfAUserWithoutKeycloakAccountIsRejected() {
    user.setKeycloakId(null);
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));

    assertThrows(InvalidRequestException.class, () -> service.unlock(user.getId()));

    verify(keycloakAdmin, never()).loginFailureStatus(any());
    verify(auditLog, never()).record(eq("UNLOCK_USER"), any(), any());
  }

  @Test
  void unlockOfAMissingUserIsNotFound() {
    UUID id = UUID.randomUUID();
    when(userRepo.findById(id)).thenReturn(Optional.empty());

    assertThrows(ResourceNotFoundException.class, () -> service.unlock(id));
  }

  @Test
  void unlockDoesNotHideKeycloakErrors() {
    UUID keycloakId = UUID.randomUUID();
    user.setKeycloakId(keycloakId);
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));
    when(keycloakAdmin.loginFailureStatus(keycloakId))
        .thenReturn(new KeycloakAdminClient.LoginFailureStatus(true, 10));
    doThrow(new RuntimeException("Keycloak caído"))
        .when(keycloakAdmin)
        .clearLoginFailures(keycloakId);

    assertThrows(RuntimeException.class, () -> service.unlock(user.getId()));

    verify(auditLog, never()).record(eq("UNLOCK_USER"), any(), any());
  }

  // ---- PRI-365: el admin que restablece una contraseña le quita el MFA al usuario ----

  private CreateUserDto passwordChange() {
    return new CreateUserDto("u@test.com", "Jane", "Doe", null, null, "NuevaClave1!");
  }

  @Test
  void adminResettingAnotherUsersPasswordRemovesTheirMfaAndAuditsIt() {
    UUID keycloakId = UUID.randomUUID();
    user.setKeycloakId(keycloakId);
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));
    when(keycloakAdmin.removeOtpCredentials(keycloakId)).thenReturn(2);

    service.update(user.getId(), passwordChange());

    var order = inOrder(keycloakAdmin);
    order.verify(keycloakAdmin).setPermanentPassword(keycloakId, "NuevaClave1!");
    order.verify(keycloakAdmin).removeOtpCredentials(keycloakId);
    verify(auditLog)
        .record(eq("REMOVE_MFA"), eq("user:" + user.getId()), contains("\"removedCredentials\":2"));
  }

  @Test
  void noMfaAuditWhenTheUserHadNoMfa() {
    UUID keycloakId = UUID.randomUUID();
    user.setKeycloakId(keycloakId);
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));
    when(keycloakAdmin.removeOtpCredentials(keycloakId)).thenReturn(0);

    service.update(user.getId(), passwordChange());

    verify(keycloakAdmin).removeOtpCredentials(keycloakId);
    verify(auditLog, never()).record(eq("REMOVE_MFA"), any(), any());
  }

  @Test
  void mfaIsNotRemovedWhenThePasswordIsNotChanged() {
    UUID keycloakId = UUID.randomUUID();
    user.setKeycloakId(keycloakId);
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));

    service.update(user.getId(), new CreateUserDto("u@test.com", "Jane", "Doe", null, null, null));

    verify(keycloakAdmin, never()).removeOtpCredentials(any());
  }

  @Test
  void orgResponsibleResettingAPasswordDoesNotTouchTheMfa() {
    UUID keycloakId = UUID.randomUUID();
    user.setKeycloakId(keycloakId);
    user.setOrganizations(Set.of(tenant));
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));
    when(currentUser.isPrismaAdmin()).thenReturn(false);
    actingAs(storedActor(UserRole.ORG_RESPONSIBLE, tenant));
    when(currentUser.currentTenantId()).thenReturn(tenant.getId());
    when(currentUser.organizationIds()).thenReturn(Set.of(tenant.getId()));

    service.update(user.getId(), passwordChange());

    verify(keycloakAdmin).setPermanentPassword(keycloakId, "NuevaClave1!");
    verify(keycloakAdmin, never()).removeOtpCredentials(any());
  }

  @Test
  void adminEditingTheirOwnAccountKeepsTheirMfa() {
    UUID keycloakId = UUID.randomUUID();
    user.setKeycloakId(keycloakId);
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));
    user.setRoles(new java.util.HashSet<>(Set.of(UserRole.PRISMA_ADMIN)));
    actingAs(user);

    service.update(
        user.getId(),
        new CreateUserDto(
            "u@test.com", "Jane", "Doe", null, Set.of("PRISMA_ADMIN"), "NuevaClave1!"));

    verify(keycloakAdmin).setPermanentPassword(keycloakId, "NuevaClave1!");
    verify(keycloakAdmin, never()).removeOtpCredentials(any());
  }

  @Test
  void keycloakFailureRemovingMfaPropagatesSoTheAdminKnows() {
    UUID keycloakId = UUID.randomUUID();
    user.setKeycloakId(keycloakId);
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));
    when(keycloakAdmin.removeOtpCredentials(keycloakId))
        .thenThrow(new IllegalStateException("keycloak caído"));

    assertThrows(IllegalStateException.class, () -> service.update(user.getId(), passwordChange()));
    verify(auditLog, never()).record(eq("REMOVE_MFA"), any(), any());
  }

  @Test
  void updateSelfHealsProvisioningWhenMissingAndPasswordProvided() {
    // Usuario creado antes de este fix (o cuya creación en Keycloak falló en su momento):
    // keycloakId es null. Si el admin le fija una contraseña ahora, debe provisionarse recién acá.
    assertNull(user.getKeycloakId());
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));
    UUID newKeycloakId = UUID.randomUUID();
    when(keycloakAdmin.createUser("u@test.com", "Jane", "Doe", "Rescate123!", Set.of("VIEWER")))
        .thenReturn(newKeycloakId);

    CreateUserDto dto =
        new CreateUserDto("u@test.com", "Jane", "Doe", null, Set.of("VIEWER"), "Rescate123!");
    UserDto result = service.update(user.getId(), dto);

    assertTrue(result.canLogin());
    verify(keycloakAdmin, times(1))
        .createUser("u@test.com", "Jane", "Doe", "Rescate123!", Set.of("VIEWER"));
    verify(keycloakAdmin, never()).updateProfile(any(), any(), any(), any(), anyBoolean());
  }

  @Test
  void updateWithoutPasswordLeavesUnprovisionedUserUnprovisioned() {
    assertNull(user.getKeycloakId());
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));

    CreateUserDto dto =
        new CreateUserDto("u@test.com", "Jane", "Doe", null, Set.of("VIEWER"), null);
    UserDto result = service.update(user.getId(), dto);

    assertFalse(result.canLogin());
    verify(keycloakAdmin, never()).createUser(any(), any(), any(), any(), any());
  }

  @Test
  void updateThrowsWhenMissing() {
    UUID id = UUID.randomUUID();
    when(userRepo.findById(id)).thenReturn(Optional.empty());

    CreateUserDto dto = new CreateUserDto("x@test.com", "N", "L", null, null, null);

    assertThrows(RuntimeException.class, () -> service.update(id, dto));
  }

  @Test
  void deleteRemovesUserAndKeycloakAccount() {
    UUID keycloakId = UUID.randomUUID();
    user.setKeycloakId(keycloakId);
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));

    service.delete(user.getId());

    verify(keycloakAdmin, times(1)).deleteUser(keycloakId);
    verify(userRepo, times(1)).delete(user);
  }

  @Test
  void deleteIsBlockedWhenUserHasDependentDataAndNeverTouchesKeycloak() {
    // El chequeo va ANTES de borrar en Keycloak: si no, la cuenta de Keycloak se perdería aunque la
    // base rechace el borrado por la FK (y el rollback no la restaura).
    user.setKeycloakId(UUID.randomUUID());
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));
    when(userRepo.countEvaluationsCreatedBy(user.getId())).thenReturn(2L);
    when(userRepo.countEvidenceUploadedBy(user.getId())).thenReturn(1L);

    uy.edu.prisma.domain.exception.ConflictException ex =
        assertThrows(
            uy.edu.prisma.domain.exception.ConflictException.class,
            () -> service.delete(user.getId()));

    assertTrue(ex.getMessage().contains("2 evaluaciones creadas"));
    assertTrue(ex.getMessage().contains("1 evidencias subidas"));
    assertTrue(ex.getMessage().contains("Deshabilítelo"));
    verify(keycloakAdmin, never()).deleteUser(any());
    verify(userRepo, never()).delete(any());
    verify(auditLog, never()).record(eq("DELETE"), any(), any());
  }

  @Test
  void deleteIsBlockedWhenUserIsResponsibleOfAnOrganization() {
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));
    when(userRepo.countOrganizationsResponsibleFor(user.getId())).thenReturn(1L);

    assertThrows(
        uy.edu.prisma.domain.exception.ConflictException.class, () -> service.delete(user.getId()));
    verify(userRepo, never()).delete(any());
  }

  @Test
  void deleteIsBlockedByResponsesAndAuditObservations() {
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));
    when(userRepo.countResponsesBy(user.getId())).thenReturn(5L);
    when(userRepo.countAuditObservationsBy(user.getId())).thenReturn(3L);

    uy.edu.prisma.domain.exception.ConflictException ex =
        assertThrows(
            uy.edu.prisma.domain.exception.ConflictException.class,
            () -> service.delete(user.getId()));
    assertTrue(ex.getMessage().contains("5 respuestas de evaluación"));
    assertTrue(ex.getMessage().contains("3 observaciones de auditoría"));
  }

  @Test
  void deleteSkipsKeycloakWhenNeverProvisioned() {
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));

    service.delete(user.getId());

    verify(keycloakAdmin, never()).deleteUser(any());
    verify(userRepo, times(1)).delete(user);
  }

  @Test
  void deleteThrowsWhenMissing() {
    UUID id = UUID.randomUUID();
    when(userRepo.findById(id)).thenReturn(Optional.empty());

    assertThrows(RuntimeException.class, () -> service.delete(id));
  }

  @Test
  void deleteRejectsDeletingYourOwnAccount() {
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));
    when(currentUser.currentUserId()).thenReturn(user.getId());

    assertThrows(
        uy.edu.prisma.domain.exception.InvalidRequestException.class,
        () -> service.delete(user.getId()));
    verify(userRepo, never()).delete(any());
    verify(keycloakAdmin, never()).deleteUser(any());
  }

  @Test
  void deleteRejectsDeletingTheGlobalSystemAdmin() {
    UUID systemAdminId = UUID.fromString("b0000000-0000-0000-0000-000000000001");
    User systemAdmin =
        User.builder()
            .id(systemAdminId)
            .email("admin@prisma.local")
            .firstName("Admin")
            .lastName("PRISMA")
            .roles(Set.of(UserRole.PRISMA_ADMIN))
            .build();
    when(userRepo.findById(systemAdminId)).thenReturn(Optional.of(systemAdmin));
    // Lo pide OTRO admin, no el propio administrador global -- confirma que la protección es
    // independiente de la de "no podés borrarte a vos mismo".
    when(currentUser.currentUserId()).thenReturn(UUID.randomUUID());

    assertThrows(
        uy.edu.prisma.domain.exception.InvalidRequestException.class,
        () -> service.delete(systemAdminId));
    verify(userRepo, never()).delete(any());
  }

  // --- Habilitar/deshabilitar (sin borrar, ver el comentario en el campo "enabled" de
  // CreateUserDto) --------------------------------------------------------------------------

  @Test
  void updateDisablesUserAndSyncsToKeycloak() {
    UUID keycloakId = UUID.randomUUID();
    user.setKeycloakId(keycloakId);
    user.setEnabled(true);
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));

    CreateUserDto dto =
        new CreateUserDto("u@test.com", "Jane", "Doe", null, null, Set.of(), null, false);
    UserDto result = service.update(user.getId(), dto);

    assertFalse(result.enabled());
    verify(keycloakAdmin, times(1)).updateProfile(keycloakId, "u@test.com", "Jane", "Doe", false);
  }

  @Test
  void updateReEnablesUser() {
    UUID keycloakId = UUID.randomUUID();
    user.setKeycloakId(keycloakId);
    user.setEnabled(false);
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));

    CreateUserDto dto =
        new CreateUserDto("u@test.com", "Jane", "Doe", null, null, Set.of(), null, true);
    UserDto result = service.update(user.getId(), dto);

    assertTrue(result.enabled());
    verify(keycloakAdmin, times(1)).updateProfile(keycloakId, "u@test.com", "Jane", "Doe", true);
  }

  @Test
  void updateLeavesEnabledUnchangedWhenDtoOmitsIt() {
    user.setEnabled(false);
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));

    // Firma de compat (sin "enabled"): un cliente viejo no debería poder reactivar sin querer a
    // un usuario que un admin deshabilitó a propósito.
    CreateUserDto dto = new CreateUserDto("u@test.com", "Jane", "Doe", null, null, null);
    UserDto result = service.update(user.getId(), dto);

    assertFalse(result.enabled());
  }

  @Test
  void updateRejectsDisablingYourOwnAccount() {
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));
    when(currentUser.currentUserId()).thenReturn(user.getId());

    CreateUserDto dto =
        new CreateUserDto("u@test.com", "Jane", "Doe", null, null, Set.of(), null, false);

    assertThrows(InvalidRequestException.class, () -> service.update(user.getId(), dto));
    verify(keycloakAdmin, never()).updateProfile(any(), any(), any(), any(), anyBoolean());
  }

  @Test
  void updateRejectsDisablingTheGlobalSystemAdmin() {
    UUID systemAdminId = UUID.fromString("b0000000-0000-0000-0000-000000000001");
    User systemAdmin =
        User.builder()
            .id(systemAdminId)
            .email("admin@prisma.local")
            .firstName("Admin")
            .lastName("PRISMA")
            .roles(Set.of(UserRole.PRISMA_ADMIN))
            .build();
    when(userRepo.findById(systemAdminId)).thenReturn(Optional.of(systemAdmin));
    when(currentUser.currentUserId()).thenReturn(UUID.randomUUID());

    CreateUserDto dto =
        new CreateUserDto(
            "admin@prisma.local", "Admin", "PRISMA", null, null, Set.of(), null, false);

    assertThrows(InvalidRequestException.class, () -> service.update(systemAdminId, dto));
  }

  // --- Cuenta semilla del sistema -------------------------------------------------------------

  private static final UUID SEED_ID = UUID.fromString("b0000000-0000-0000-0000-000000000001");

  private User seedAccount(UUID actorId) {
    User seed =
        User.builder()
            .id(SEED_ID)
            .keycloakId(UUID.randomUUID())
            .email("admin@prisma.local")
            .firstName("Admin")
            .lastName("PRISMA")
            .enabled(true)
            .roles(Set.of(UserRole.PRISMA_ADMIN))
            .build();
    when(userRepo.findById(SEED_ID)).thenReturn(Optional.of(seed));
    when(currentUser.currentUserId()).thenReturn(actorId);
    return seed;
  }

  private static CreateUserDto seedUpdate(
      String email, String firstName, Set<String> roles, String password) {
    return new CreateUserDto(email, firstName, "PRISMA", null, roles, password, null);
  }

  private void assertSeedUpdateRejected(CreateUserDto dto, String expectedInMessage) {
    InvalidRequestException error =
        assertThrows(InvalidRequestException.class, () -> service.update(SEED_ID, dto));

    assertTrue(error.getMessage().contains(expectedInMessage), error.getMessage());
    verifyNoInteractions(keycloakAdmin, passwordHasher, auditLog);
  }

  @Test
  void updateRejectsAnotherAdminEditingTheSeedAccount() {
    User seed = seedAccount(UUID.randomUUID());

    assertSeedUpdateRejected(
        seedUpdate("admin@prisma.local", "Otro", Set.of("PRISMA_ADMIN"), null),
        "solo los puede editar su propia cuenta");
    assertEquals("Admin", seed.getFirstName());
  }

  @Test
  void updateRejectsAnotherAdminResettingTheSeedPassword() {
    seedAccount(UUID.randomUUID());

    assertSeedUpdateRejected(
        seedUpdate("admin@prisma.local", "Admin", Set.of("PRISMA_ADMIN"), "OtraClave1234!"),
        "solo los puede editar su propia cuenta");
  }

  @Test
  void updateRejectsEditingTheSeedAccountWhenTheActorCannotBeIdentified() {
    seedAccount(null);

    assertSeedUpdateRejected(
        seedUpdate("admin@prisma.local", "Admin", Set.of("PRISMA_ADMIN"), null),
        "solo los puede editar su propia cuenta");
  }

  @Test
  void updateRejectsTheSeedAccountChangingItsEmail() {
    User seed = seedAccount(SEED_ID);

    assertSeedUpdateRejected(
        seedUpdate("otro@prisma.local", "Admin", Set.of("PRISMA_ADMIN"), null), "correo");
    assertEquals("admin@prisma.local", seed.getEmail());
  }

  @Test
  void updateRejectsTheSeedAccountRemovingItsAdminRole() {
    User seed = seedAccount(SEED_ID);

    assertSeedUpdateRejected(
        seedUpdate("admin@prisma.local", "Admin", Set.of("VIEWER"), null), "rol de administrador");
    assertSeedUpdateRejected(
        seedUpdate("admin@prisma.local", "Admin", Set.of(), null), "rol de administrador");
    assertEquals(Set.of(UserRole.PRISMA_ADMIN), seed.getRoles());
  }

  @Test
  void updateRejectsTheSeedAccountDisablingItself() {
    seedAccount(SEED_ID);

    CreateUserDto dto =
        new CreateUserDto(
            "admin@prisma.local", "Admin", "PRISMA", null, Set.of("PRISMA_ADMIN"), null, false);

    assertThrows(InvalidRequestException.class, () -> service.update(SEED_ID, dto));
  }

  @Test
  void deleteRejectsTheSeedAccountDeletingItself() {
    seedAccount(SEED_ID);

    assertThrows(InvalidRequestException.class, () -> service.delete(SEED_ID));
    verify(userRepo, never()).delete(any());
  }

  @Test
  void theSeedAccountCanEditItsOwnNameAndPassword() {
    User seed = seedAccount(SEED_ID);

    UserDto result =
        service.update(
            SEED_ID,
            seedUpdate("ADMIN@prisma.local", "Ana", Set.of("PRISMA_ADMIN"), "OtraClave1234!"));

    assertEquals("Ana", result.firstName());
    assertEquals("admin@prisma.local", seed.getEmail());
    assertTrue(result.systemAccount());
    assertTrue(result.ownAccount());
    verify(keycloakAdmin).setPermanentPassword(seed.getKeycloakId(), "OtraClave1234!");
  }

  @Test
  void listMarksTheSeedAccountAndTheCallersOwnAccount() {
    User seed = seedAccount(user.getId());
    PageRequest pr = PageRequest.of(0, 10, Sort.by("createdAt").descending());
    when(userRepo.search(any(), any())).thenReturn(new PageImpl<>(List.of(seed, user), pr, 2));

    List<UserDto> result = service.list(null, 0, 10).data();

    assertTrue(result.get(0).systemAccount());
    assertFalse(result.get(0).ownAccount());
    assertFalse(result.get(1).systemAccount());
    assertTrue(result.get(1).ownAccount());
  }

  @Test
  void createWithEnabledFalseSyncsDisabledToKeycloak() {
    when(userRepo.existsByEmail("new@test.com")).thenReturn(false);
    when(orgRepo.findAllById(Set.of(tenant.getId()))).thenReturn(List.of(tenant));
    when(userRepo.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
    UUID keycloakId = UUID.randomUUID();
    when(keycloakAdmin.createUser(eq("new@test.com"), any(), any(), any(), any()))
        .thenReturn(keycloakId);

    // VIEWER exige exactamente una organización (ver UserService.validateOrganizationsForRoles).
    CreateUserDto dto =
        new CreateUserDto(
            "new@test.com",
            "New",
            "User",
            tenant.getId(),
            Set.of("VIEWER"),
            Set.of(),
            "Pass1234!",
            false);
    UserDto result = service.create(dto);

    assertFalse(result.enabled());
    // createUser() en Keycloak siempre nace habilitado -- hace falta un segundo llamado para
    // sincronizar que en realidad se lo pidió deshabilitado desde el alta.
    verify(keycloakAdmin, times(1)).updateProfile(keycloakId, "new@test.com", "New", "User", false);
  }

  // --- ORG_RESPONSIBLE como "administrador" de su propia organización -----------------------

  @Test
  void createAsOrgAdminForcesOwnOrganizationWhenDtoOmitsIt() {
    when(currentUser.isPrismaAdmin()).thenReturn(false);
    actingAs(storedActor(UserRole.ORG_RESPONSIBLE, tenant));
    when(currentUser.currentTenantId()).thenReturn(tenant.getId());
    when(currentUser.organizationIds()).thenReturn(Set.of(tenant.getId()));
    when(userRepo.existsByEmail("new@test.com")).thenReturn(false);
    when(orgRepo.findAllById(Set.of(tenant.getId()))).thenReturn(List.of(tenant));
    when(userRepo.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
    when(keycloakAdmin.createUser(any(), any(), any(), any(), any())).thenReturn(UUID.randomUUID());

    CreateUserDto dto =
        new CreateUserDto("new@test.com", "N", "L", null, Set.of("VIEWER"), null, "Secreto123!");
    UserDto result = service.create(dto);

    assertEquals(Set.of(tenant.getId()), result.organizationIds());
  }

  @Test
  void createAsOrgAdminRejectsAssigningAnotherOrganization() {
    UUID otherOrgId = UUID.randomUUID();
    when(currentUser.isPrismaAdmin()).thenReturn(false);
    actingAs(storedActor(UserRole.ORG_RESPONSIBLE, tenant));
    when(currentUser.currentTenantId()).thenReturn(tenant.getId());
    when(currentUser.organizationIds()).thenReturn(Set.of(tenant.getId()));
    when(userRepo.existsByEmail("new@test.com")).thenReturn(false);

    CreateUserDto dto =
        new CreateUserDto(
            "new@test.com", "N", "L", otherOrgId, Set.of("VIEWER"), null, "Secreto123!");

    assertThrows(
        org.springframework.security.access.AccessDeniedException.class, () -> service.create(dto));
    verify(userRepo, never()).save(any());
  }

  @Test
  void createAsOrgAdminCannotCreateAGeneralEvaluator() {
    // Sin organizaciones, un INTERNAL_EVALUATOR es "general" (accede a todas). Un ORG_RESPONSIBLE
    // siempre crea dentro de SU organización: no puede otorgar ese alcance global.
    when(currentUser.isPrismaAdmin()).thenReturn(false);
    actingAs(storedActor(UserRole.ORG_RESPONSIBLE, tenant));
    when(currentUser.currentTenantId()).thenReturn(tenant.getId());
    when(currentUser.organizationIds()).thenReturn(Set.of(tenant.getId()));
    when(userRepo.existsByEmail("ev@test.com")).thenReturn(false);
    when(orgRepo.findAllById(Set.of(tenant.getId()))).thenReturn(List.of(tenant));
    when(userRepo.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
    when(keycloakAdmin.createUser(any(), any(), any(), any(), any())).thenReturn(UUID.randomUUID());

    UserDto result =
        service.create(
            new CreateUserDto(
                "ev@test.com",
                "Eva",
                "Luador",
                null,
                Set.of("INTERNAL_EVALUATOR"),
                null,
                "Secreto123!"));

    assertEquals(Set.of(tenant.getId()), result.organizationIds());
  }

  @Test
  void createAsOrgAdminRejectsGrantingPlatformAdminRole() {
    when(currentUser.isPrismaAdmin()).thenReturn(false);
    actingAs(storedActor(UserRole.ORG_RESPONSIBLE, tenant));
    when(currentUser.currentTenantId()).thenReturn(tenant.getId());
    when(currentUser.organizationIds()).thenReturn(Set.of(tenant.getId()));
    when(userRepo.existsByEmail("new@test.com")).thenReturn(false);

    CreateUserDto dto =
        new CreateUserDto(
            "new@test.com", "N", "L", null, Set.of("PRISMA_ADMIN"), null, "Secreto123!");

    assertThrows(
        org.springframework.security.access.AccessDeniedException.class, () -> service.create(dto));
    verify(userRepo, never()).save(any());
    verify(keycloakAdmin, never()).createUser(any(), any(), any(), any(), any());
  }

  @Test
  void createAsOrgAdminRejectsAuditingAnotherOrganization() {
    UUID otherOrgId = UUID.randomUUID();
    when(currentUser.isPrismaAdmin()).thenReturn(false);
    actingAs(storedActor(UserRole.ORG_RESPONSIBLE, tenant));
    when(currentUser.currentTenantId()).thenReturn(tenant.getId());
    when(currentUser.organizationIds()).thenReturn(Set.of(tenant.getId()));
    when(userRepo.existsByEmail("new@test.com")).thenReturn(false);

    CreateUserDto dto =
        new CreateUserDto(
            "new@test.com", "N", "L", null, Set.of("AUDITOR"), Set.of(otherOrgId), "Secreto123!");

    assertThrows(
        org.springframework.security.access.AccessDeniedException.class, () -> service.create(dto));
    verify(userRepo, never()).save(any());
  }

  @Test
  void createAsOrgAdminWithoutOwnTenantIsRejected() {
    // Estado inválido en la práctica (ORG_RESPONSIBLE siempre debería tener tenant), pero si
    // llegara a pasar no debe terminar creando un usuario sin organización asignada.
    when(currentUser.isPrismaAdmin()).thenReturn(false);
    actingAs(storedActor(UserRole.ORG_RESPONSIBLE, tenant));
    when(currentUser.currentTenantId()).thenReturn(null);
    when(userRepo.existsByEmail("new@test.com")).thenReturn(false);
    doThrow(new org.springframework.security.access.AccessDeniedException("no"))
        .when(currentUser)
        .assertOrganizationAccess(null);

    CreateUserDto dto =
        new CreateUserDto("new@test.com", "N", "L", null, Set.of("VIEWER"), null, "Secreto123!");

    assertThrows(
        org.springframework.security.access.AccessDeniedException.class, () -> service.create(dto));
    verify(userRepo, never()).save(any());
  }

  @Test
  void updateAsOrgAdminRejectsUserFromAnotherTenant() {
    Organization otherOrg = Organization.builder().id(UUID.randomUUID()).name("Otra").build();
    user.setOrganizations(new java.util.HashSet<>(Set.of(otherOrg)));
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));
    when(currentUser.isPrismaAdmin()).thenReturn(false);
    actingAs(storedActor(UserRole.ORG_RESPONSIBLE, tenant));
    when(currentUser.currentTenantId()).thenReturn(tenant.getId());
    when(currentUser.organizationIds()).thenReturn(Set.of(tenant.getId()));
    doThrow(new org.springframework.security.access.AccessDeniedException("no"))
        .when(currentUser)
        .assertOrganizationAccess(otherOrg.getId());

    CreateUserDto dto = new CreateUserDto("u@test.com", "Jane", "Doe", null, null, null);

    assertThrows(
        org.springframework.security.access.AccessDeniedException.class,
        () -> service.update(user.getId(), dto));
    verify(keycloakAdmin, never()).updateProfile(any(), any(), any(), any(), anyBoolean());
  }

  @Test
  void updateAsOrgAdminRejectsMovingUserToAnotherTenant() {
    user.setOrganizations(new java.util.HashSet<>(Set.of(tenant)));
    UUID otherOrgId = UUID.randomUUID();
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));
    when(currentUser.isPrismaAdmin()).thenReturn(false);
    actingAs(storedActor(UserRole.ORG_RESPONSIBLE, tenant));
    when(currentUser.currentTenantId()).thenReturn(tenant.getId());
    when(currentUser.organizationIds()).thenReturn(Set.of(tenant.getId()));

    CreateUserDto dto = new CreateUserDto("u@test.com", "Jane", "Doe", otherOrgId, null, null);

    assertThrows(
        org.springframework.security.access.AccessDeniedException.class,
        () -> service.update(user.getId(), dto));
  }

  @Test
  void updateAsOrgAdminRejectsGrantingPlatformAdminRole() {
    user.setOrganizations(new java.util.HashSet<>(Set.of(tenant)));
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));
    when(currentUser.isPrismaAdmin()).thenReturn(false);
    actingAs(storedActor(UserRole.ORG_RESPONSIBLE, tenant));
    when(currentUser.currentTenantId()).thenReturn(tenant.getId());
    when(currentUser.organizationIds()).thenReturn(Set.of(tenant.getId()));

    CreateUserDto dto =
        new CreateUserDto("u@test.com", "Jane", "Doe", null, Set.of("PRISMA_ADMIN"), null);

    assertThrows(
        org.springframework.security.access.AccessDeniedException.class,
        () -> service.update(user.getId(), dto));
  }

  @Test
  void updateAsOrgAdminAllowsEditingOwnTenantUser() {
    user.setOrganizations(new java.util.HashSet<>(Set.of(tenant)));
    UUID keycloakId = UUID.randomUUID();
    user.setKeycloakId(keycloakId);
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));
    when(currentUser.isPrismaAdmin()).thenReturn(false);
    actingAs(storedActor(UserRole.ORG_RESPONSIBLE, tenant));
    when(currentUser.currentTenantId()).thenReturn(tenant.getId());
    when(currentUser.organizationIds()).thenReturn(Set.of(tenant.getId()));

    CreateUserDto dto =
        new CreateUserDto("u@test.com", "Jane", "Doe", tenant.getId(), Set.of("VIEWER"), null);
    UserDto result = service.update(user.getId(), dto);

    assertEquals(Set.of("VIEWER"), result.roles());
    verify(keycloakAdmin, times(1)).assignRealmRoles(keycloakId, Set.of("VIEWER"));
  }

  @Test
  void deleteAsOrgAdminRejectsUserFromAnotherTenant() {
    Organization otherOrg = Organization.builder().id(UUID.randomUUID()).name("Otra").build();
    user.setOrganizations(new java.util.HashSet<>(Set.of(otherOrg)));
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));
    when(currentUser.isPrismaAdmin()).thenReturn(false);
    actingAs(storedActor(UserRole.ORG_RESPONSIBLE, tenant));
    when(currentUser.currentTenantId()).thenReturn(tenant.getId());
    when(currentUser.organizationIds()).thenReturn(Set.of(tenant.getId()));
    doThrow(new org.springframework.security.access.AccessDeniedException("no"))
        .when(currentUser)
        .assertOrganizationAccess(otherOrg.getId());

    assertThrows(
        org.springframework.security.access.AccessDeniedException.class,
        () -> service.delete(user.getId()));
    verify(userRepo, never()).delete(any());
  }

  @Test
  void deleteAsOrgAdminAllowsDeletingOwnTenantUser() {
    user.setOrganizations(new java.util.HashSet<>(Set.of(tenant)));
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));
    when(currentUser.isPrismaAdmin()).thenReturn(false);
    actingAs(storedActor(UserRole.ORG_RESPONSIBLE, tenant));
    when(currentUser.currentTenantId()).thenReturn(tenant.getId());
    when(currentUser.organizationIds()).thenReturn(Set.of(tenant.getId()));

    service.delete(user.getId());

    verify(userRepo, times(1)).delete(user);
  }

  // --- Organizaciones por rol (I7 / C7, camino B: membresia M:N) -----------------------------

  private Organization org(String name) {
    return Organization.builder().id(UUID.randomUUID()).name(name).enabled(true).build();
  }

  private UserDto createWith(Set<String> roles, Set<UUID> orgIds, List<Organization> resolved) {
    when(userRepo.existsByEmail(any())).thenReturn(false);
    when(orgRepo.findAllById(any())).thenReturn(resolved);
    when(userRepo.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
    when(keycloakAdmin.createUser(any(), any(), any(), any(), any())).thenReturn(UUID.randomUUID());
    return service.create(
        new CreateUserDto("x@test.com", "Ana", "Perez", orgIds, roles, "Secreto123!", null));
  }

  @Test
  void createRejectsAssigningAnInactiveOrganization() {
    Organization inactive = org("Vieja");
    inactive.setEnabled(false);

    uy.edu.prisma.domain.exception.InvalidRequestException ex =
        assertThrows(
            uy.edu.prisma.domain.exception.InvalidRequestException.class,
            () -> createWith(Set.of("VIEWER"), Set.of(inactive.getId()), List.of(inactive)));

    assertTrue(ex.getMessage().contains("inactiva"));
    verify(userRepo, never()).save(any());
    verify(keycloakAdmin, never()).createUser(any(), any(), any(), any(), any());
  }

  @Test
  void updateRejectsAddingAnInactiveOrganizationButKeepsExistingOnes() {
    Organization inactive = org("Vieja");
    inactive.setEnabled(false);
    user.setRoles(Set.of(UserRole.INTERNAL_EVALUATOR));
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));
    when(orgRepo.findAllById(any())).thenReturn(List.of(tenant, inactive));

    // Sumar una inactiva: rechazado.
    assertThrows(
        uy.edu.prisma.domain.exception.InvalidRequestException.class,
        () ->
            service.update(
                user.getId(),
                new CreateUserDto(
                    "u@test.com",
                    "Jane",
                    "Doe",
                    Set.of(tenant.getId(), inactive.getId()),
                    Set.of("INTERNAL_EVALUATOR"),
                    null,
                    null)));

    // Pero si ya la tenía (quedó inactiva después), seguir en ella no es un error.
    user.setOrganizations(new java.util.HashSet<>(Set.of(tenant, inactive)));
    UserDto result =
        service.update(
            user.getId(),
            new CreateUserDto(
                "u@test.com",
                "Jane",
                "Doe",
                Set.of(tenant.getId(), inactive.getId()),
                Set.of("INTERNAL_EVALUATOR"),
                null,
                null));
    assertEquals(Set.of(tenant.getId(), inactive.getId()), result.organizationIds());
  }

  @Test
  void adminCanBeCreatedWithoutAnyOrganization() {
    UserDto result = createWith(Set.of("PRISMA_ADMIN"), null, List.of());

    assertTrue(result.organizationIds().isEmpty());
  }

  @Test
  void generalEvaluatorCanBeCreatedWithoutOrganizationsByAdmin() {
    UserDto result = createWith(Set.of("INTERNAL_EVALUATOR"), Set.of(), List.of());

    assertTrue(result.organizationIds().isEmpty());
    assertEquals(Set.of("INTERNAL_EVALUATOR"), result.roles());
  }

  @Test
  void evaluatorCanBeCreatedWithSeveralOrganizations() {
    Organization a = org("A");
    Organization b = org("B");

    UserDto result =
        createWith(Set.of("INTERNAL_EVALUATOR"), Set.of(a.getId(), b.getId()), List.of(a, b));

    assertEquals(Set.of(a.getId(), b.getId()), result.organizationIds());
    assertEquals(List.of("A", "B"), result.organizationNames());
  }

  @Test
  void auditorCanBeCreatedWithSeveralOrganizations() {
    Organization a = org("A");
    Organization b = org("B");

    UserDto result = createWith(Set.of("AUDITOR"), Set.of(a.getId(), b.getId()), List.of(a, b));

    assertEquals(Set.of(a.getId(), b.getId()), result.organizationIds());
  }

  @Test
  void responsibleAndViewerRequireExactlyOneOrganization() {
    Organization a = org("A");
    Organization b = org("B");
    for (String role : List.of("ORG_RESPONSIBLE", "VIEWER")) {
      assertThrows(
          uy.edu.prisma.domain.exception.InvalidRequestException.class,
          () -> createWith(Set.of(role), Set.of(), List.of()),
          role + " sin organizacion");
      assertThrows(
          uy.edu.prisma.domain.exception.InvalidRequestException.class,
          () -> createWith(Set.of(role), Set.of(a.getId(), b.getId()), List.of(a, b)),
          role + " con dos organizaciones");
      assertEquals(
          Set.of(a.getId()),
          createWith(Set.of(role), Set.of(a.getId()), List.of(a)).organizationIds());
    }
  }

  @Test
  void adminRoleWinsOverTheOtherRolesOrganizationRules() {
    // pruebadai@: PRISMA_ADMIN + varios roles + varias organizaciones. Al ser global no se le
    // aplican las reglas de cantidad de los demás roles.
    Organization a = org("A");
    Organization b = org("B");

    UserDto result =
        createWith(
            Set.of("PRISMA_ADMIN", "VIEWER", "AUDITOR"),
            Set.of(a.getId(), b.getId()),
            List.of(a, b));

    assertEquals(2, result.organizationIds().size());
  }

  @Test
  void adminCanClearAllOrganizationsOfAnEvaluatorOnUpdate() {
    // "Volver atrás" / "sin organización": un set vacío en el PUT quita todas (evaluador general).
    user.setRoles(Set.of(UserRole.INTERNAL_EVALUATOR));
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));
    when(orgRepo.findAllById(any())).thenReturn(List.of());

    UserDto result =
        service.update(
            user.getId(),
            new CreateUserDto(
                "u@test.com", "Jane", "Doe", Set.of(), Set.of("INTERNAL_EVALUATOR"), null, null));

    assertTrue(result.organizationIds().isEmpty());
  }

  @Test
  void updateWithoutOrganizationsFieldLeavesThemUntouched() {
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));

    UserDto result =
        service.update(
            user.getId(),
            new CreateUserDto(
                "u@test.com", "Jane", "Doe", (Set<UUID>) null, Set.of("VIEWER"), null, null));

    assertEquals(Set.of(tenant.getId()), result.organizationIds());
  }

  @Test
  void orgAdminCannotEditOrDeleteAUserWhoAlsoBelongsToAnotherOrganization() {
    Organization other = org("Otra");
    user.setOrganizations(new java.util.HashSet<>(Set.of(tenant, other)));
    user.setRoles(Set.of(UserRole.INTERNAL_EVALUATOR));
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));
    when(currentUser.isPrismaAdmin()).thenReturn(false);
    actingAs(storedActor(UserRole.ORG_RESPONSIBLE, tenant));
    when(currentUser.currentTenantId()).thenReturn(tenant.getId());
    when(currentUser.organizationIds()).thenReturn(Set.of(tenant.getId()));

    assertThrows(
        org.springframework.security.access.AccessDeniedException.class,
        () ->
            service.update(
                user.getId(),
                new CreateUserDto(
                    "u@test.com", "Jane", "Doe", (Set<UUID>) null, Set.of("VIEWER"), null, null)));
    assertThrows(
        org.springframework.security.access.AccessDeniedException.class,
        () -> service.delete(user.getId()));
    verify(userRepo, never()).delete(any());
    // Pero SÍ puede verlo: comparten una organización.
    assertDoesNotThrow(() -> service.getById(user.getId()));
  }

  @Test
  void orgAdminEditingASingleOrganizationUserNeverChangesTheirOrganizations() {
    user.setOrganizations(new java.util.HashSet<>(Set.of(tenant)));
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));
    when(currentUser.isPrismaAdmin()).thenReturn(false);
    actingAs(storedActor(UserRole.ORG_RESPONSIBLE, tenant));
    when(currentUser.currentTenantId()).thenReturn(tenant.getId());
    when(currentUser.organizationIds()).thenReturn(Set.of(tenant.getId()));

    service.update(
        user.getId(),
        new CreateUserDto(
            "u@test.com", "Jane", "Doe", Set.of(tenant.getId()), Set.of("VIEWER"), null, null));

    assertEquals(Set.of(tenant.getId()), user.organizationIds());
    verify(orgRepo, never()).findAllById(any());
  }

  // ---- RF-USR-05 (PRI-240): invitación de evaluadores internos ----

  private void emailConfigured(boolean configured) {
    when(emailSettings.get())
        .thenReturn(
            new EmailSettingsDto(
                configured ? "smtp.test" : "",
                587,
                configured ? "no-reply@prisma.test" : "",
                null,
                false,
                null,
                true,
                false,
                configured));
  }

  private void actAsResponsibleOf(Organization organization) {
    when(currentUser.isPrismaAdmin()).thenReturn(false);
    actingAs(storedActor(UserRole.ORG_RESPONSIBLE, organization));
    when(currentUser.currentTenantId()).thenReturn(organization.getId());
    when(currentUser.organizationIds()).thenReturn(Set.of(organization.getId()));
  }

  private User invitedUser(OffsetDateTime acceptedAt) {
    return User.builder()
        .id(UUID.randomUUID())
        .email("lucia@test.com")
        .firstName("Lucía")
        .lastName("Fernández")
        .organizations(new java.util.HashSet<>(Set.of(tenant)))
        .enabled(true)
        .roles(Set.of(UserRole.INTERNAL_EVALUATOR))
        .keycloakId(UUID.randomUUID())
        .invitedAt(OffsetDateTime.now().minusDays(5))
        .invitationAcceptedAt(acceptedAt)
        .build();
  }

  @Test
  void inviteCreatesAnInternalEvaluatorOfTheResponsiblesOrganizationAndSendsTheEmail() {
    actAsResponsibleOf(tenant);
    when(orgRepo.findAllById(Set.of(tenant.getId()))).thenReturn(List.of(tenant));
    when(userRepo.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
    UUID keycloakId = UUID.randomUUID();
    when(keycloakAdmin.createInvitedUser(
            "lucia@test.com", "Lucía", "Fernández", Set.of("INTERNAL_EVALUATOR")))
        .thenReturn(keycloakId);

    UserDto result =
        service.invite(new InviteUserDto("lucia@test.com", "Lucía", "Fernández", null));

    assertEquals(Set.of("INTERNAL_EVALUATOR"), result.roles());
    assertEquals(Set.of(tenant.getId()), result.organizationIds());
    assertNotNull(result.invitedAt());
    assertNull(result.invitationAcceptedAt());
    assertTrue(result.canLogin());
    verify(userRepo).save(argThat(u -> u.getPasswordHash() == null));
    verify(keycloakAdmin)
        .sendExecuteActionsEmail(
            keycloakId,
            List.of("VERIFY_EMAIL", "UPDATE_PASSWORD"),
            259200,
            "prisma-frontend",
            "https://prisma.test");
    verify(keycloakAdmin, never()).createUser(any(), any(), any(), any(), any());
    verify(auditLog).record(eq("INVITE_USER"), any(), contains("lucia@test.com"));
  }

  @Test
  void aResponsibleCannotInviteToAnotherOrganization() {
    actAsResponsibleOf(tenant);

    assertThrows(
        org.springframework.security.access.AccessDeniedException.class,
        () ->
            service.invite(
                new InviteUserDto("lucia@test.com", "Lucía", "Fernández", UUID.randomUUID())));
    verify(userRepo, never()).save(any());
  }

  @Test
  void theAdminMustChooseTheOrganization() {
    assertThrows(
        InvalidRequestException.class,
        () -> service.invite(new InviteUserDto("lucia@test.com", "Lucía", "Fernández", null)));
    verify(userRepo, never()).save(any());
  }

  @Test
  void theAdminInvitesToTheOrganizationChosen() {
    when(orgRepo.findAllById(Set.of(tenant.getId()))).thenReturn(List.of(tenant));
    when(userRepo.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
    when(keycloakAdmin.createInvitedUser(any(), any(), any(), any())).thenReturn(UUID.randomUUID());

    UserDto result =
        service.invite(new InviteUserDto("lucia@test.com", "Lucía", "Fernández", tenant.getId()));

    assertEquals(Set.of(tenant.getId()), result.organizationIds());
  }

  @Test
  void inviteRejectsAnEmailAlreadyRegistered() {
    when(userRepo.existsByEmail("lucia@test.com")).thenReturn(true);

    assertThrows(
        ConflictException.class,
        () ->
            service.invite(
                new InviteUserDto("lucia@test.com", "Lucía", "Fernández", tenant.getId())));
  }

  @Test
  void inviteRejectsAnInactiveOrganization() {
    tenant.setEnabled(false);
    when(orgRepo.findAllById(Set.of(tenant.getId()))).thenReturn(List.of(tenant));

    assertThrows(
        InvalidRequestException.class,
        () ->
            service.invite(
                new InviteUserDto("lucia@test.com", "Lucía", "Fernández", tenant.getId())));
    verify(userRepo, never()).save(any());
  }

  @Test
  void inviteRejectsAnOrganizationThatDoesNotExist() {
    when(orgRepo.findAllById(any())).thenReturn(List.of());

    assertThrows(
        ResourceNotFoundException.class,
        () ->
            service.invite(
                new InviteUserDto("lucia@test.com", "Lucía", "Fernández", UUID.randomUUID())));
  }

  @Test
  void withoutAMailServerNobodyIsInvited() {
    emailConfigured(false);
    when(orgRepo.findAllById(Set.of(tenant.getId()))).thenReturn(List.of(tenant));

    ConflictException e =
        assertThrows(
            ConflictException.class,
            () ->
                service.invite(
                    new InviteUserDto("lucia@test.com", "Lucía", "Fernández", tenant.getId())));
    assertTrue(e.getMessage().contains("servidor de correo"));
    verify(userRepo, never()).save(any());
    verify(keycloakAdmin, never()).createInvitedUser(any(), any(), any(), any());
  }

  @Test
  void whenTheEmailFailsTheKeycloakAccountIsRemoved() {
    when(orgRepo.findAllById(Set.of(tenant.getId()))).thenReturn(List.of(tenant));
    when(userRepo.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
    UUID keycloakId = UUID.randomUUID();
    when(keycloakAdmin.createInvitedUser(any(), any(), any(), any())).thenReturn(keycloakId);
    doThrow(new KeycloakAdminClient.EmailDeliveryException(new RuntimeException("smtp")))
        .when(keycloakAdmin)
        .sendExecuteActionsEmail(any(), any(), anyInt(), any(), any());

    assertThrows(
        ConflictException.class,
        () ->
            service.invite(
                new InviteUserDto("lucia@test.com", "Lucía", "Fernández", tenant.getId())));
    verify(keycloakAdmin).deleteUser(keycloakId);
    verify(auditLog, never()).record(eq("INVITE_USER"), any(), any());
  }

  @Test
  void resendInvitationSendsTheEmailAgainAndRenewsTheDate() {
    User invited = invitedUser(null);
    OffsetDateTime before = invited.getInvitedAt();
    when(userRepo.findById(invited.getId())).thenReturn(Optional.of(invited));

    UserDto result = service.resendInvitation(invited.getId());

    assertTrue(result.invitedAt().isAfter(before));
    verify(keycloakAdmin)
        .sendExecuteActionsEmail(eq(invited.getKeycloakId()), any(), eq(259200), any(), any());
    verify(auditLog).record(eq("RESEND_INVITATION"), eq("user:" + invited.getId()), any());
  }

  @Test
  void resendInvitationRejectsWhoAlreadyEntered() {
    User invited = invitedUser(OffsetDateTime.now());
    when(userRepo.findById(invited.getId())).thenReturn(Optional.of(invited));

    assertThrows(ConflictException.class, () -> service.resendInvitation(invited.getId()));
    verify(keycloakAdmin, never()).sendExecuteActionsEmail(any(), any(), anyInt(), any(), any());
  }

  @Test
  void resendInvitationRejectsAUserCreatedWithATemporaryPassword() {
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));

    assertThrows(ConflictException.class, () -> service.resendInvitation(user.getId()));
  }

  @Test
  void resendInvitationRejectsADisabledUser() {
    User invited = invitedUser(null);
    invited.setEnabled(false);
    when(userRepo.findById(invited.getId())).thenReturn(Optional.of(invited));

    assertThrows(InvalidRequestException.class, () -> service.resendInvitation(invited.getId()));
  }

  @Test
  void resendInvitationRejectsAUserWithoutKeycloakAccount() {
    User invited = invitedUser(null);
    invited.setKeycloakId(null);
    when(userRepo.findById(invited.getId())).thenReturn(Optional.of(invited));

    assertThrows(InvalidRequestException.class, () -> service.resendInvitation(invited.getId()));
  }

  @Test
  void aResponsibleCannotResendAnInvitationOfAnotherOrganization() {
    User invited = invitedUser(null);
    when(userRepo.findById(invited.getId())).thenReturn(Optional.of(invited));
    when(currentUser.isPrismaAdmin()).thenReturn(false);
    actingAs(storedActor(UserRole.ORG_RESPONSIBLE, tenant));
    when(currentUser.organizationIds()).thenReturn(Set.of(UUID.randomUUID()));

    assertThrows(
        org.springframework.security.access.AccessDeniedException.class,
        () -> service.resendInvitation(invited.getId()));
  }

  @Test
  void resendInvitationTranslatesAnEmailFailure() {
    User invited = invitedUser(null);
    when(userRepo.findById(invited.getId())).thenReturn(Optional.of(invited));
    doThrow(new KeycloakAdminClient.EmailDeliveryException(new RuntimeException("smtp")))
        .when(keycloakAdmin)
        .sendExecuteActionsEmail(any(), any(), anyInt(), any(), any());

    assertThrows(ConflictException.class, () -> service.resendInvitation(invited.getId()));
  }

  // ---- Estado de bloqueo de cada usuario (RF-AUTH-08): la lista refleja lo que dice Keycloak ----

  private User withKeycloakAccount(String email) {
    return User.builder()
        .id(UUID.randomUUID())
        .email(email)
        .firstName("N")
        .lastName("L")
        .enabled(true)
        .roles(Set.of(UserRole.VIEWER))
        .keycloakId(UUID.randomUUID())
        .createdAt(OffsetDateTime.now())
        .build();
  }

  private PaginatedDto<UserDto> listOf(User... users) {
    PageRequest pr = PageRequest.of(0, 10, Sort.by("createdAt").descending());
    when(userRepo.search(any(), any()))
        .thenReturn(new PageImpl<>(List.of(users), pr, users.length));
    return service.list(null, 0, 10);
  }

  private static UserDto byEmail(PaginatedDto<UserDto> page, String email) {
    return page.data().stream().filter(u -> u.email().equals(email)).findFirst().orElseThrow();
  }

  @Test
  void theListMarksALockedAccountWithTheTimeItStaysLockedUntil() {
    User locked = withKeycloakAccount("locked@test.com");
    long until = java.time.Instant.parse("2026-11-13T19:29:04Z").getEpochSecond();
    when(keycloakAdmin.loginFailureStatus(locked.getKeycloakId()))
        .thenReturn(new KeycloakAdminClient.LoginFailureStatus(true, 10, until));

    UserDto dto = byEmail(listOf(locked), "locked@test.com");

    assertEquals(Boolean.TRUE, dto.locked());
    assertEquals(java.time.Instant.ofEpochSecond(until), dto.lockedUntil().toInstant());
  }

  @Test
  void theListShowsAnAccountWithFailuresButNotLockedAsNotLocked() {
    User tryingUser = withKeycloakAccount("trying@test.com");
    when(keycloakAdmin.loginFailureStatus(tryingUser.getKeycloakId()))
        .thenReturn(new KeycloakAdminClient.LoginFailureStatus(false, 4, 0));

    UserDto dto = byEmail(listOf(tryingUser), "trying@test.com");

    assertEquals(Boolean.FALSE, dto.locked());
    assertNull(dto.lockedUntil());
  }

  @Test
  void aUserWithoutAnAccountHasNoLockStateAndKeycloakIsNotAskedAboutIt() {
    user.setKeycloakId(null);

    UserDto dto = byEmail(listOf(user), "u@test.com");

    assertNull(dto.locked());
    assertNull(dto.lockedUntil());
    verify(keycloakAdmin, never()).loginFailureStatus(any());
  }

  @Test
  void eachUserInThePageGetsItsOwnState() {
    User a = withKeycloakAccount("a@test.com");
    User b = withKeycloakAccount("b@test.com");
    when(keycloakAdmin.loginFailureStatus(a.getKeycloakId()))
        .thenReturn(new KeycloakAdminClient.LoginFailureStatus(true, 10, 4_000_000_000L));
    when(keycloakAdmin.loginFailureStatus(b.getKeycloakId()))
        .thenReturn(new KeycloakAdminClient.LoginFailureStatus(false, 0, 0));

    PaginatedDto<UserDto> page = listOf(a, b);

    assertEquals(Boolean.TRUE, byEmail(page, "a@test.com").locked());
    assertEquals(Boolean.FALSE, byEmail(page, "b@test.com").locked());
  }

  @Test
  void ifKeycloakFailsTheListIsStillReturnedWithTheStateUnknown() {
    User u = withKeycloakAccount("down@test.com");
    when(keycloakAdmin.loginFailureStatus(u.getKeycloakId()))
        .thenThrow(new IllegalStateException("Keycloak no responde"));

    UserDto dto = byEmail(listOf(u), "down@test.com");

    assertNull(dto.locked());
    assertEquals("down@test.com", dto.email());
  }

  @Test
  void ifKeycloakIsTooSlowTheListDoesNotWaitForeverAndTheStateIsUnknown() {
    User slow = withKeycloakAccount("slow@test.com");
    when(keycloakAdmin.loginFailureStatus(slow.getKeycloakId()))
        .thenAnswer(
            inv -> {
              Thread.sleep(10_000);
              return new KeycloakAdminClient.LoginFailureStatus(true, 10, 4_000_000_000L);
            });

    long started = System.nanoTime();
    UserDto dto = byEmail(listOf(slow), "slow@test.com");
    long elapsedMs = (System.nanoTime() - started) / 1_000_000;

    assertNull(dto.locked());
    assertTrue(elapsedMs < 5_000, "esperó " + elapsedMs + " ms");
  }

  @Test
  void theDetailAlsoReportsTheLockState() {
    User locked = withKeycloakAccount("detail@test.com");
    when(userRepo.findById(locked.getId())).thenReturn(Optional.of(locked));
    when(keycloakAdmin.loginFailureStatus(locked.getKeycloakId()))
        .thenReturn(new KeycloakAdminClient.LoginFailureStatus(true, 10, 4_000_000_000L));

    assertEquals(Boolean.TRUE, service.getById(locked.getId()).locked());
  }

  // ---- Un no administrador no puede modificar a ningún PRISMA_ADMIN -------------------------

  /** Administrador de la plataforma asignado solo a la organización del responsable. */
  private User platformAdminInOwnOrganization(UserRole... otherRoles) {
    java.util.Set<UserRole> roles = new java.util.HashSet<>(Set.of(otherRoles));
    roles.add(UserRole.PRISMA_ADMIN);
    User admin = invitedUser(null);
    admin.setRoles(roles);
    admin.setKeycloakId(UUID.randomUUID());
    when(userRepo.findById(admin.getId())).thenReturn(Optional.of(admin));
    actAsResponsibleOf(tenant);
    return admin;
  }

  private static CreateUserDto updateOf(
      User target, String email, String firstName, Set<String> roles, String password, Boolean on) {
    return new CreateUserDto(email, firstName, target.getLastName(), null, roles, password, on);
  }

  // Cada pedido manda roles sin PRISMA_ADMIN: si el pedido lo conserva, ya lo frenaba la regla de
  // roles asignables, que solo mira lo que envía el cliente.
  private static java.util.Map<String, java.util.function.Function<User, CreateUserDto>>
      updatesOfAnAdmin() {
    Set<String> demoted = Set.of("ORG_RESPONSIBLE");
    return java.util.Map.of(
        "nombre", u -> updateOf(u, u.getEmail(), "Otro", demoted, null, null),
        "correo", u -> updateOf(u, "intruso@test.com", u.getFirstName(), demoted, null, null),
        "quitar el rol", u -> updateOf(u, u.getEmail(), u.getFirstName(), demoted, null, null),
        "sin roles", u -> updateOf(u, u.getEmail(), u.getFirstName(), Set.of(), null, null),
        "contraseña",
            u -> updateOf(u, u.getEmail(), u.getFirstName(), demoted, "OtraClave1234!", null),
        "deshabilitar", u -> updateOf(u, u.getEmail(), u.getFirstName(), demoted, null, false),
        "habilitar", u -> updateOf(u, u.getEmail(), u.getFirstName(), demoted, null, true));
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {
        "nombre",
        "correo",
        "quitar el rol",
        "sin roles",
        "contraseña",
        "deshabilitar",
        "habilitar"
      })
  void aResponsibleCannotUpdateAPlatformAdminOfTheirOrganization(String change) {
    User admin = platformAdminInOwnOrganization();
    admin.setEnabled(!"habilitar".equals(change));
    Boolean enabledBefore = admin.getEnabled();
    CreateUserDto dto = updatesOfAnAdmin().get(change).apply(admin);

    assertThrows(
        org.springframework.security.access.AccessDeniedException.class,
        () -> service.update(admin.getId(), dto));

    assertEquals("lucia@test.com", admin.getEmail());
    assertEquals("Lucía", admin.getFirstName());
    assertEquals(Set.of(UserRole.PRISMA_ADMIN), admin.getRoles());
    assertEquals(enabledBefore, admin.getEnabled());
    verifyNoInteractions(keycloakAdmin, passwordHasher, auditLog);
  }

  @Test
  void aResponsibleCannotUpdateAPlatformAdminWhoAlsoHasOtherRoles() {
    User admin = platformAdminInOwnOrganization(UserRole.ORG_RESPONSIBLE);

    assertThrows(
        org.springframework.security.access.AccessDeniedException.class,
        () ->
            service.update(
                admin.getId(),
                updateOf(
                    admin,
                    admin.getEmail(),
                    "Otro",
                    Set.of("ORG_RESPONSIBLE"),
                    "OtraClave1234!",
                    null)));

    assertTrue(admin.getRoles().contains(UserRole.PRISMA_ADMIN));
    verifyNoInteractions(keycloakAdmin, passwordHasher, auditLog);
  }

  @Test
  void aResponsibleCannotGiveAccessToAPlatformAdminWithoutAccount() {
    User admin = platformAdminInOwnOrganization();
    admin.setKeycloakId(null);

    assertThrows(
        org.springframework.security.access.AccessDeniedException.class,
        () ->
            service.update(
                admin.getId(),
                updateOf(
                    admin, admin.getEmail(), "Otro", Set.of("VIEWER"), "OtraClave1234!", null)));

    verifyNoInteractions(keycloakAdmin, passwordHasher, auditLog);
  }

  @Test
  void aResponsibleCannotDeleteAPlatformAdminOfTheirOrganization() {
    User admin = platformAdminInOwnOrganization();

    assertThrows(
        org.springframework.security.access.AccessDeniedException.class,
        () -> service.delete(admin.getId()));

    verify(userRepo, never()).delete(any());
    verifyNoInteractions(keycloakAdmin, auditLog);
  }

  @Test
  void aResponsibleCannotResendTheInvitationOfAPlatformAdmin() {
    User admin = platformAdminInOwnOrganization();
    OffsetDateTime invitedAt = admin.getInvitedAt();

    assertThrows(
        org.springframework.security.access.AccessDeniedException.class,
        () -> service.resendInvitation(admin.getId()));

    assertEquals(invitedAt, admin.getInvitedAt());
    verifyNoInteractions(keycloakAdmin, auditLog);
  }

  // El controlador ya exige PRISMA_ADMIN según el token; el servicio además mira la ficha.
  @Test
  void aNonAdminCannotUnlockAPlatformAdmin() {
    User admin = platformAdminInOwnOrganization();
    when(keycloakAdmin.loginFailureStatus(admin.getKeycloakId()))
        .thenReturn(new KeycloakAdminClient.LoginFailureStatus(true, 10));

    assertThrows(
        org.springframework.security.access.AccessDeniedException.class,
        () -> service.unlock(admin.getId()));

    verifyNoInteractions(keycloakAdmin, auditLog);
  }

  @Test
  void aResponsibleStillManagesTheOtherUsersOfTheirOrganization() {
    User member = invitedUser(null);
    UUID keycloakId = UUID.randomUUID();
    member.setKeycloakId(keycloakId);
    member.setRoles(new java.util.HashSet<>(Set.of(UserRole.INTERNAL_EVALUATOR)));
    when(userRepo.findById(member.getId())).thenReturn(Optional.of(member));
    actAsResponsibleOf(tenant);

    service.resendInvitation(member.getId());
    service.update(
        member.getId(),
        updateOf(
            member, "nuevo@test.com", "Otra", Set.of("ORG_RESPONSIBLE"), "OtraClave1234!", false));
    service.delete(member.getId());

    assertEquals("nuevo@test.com", member.getEmail());
    assertFalse(member.getEnabled());
    verify(keycloakAdmin).assignRealmRoles(keycloakId, Set.of("ORG_RESPONSIBLE"));
    verify(keycloakAdmin).setPermanentPassword(keycloakId, "OtraClave1234!");
    verify(keycloakAdmin).deleteUser(keycloakId);
    verify(userRepo).delete(member);
  }

  @Test
  void aPlatformAdminStillManagesAnotherPlatformAdmin() {
    User admin = platformAdminInOwnOrganization();
    actAsPlatformAdmin();

    service.update(
        admin.getId(),
        updateOf(admin, admin.getEmail(), "Otra", Set.of("PRISMA_ADMIN"), null, false));
    service.delete(admin.getId());

    assertEquals("Otra", admin.getFirstName());
    verify(userRepo).delete(admin);
  }

  // ---- Independencia del auditor: solo PRISMA_ADMIN toca el rol y las credenciales ----

  /** Auditor asignado solo a la organización del responsable, que es quien actúa. */
  private User auditorInOwnOrganization(UserRole... otherRoles) {
    java.util.Set<UserRole> roles = new java.util.HashSet<>(Set.of(otherRoles));
    roles.add(UserRole.AUDITOR);
    User auditor = invitedUser(null);
    auditor.setRoles(roles);
    when(userRepo.findById(auditor.getId())).thenReturn(Optional.of(auditor));
    actAsResponsibleOf(tenant);
    return auditor;
  }

  private void assertForbidden(org.junit.jupiter.api.function.Executable action) {
    assertThrows(org.springframework.security.access.AccessDeniedException.class, action);
    verify(userRepo, never()).save(any());
    verifyNoInteractions(keycloakAdmin, passwordHasher, auditLog);
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(strings = {"AUDITOR", "AUDITOR,VIEWER"})
  void aResponsibleCannotCreateAnAuditor(String roles) {
    actAsResponsibleOf(tenant);
    when(orgRepo.findAllById(Set.of(tenant.getId()))).thenReturn(List.of(tenant));
    CreateUserDto dto =
        new CreateUserDto(
            "new@test.com", "N", "L", null, Set.of(roles.split(",")), null, "Secreto123!");

    assertForbidden(() -> service.create(dto));
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {"ORG_RESPONSIBLE", "VIEWER", "INTERNAL_EVALUATOR"})
  void aResponsibleCannotGiveTheAuditorRole(String storedRole) {
    User member = invitedUser(null);
    member.setRoles(new java.util.HashSet<>(Set.of(UserRole.valueOf(storedRole))));
    when(userRepo.findById(member.getId())).thenReturn(Optional.of(member));
    actAsResponsibleOf(tenant);
    CreateUserDto dto =
        updateOf(member, member.getEmail(), "Otra", Set.of(storedRole, "AUDITOR"), null, null);

    assertForbidden(() -> service.update(member.getId(), dto));

    assertEquals(Set.of(UserRole.valueOf(storedRole)), member.getRoles());
    assertEquals("Lucía", member.getFirstName());
  }

  @Test
  void aResponsibleCannotGiveThemselvesTheAuditorRole() {
    User me = invitedUser(null);
    me.setRoles(new java.util.HashSet<>(Set.of(UserRole.ORG_RESPONSIBLE)));
    when(userRepo.findById(me.getId())).thenReturn(Optional.of(me));
    actAsResponsibleOf(tenant);
    when(currentUser.currentUserId()).thenReturn(me.getId());
    CreateUserDto dto =
        updateOf(
            me, me.getEmail(), me.getFirstName(), Set.of("ORG_RESPONSIBLE", "AUDITOR"), null, null);

    assertForbidden(() -> service.update(me.getId(), dto));

    assertEquals(Set.of(UserRole.ORG_RESPONSIBLE), me.getRoles());
  }

  // «omitido» = el pedido no trae `roles` (el DTO lo convierte en un set vacío).
  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(strings = {"VIEWER", "", "omitido"})
  void aResponsibleCannotRemoveTheAuditorRole(String requested) {
    User auditor = auditorInOwnOrganization();
    Set<String> roles =
        switch (requested) {
          case "omitido" -> null;
          case "" -> Set.of();
          default -> Set.of(requested);
        };
    CreateUserDto dto = updateOf(auditor, auditor.getEmail(), "Otra", roles, null, null);

    assertForbidden(() -> service.update(auditor.getId(), dto));

    assertEquals(Set.of(UserRole.AUDITOR), auditor.getRoles());
  }

  @Test
  void aResponsibleWhoIsAlsoAuditorCannotRemoveItFromThemselves() {
    User me = auditorInOwnOrganization(UserRole.ORG_RESPONSIBLE);
    when(currentUser.currentUserId()).thenReturn(me.getId());
    CreateUserDto dto =
        updateOf(me, me.getEmail(), me.getFirstName(), Set.of("ORG_RESPONSIBLE"), null, null);

    assertForbidden(() -> service.update(me.getId(), dto));

    assertTrue(me.getRoles().contains(UserRole.AUDITOR));
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {"correo", "contraseña", "contraseña sin cuenta"})
  void aResponsibleCannotChangeTheCredentialsOfAnAuditor(String change) {
    User auditor = auditorInOwnOrganization();
    if ("contraseña sin cuenta".equals(change)) {
      auditor.setKeycloakId(null);
    }
    boolean email = "correo".equals(change);
    CreateUserDto dto =
        updateOf(
            auditor,
            email ? "intruso@test.com" : auditor.getEmail(),
            "Otra",
            Set.of("AUDITOR"),
            email ? null : "OtraClave1234!",
            null);

    assertForbidden(() -> service.update(auditor.getId(), dto));

    assertEquals("lucia@test.com", auditor.getEmail());
    assertEquals("Lucía", auditor.getFirstName());
  }

  // El mismo valor de `enabled` que ya tiene (o ninguno) no cuenta como cambio.
  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(strings = {"mismo", "omitido"})
  void aResponsibleStillEditsTheOtherDataOfAnAuditor(String enabled) {
    User auditor = auditorInOwnOrganization();

    service.update(
        auditor.getId(),
        updateOf(
            auditor,
            "LUCIA@test.com",
            "Otra",
            Set.of("AUDITOR"),
            "",
            "mismo".equals(enabled) ? Boolean.TRUE : null));

    assertEquals("Otra", auditor.getFirstName());
    assertEquals("lucia@test.com", auditor.getEmail());
    assertEquals(Set.of(UserRole.AUDITOR), auditor.getRoles());
    assertTrue(auditor.getEnabled());
    verify(keycloakAdmin, never()).setPermanentPassword(any(), any());
  }

  @Test
  void aPlatformAdminGivesAndRemovesTheAuditorRoleAndChangesItsCredentials() {
    User auditor = auditorInOwnOrganization();
    actAsPlatformAdmin();

    service.update(
        auditor.getId(),
        updateOf(auditor, "nuevo@test.com", "Otra", Set.of("AUDITOR"), "OtraClave1234!", null));
    service.update(
        auditor.getId(),
        updateOf(auditor, auditor.getEmail(), "Otra", Set.of("VIEWER"), null, null));
    assertEquals(Set.of(UserRole.VIEWER), auditor.getRoles());
    service.update(
        auditor.getId(),
        updateOf(auditor, auditor.getEmail(), "Otra", Set.of("AUDITOR"), null, null));

    assertEquals("nuevo@test.com", auditor.getEmail());
    assertEquals(Set.of(UserRole.AUDITOR), auditor.getRoles());
    verify(keycloakAdmin).setPermanentPassword(auditor.getKeycloakId(), "OtraClave1234!");
  }

  // ---- Solo PRISMA_ADMIN deshabilita, habilita o elimina a un auditor ----

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
  void aResponsibleCannotEnableOrDisableAnAuditor(boolean stored) {
    User auditor = auditorInOwnOrganization();
    auditor.setEnabled(stored);
    CreateUserDto dto =
        updateOf(auditor, auditor.getEmail(), "Otra", Set.of("AUDITOR"), null, !stored);

    assertForbidden(() -> service.update(auditor.getId(), dto));

    assertEquals(stored, auditor.getEnabled());
    assertEquals("Lucía", auditor.getFirstName());
  }

  @Test
  void aResponsibleCannotDeleteAnAuditor() {
    User auditor = auditorInOwnOrganization();

    assertForbidden(() -> service.delete(auditor.getId()));

    verify(userRepo, never()).delete(any());
  }

  @Test
  void aPlatformAdminDisablesEnablesAndDeletesAnAuditor() {
    User auditor = auditorInOwnOrganization();
    actAsPlatformAdmin();

    service.update(
        auditor.getId(),
        updateOf(auditor, auditor.getEmail(), "Otra", Set.of("AUDITOR"), null, false));
    assertFalse(auditor.getEnabled());
    service.update(
        auditor.getId(),
        updateOf(auditor, auditor.getEmail(), "Otra", Set.of("AUDITOR"), null, true));
    assertTrue(auditor.getEnabled());
    service.delete(auditor.getId());

    verify(userRepo).delete(auditor);
  }

  // ---- Eliminación: todas las referencias y la cuenta de acceso ----

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {
        "evaluaciones aprobadas",
        "comentarios de subcategoría",
        "comentarios del responsable",
        "dictámenes de auditoría",
        "controles marcados para revisar",
        "decisiones sobre citas",
        "decisiones sobre sugerencias de control"
      })
  void deleteIsBlockedByEveryReferenceToTheUser(String reference) {
    user.setKeycloakId(UUID.randomUUID());
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));
    UUID id = user.getId();
    switch (reference) {
      case "evaluaciones aprobadas" -> when(userRepo.countEvaluationsApprovedBy(id)).thenReturn(1L);
      case "comentarios de subcategoría" ->
          when(userRepo.countSubcategoryCommentsBy(id)).thenReturn(1L);
      case "comentarios del responsable" -> when(userRepo.countOrgCommentsBy(id)).thenReturn(1L);
      case "dictámenes de auditoría" -> when(userRepo.countControlVerdictsBy(id)).thenReturn(1L);
      case "controles marcados para revisar" ->
          when(userRepo.countControlFlagsBy(id)).thenReturn(1L);
      case "decisiones sobre citas" -> when(userRepo.countCitationDecisionsBy(id)).thenReturn(1L);
      default -> when(userRepo.countSuggestionDecisionsBy(id)).thenReturn(1L);
    }

    ConflictException ex = assertThrows(ConflictException.class, () -> service.delete(id));

    assertTrue(ex.getMessage().contains("1 " + reference), ex.getMessage());
    verify(userRepo, never()).delete(any());
    verifyNoInteractions(keycloakAdmin);
  }

  @Test
  void aFailedDeleteInTheDatabaseKeepsTheAccessAccount() {
    user.setKeycloakId(UUID.randomUUID());
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));
    doThrow(new org.springframework.dao.DataIntegrityViolationException("fk"))
        .when(userRepo)
        .flush();

    assertThrows(
        org.springframework.dao.DataIntegrityViolationException.class,
        () -> service.delete(user.getId()));

    verifyNoInteractions(keycloakAdmin, auditLog);
  }

  @Test
  void aFailedAuditLogKeepsTheAccessAccount() {
    user.setKeycloakId(UUID.randomUUID());
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));
    doThrow(new IllegalStateException("bitácora")).when(auditLog).record(any(), any(), any());

    assertThrows(IllegalStateException.class, () -> service.delete(user.getId()));

    verifyNoInteractions(keycloakAdmin);
  }

  // El commit puede fallar después de salir del servicio: la cuenta se borra solo si se confirma.
  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
  void theAccessAccountIsDeletedOnlyAfterTheCommit(boolean committed) {
    UUID keycloakId = UUID.randomUUID();
    user.setKeycloakId(keycloakId);
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));
    org.springframework.transaction.support.TransactionSynchronizationManager.initSynchronization();
    try {
      service.delete(user.getId());
      verifyNoInteractions(keycloakAdmin);

      var synchronizations =
          org.springframework.transaction.support.TransactionSynchronizationManager
              .getSynchronizations();
      if (committed) {
        synchronizations.forEach(s -> s.afterCommit());
        verify(keycloakAdmin).deleteUser(keycloakId);
      } else {
        synchronizations.forEach(
            s ->
                s.afterCompletion(
                    org.springframework.transaction.support.TransactionSynchronization
                        .STATUS_ROLLED_BACK));
        verifyNoInteractions(keycloakAdmin);
      }
    } finally {
      org.springframework.transaction.support.TransactionSynchronizationManager
          .clearSynchronization();
    }
  }

  // ---- No se puede introducir la combinación responsable de organización + auditor ----

  private static Set<UserRole> rolesOf(String csv) {
    return java.util.Arrays.stream(csv.split(","))
        .map(UserRole::valueOf)
        .collect(java.util.stream.Collectors.toSet());
  }

  private User storedWith(String roles) {
    User target = invitedUser(null);
    target.setRoles(new java.util.HashSet<>(rolesOf(roles)));
    when(userRepo.findById(target.getId())).thenReturn(Optional.of(target));
    return target;
  }

  private void assertCombinationRejected(org.junit.jupiter.api.function.Executable action) {
    ConflictException error = assertThrows(ConflictException.class, action);
    assertTrue(error.getMessage().contains("conflicto de interés"));
    verify(userRepo, never()).save(any());
    verifyNoInteractions(keycloakAdmin, passwordHasher, auditLog);
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {"ORG_RESPONSIBLE,AUDITOR", "PRISMA_ADMIN,ORG_RESPONSIBLE,AUDITOR"})
  void nobodyCanCreateAUserWhoIsResponsibleAndAuditor(String roles) {
    when(orgRepo.findAllById(Set.of(tenant.getId()))).thenReturn(List.of(tenant));
    CreateUserDto dto =
        new CreateUserDto(
            "new@test.com",
            "Nueva",
            "Persona",
            Set.of(tenant.getId()),
            Set.of(roles.split(",")),
            "Secreto123!",
            null);

    assertCombinationRejected(() -> service.create(dto));
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.CsvSource(
      delimiter = '|',
      value = {
        "ORG_RESPONSIBLE | ORG_RESPONSIBLE,AUDITOR",
        "AUDITOR | ORG_RESPONSIBLE,AUDITOR",
        "VIEWER | ORG_RESPONSIBLE,AUDITOR",
        "PRISMA_ADMIN | PRISMA_ADMIN,ORG_RESPONSIBLE,AUDITOR",
        "PRISMA_ADMIN,AUDITOR | PRISMA_ADMIN,ORG_RESPONSIBLE,AUDITOR",
        "PRISMA_ADMIN,ORG_RESPONSIBLE | PRISMA_ADMIN,ORG_RESPONSIBLE,AUDITOR"
      })
  void aPlatformAdminCannotIntroduceTheCombinationOnEdit(String stored, String requested) {
    User target = storedWith(stored);
    CreateUserDto dto =
        updateOf(target, target.getEmail(), "Otra", Set.of(requested.split(",")), null, null);

    assertCombinationRejected(() -> service.update(target.getId(), dto));

    assertEquals(rolesOf(stored), target.getRoles());
    assertEquals("Lucía", target.getFirstName());
  }

  @Test
  void aResponsibleCannotTurnAnAuditorIntoResponsibleToo() {
    User auditor = auditorInOwnOrganization();
    CreateUserDto dto =
        updateOf(
            auditor, auditor.getEmail(), "Otra", Set.of("ORG_RESPONSIBLE", "AUDITOR"), null, null);

    assertCombinationRejected(() -> service.update(auditor.getId(), dto));

    assertEquals(Set.of(UserRole.AUDITOR), auditor.getRoles());
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
  void anAccountThatAlreadyHasBothRolesCanStillBeEdited(boolean byPlatformAdmin) {
    User legacy = auditorInOwnOrganization(UserRole.ORG_RESPONSIBLE);
    if (byPlatformAdmin) {
      actAsPlatformAdmin();
    }

    service.update(
        legacy.getId(),
        updateOf(
            legacy, legacy.getEmail(), "Otra", Set.of("ORG_RESPONSIBLE", "AUDITOR"), null, null));

    assertEquals("Otra", legacy.getFirstName());
    assertEquals(Set.of(UserRole.ORG_RESPONSIBLE, UserRole.AUDITOR), legacy.getRoles());
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {"ORG_RESPONSIBLE", "AUDITOR", "PRISMA_ADMIN,ORG_RESPONSIBLE,AUDITOR"})
  void aPlatformAdminCanChangeTheOtherRolesOfAnAccountThatAlreadyHasBoth(String requested) {
    User legacy = storedWith("ORG_RESPONSIBLE,AUDITOR");

    service.update(
        legacy.getId(),
        updateOf(legacy, legacy.getEmail(), "Otra", Set.of(requested.split(",")), null, false));

    assertEquals(rolesOf(requested), legacy.getRoles());
    assertFalse(legacy.getEnabled());
  }

  @Test
  void onceOneOfTheTwoRolesIsRemovedTheCombinationCannotComeBack() {
    User legacy = storedWith("ORG_RESPONSIBLE,AUDITOR");
    service.update(
        legacy.getId(),
        updateOf(legacy, legacy.getEmail(), "Otra", Set.of("ORG_RESPONSIBLE"), null, null));

    assertThrows(
        ConflictException.class,
        () ->
            service.update(
                legacy.getId(),
                updateOf(
                    legacy,
                    legacy.getEmail(),
                    "Otra",
                    Set.of("ORG_RESPONSIBLE", "AUDITOR"),
                    null,
                    null)));

    assertEquals(Set.of(UserRole.ORG_RESPONSIBLE), legacy.getRoles());
  }

  // ---- Quien no es PRISMA_ADMIN no se da a sí mismo el rol de evaluador interno ----

  /** La cuenta de quien actúa: la ficha en la que se resuelve su token. */
  private User ownAccountWith(String roles) {
    User me = storedWith(roles);
    actAsResponsibleOf(tenant);
    when(currentUser.currentUserId()).thenReturn(me.getId());
    return me;
  }

  private void assertSelfGrantRejected(User target, CreateUserDto dto) {
    Set<UserRole> before = Set.copyOf(target.getRoles());
    String email = target.getEmail();

    assertForbidden(() -> service.update(target.getId(), dto));

    assertEquals(before, target.getRoles());
    assertEquals(email, target.getEmail());
    assertEquals("Lucía", target.getFirstName());
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {"solo el rol", "reemplazando el propio", "con correo nuevo", "con contraseña"})
  void aResponsibleCannotGiveThemselvesTheEvaluatorRole(String change) {
    User me = ownAccountWith("ORG_RESPONSIBLE");
    Set<String> roles =
        "reemplazando el propio".equals(change)
            ? Set.of("INTERNAL_EVALUATOR")
            : Set.of("ORG_RESPONSIBLE", "INTERNAL_EVALUATOR");
    String email = "con correo nuevo".equals(change) ? "otro@test.com" : me.getEmail();
    String password = "con contraseña".equals(change) ? "OtraClave1234!" : null;

    assertSelfGrantRejected(me, updateOf(me, email, "Otra", roles, password, null));
  }

  // Cuenta anterior sin vincular a Keycloak: el rechazo llega antes de que la contraseña le cree
  // una
  // cuenta de acceso con el rol.
  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.NullSource
  @org.junit.jupiter.params.provider.ValueSource(strings = "OtraClave1234!")
  void anUnlinkedAccountCannotGiveItselfTheEvaluatorRoleEither(String password) {
    User me = ownAccountWith("ORG_RESPONSIBLE");
    me.setKeycloakId(null);

    assertSelfGrantRejected(
        me,
        updateOf(
            me,
            me.getEmail(),
            "Otra",
            Set.of("ORG_RESPONSIBLE", "INTERNAL_EVALUATOR"),
            password,
            null));
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {"ORG_RESPONSIBLE", "ORG_RESPONSIBLE,INTERNAL_EVALUATOR"})
  void aResponsibleStillEditsTheirOtherDataKeepingTheirRoles(String roles) {
    User me = ownAccountWith(roles);

    service.update(
        me.getId(),
        updateOf(me, "nuevo@test.com", "Otra", Set.of(roles.split(",")), "OtraClave1234!", null));

    assertEquals("Otra", me.getFirstName());
    assertEquals("nuevo@test.com", me.getEmail());
    assertEquals(rolesOf(roles), me.getRoles());
    verify(keycloakAdmin).setPermanentPassword(me.getKeycloakId(), "OtraClave1234!");
  }

  @Test
  void aResponsibleCanStillRemoveTheEvaluatorRoleFromThemselvesButNotTakeItBack() {
    User me = ownAccountWith("ORG_RESPONSIBLE,INTERNAL_EVALUATOR");

    service.update(
        me.getId(),
        updateOf(me, me.getEmail(), me.getFirstName(), Set.of("ORG_RESPONSIBLE"), null, null));

    assertEquals(Set.of(UserRole.ORG_RESPONSIBLE), me.getRoles());
    assertThrows(
        org.springframework.security.access.AccessDeniedException.class,
        () ->
            service.update(
                me.getId(),
                updateOf(
                    me,
                    me.getEmail(),
                    me.getFirstName(),
                    Set.of("ORG_RESPONSIBLE", "INTERNAL_EVALUATOR"),
                    null,
                    null)));
    assertEquals(Set.of(UserRole.ORG_RESPONSIBLE), me.getRoles());
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
  void aResponsibleStillGivesTheEvaluatorRoleToOtherUsers(boolean linked) {
    User member = storedWith("VIEWER");
    if (!linked) {
      member.setKeycloakId(null);
    }
    actAsResponsibleOf(tenant);
    when(currentUser.currentUserId()).thenReturn(UUID.randomUUID());

    service.update(
        member.getId(),
        updateOf(member, member.getEmail(), "Otra", Set.of("INTERNAL_EVALUATOR"), null, null));

    assertEquals(Set.of(UserRole.INTERNAL_EVALUATOR), member.getRoles());
  }

  @Test
  void aPlatformAdminCanGiveThemselvesTheEvaluatorRole() {
    User me = ownAccountWith("PRISMA_ADMIN");
    when(currentUser.isPrismaAdmin()).thenReturn(true);
    actingAs(me);

    service.update(
        me.getId(),
        updateOf(
            me, me.getEmail(), "Otra", Set.of("PRISMA_ADMIN", "INTERNAL_EVALUATOR"), null, null));

    assertEquals(Set.of(UserRole.PRISMA_ADMIN, UserRole.INTERNAL_EVALUATOR), me.getRoles());
  }

  // Alta e invitación no son un camino para sumarse el rol: el correo propio ya existe.
  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(strings = {"alta", "invitación"})
  void creatingOrInvitingTheOwnEmailIsRejected(String path) {
    actAsResponsibleOf(tenant);
    when(userRepo.existsByEmail("lucia@test.com")).thenReturn(true);

    assertThrows(
        ConflictException.class,
        () -> {
          if ("alta".equals(path)) {
            service.create(
                new CreateUserDto(
                    "lucia@test.com",
                    "Lucía",
                    "Fernández",
                    null,
                    Set.of("INTERNAL_EVALUATOR"),
                    "OtraClave1234!",
                    null));
          } else {
            service.invite(new InviteUserDto("lucia@test.com", "Lucía", "Fernández", null));
          }
        });

    verify(userRepo, never()).save(any());
    verifyNoInteractions(keycloakAdmin);
  }

  // ---- Toda escritura exige el rol, la organización y la cuenta habilitada guardados ----

  /** Fichas que ya no permiten gestionar usuarios, aunque el token todavía lo diga. */
  private void actingWithStaleToken(String stored) {
    when(currentUser.isPrismaAdmin()).thenReturn(stored.endsWith("administrador"));
    when(currentUser.currentTenantId()).thenReturn(tenant.getId());
    when(currentUser.organizationIds()).thenReturn(Set.of(tenant.getId()));
    User actor =
        switch (stored) {
          case "visualizador" -> storedActor(UserRole.VIEWER, tenant);
          case "evaluador general" -> storedActor(UserRole.INTERNAL_EVALUATOR);
          case "responsable sin organización" -> storedActor(UserRole.ORG_RESPONSIBLE);
          case "responsable deshabilitado" -> storedActor(UserRole.ORG_RESPONSIBLE, tenant);
          case "administrador deshabilitado" -> storedActor(UserRole.PRISMA_ADMIN);
          default -> null;
        };
    if (actor != null) {
      actor.setEnabled(!stored.contains("deshabilitado"));
    }
    when(currentUser.currentUser()).thenReturn(Optional.ofNullable(actor));
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(
      strings = {
        "visualizador",
        "evaluador general",
        "responsable sin organización",
        "responsable deshabilitado",
        "administrador deshabilitado",
        "sin ficha"
      })
  void everyWriteRequiresWhatIsStoredAboutTheCaller(String stored) {
    actingWithStaleToken(stored);
    UUID id = user.getId();
    CreateUserDto dto =
        new CreateUserDto(
            "new@test.com", "N", "L", null, Set.of("ORG_RESPONSIBLE"), "Secreto123!", null);

    assertForbidden(() -> service.create(dto));
    assertForbidden(
        () -> service.invite(new InviteUserDto("new@test.com", "N", "L", tenant.getId())));
    assertForbidden(() -> service.resendInvitation(id));
    assertForbidden(() -> service.update(id, dto));
    assertForbidden(() -> service.delete(id));
    assertForbidden(() -> service.unlock(id));

    // Se rechaza antes de leer o tocar ninguna ficha: tampoco revela qué correos o ids existen.
    verifyNoInteractions(userRepo);
  }

  @Test
  void unlockRequiresAStoredPlatformAdmin() {
    actAsResponsibleOf(tenant);

    assertForbidden(() -> service.unlock(user.getId()));

    verifyNoInteractions(userRepo);
  }

  // La cuenta semilla recién instalada todavía no está vinculada a Keycloak.
  @Test
  void anAdministratorNotYetLinkedToKeycloakCanStillManageUsers() {
    User seed = storedActor(UserRole.PRISMA_ADMIN);
    assertNull(seed.getKeycloakId());
    actingAs(seed);
    when(userRepo.findById(user.getId())).thenReturn(Optional.of(user));

    service.delete(user.getId());

    verify(userRepo).delete(user);
  }
}
