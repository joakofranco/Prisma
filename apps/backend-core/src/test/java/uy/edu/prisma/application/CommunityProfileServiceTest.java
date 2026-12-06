package uy.edu.prisma.application;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.OffsetDateTime;
import java.util.HashSet;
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
import uy.edu.prisma.domain.entity.*;
import uy.edu.prisma.domain.exception.ConflictException;
import uy.edu.prisma.domain.repository.CatalogControlRepository;
import uy.edu.prisma.domain.repository.CommunityProfileRepository;
import uy.edu.prisma.web.dto.Dto.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CommunityProfileServiceTest {

  @Mock private CommunityProfileRepository repo;
  @Mock private CatalogControlRepository controlRepo;

  private CommunityProfileService service;
  private CatalogControl control;
  private CatalogControl other;

  @BeforeEach
  void setUp() {
    service = new CommunityProfileService(repo, controlRepo);

    CatalogVersion version = CatalogVersion.builder().id(UUID.randomUUID()).version("5.0").build();
    CatalogRequirement requirement =
        CatalogRequirement.builder().id(UUID.randomUUID()).version(version).build();
    control =
        CatalogControl.builder().id(UUID.randomUUID()).code("CT1").requirement(requirement).build();
    other =
        CatalogControl.builder().id(UUID.randomUUID()).code("CT2").requirement(requirement).build();
  }

  @Test
  void listByVersionMapsSummaries() {
    CommunityProfile profile =
        CommunityProfile.builder()
            .id(UUID.randomUUID())
            .name("PYME")
            .description("desc")
            .catalogVersion("5.0")
            .controls(Set.of(control))
            .build();
    when(repo.findByCatalogVersionOrderByNameAsc("5.0")).thenReturn(List.of(profile));

    List<CommunityProfileSummaryDto> result = service.listByVersion("5.0");

    assertEquals(1, result.size());
    assertEquals("PYME", result.get(0).name());
    assertEquals(1, result.get(0).controlCount());
  }

  @Test
  void getByIdReturnsControlIds() {
    UUID id = UUID.randomUUID();
    CommunityProfile profile =
        CommunityProfile.builder()
            .id(id)
            .name("PYME")
            .catalogVersion("5.0")
            .controls(Set.of(control))
            .build();
    when(repo.findById(id)).thenReturn(Optional.of(profile));

    CommunityProfileDto dto = service.getById(id);

    assertEquals(Set.of(control.getId()), dto.controlIds());
  }

  @Test
  void getByIdThrowsWhenMissing() {
    UUID id = UUID.randomUUID();
    when(repo.findById(id)).thenReturn(Optional.empty());

    assertThrows(RuntimeException.class, () -> service.getById(id));
  }

  @Test
  void createPersistsProfileWithResolvedControls() {
    when(controlRepo.findAllById(Set.of(control.getId()))).thenReturn(List.of(control));
    when(repo.save(any(CommunityProfile.class))).thenAnswer(inv -> inv.getArgument(0));

    CreateCommunityProfileDto dto =
        new CreateCommunityProfileDto("PYME", "desc", "5.0", Set.of(control.getId()));
    CommunityProfileDto result = service.create(dto);

    assertEquals("PYME", result.name());
    assertEquals(Set.of(control.getId()), result.controlIds());
  }

  @Test
  void createThrowsWhenNoControlsProvided() {
    CreateCommunityProfileDto dto = new CreateCommunityProfileDto("PYME", "desc", "5.0", Set.of());

    assertThrows(RuntimeException.class, () -> service.create(dto));
    verify(repo, never()).save(any());
  }

  @Test
  void createThrowsWhenControlDoesNotExist() {
    UUID missingId = UUID.randomUUID();
    when(controlRepo.findAllById(Set.of(missingId))).thenReturn(List.of());

    CreateCommunityProfileDto dto =
        new CreateCommunityProfileDto("PYME", "desc", "5.0", Set.of(missingId));

    assertThrows(RuntimeException.class, () -> service.create(dto));
  }

  @Test
  void createThrowsWhenControlBelongsToDifferentCatalogVersion() {
    when(controlRepo.findAllById(Set.of(control.getId()))).thenReturn(List.of(control));

    // El control armado en setUp() pertenece a la version "5.0", se pide crear el perfil en "4.0".
    CreateCommunityProfileDto dto =
        new CreateCommunityProfileDto("Otra", "desc", "4.0", Set.of(control.getId()));

    assertThrows(RuntimeException.class, () -> service.create(dto));
    verify(repo, never()).save(any());
  }

  @Test
  void updateReplacesNameDescriptionAndControls() {
    UUID id = UUID.randomUUID();
    CommunityProfile profile =
        CommunityProfile.builder()
            .id(id)
            .name("Viejo")
            .catalogVersion("5.0")
            .controls(Set.of())
            .build();
    when(repo.findByIdForChange(id)).thenReturn(Optional.of(profile));
    when(controlRepo.findAllById(Set.of(control.getId()))).thenReturn(List.of(control));

    CreateCommunityProfileDto dto =
        new CreateCommunityProfileDto("Nuevo", "desc nueva", "5.0", Set.of(control.getId()));
    CommunityProfileDto result = service.update(id, dto);

    assertEquals("Nuevo", result.name());
    assertEquals(Set.of(control.getId()), result.controlIds());
    verify(repo, never()).save(any()); // dirty-checking, no hace falta save() explícito
  }

  @Test
  void updateThrowsWhenMissing() {
    UUID id = UUID.randomUUID();
    when(repo.findByIdForChange(id)).thenReturn(Optional.empty());

    CreateCommunityProfileDto dto =
        new CreateCommunityProfileDto("X", null, "5.0", Set.of(control.getId()));

    assertThrows(RuntimeException.class, () -> service.update(id, dto));
  }

  @Test
  void deleteRemovesProfile() {
    UUID id = existingProfile();

    service.delete(id);

    verify(repo, times(1)).deleteById(id);
  }

  @Test
  void deleteThrowsWhenMissing() {
    UUID id = UUID.randomUUID();
    when(repo.findByIdForChange(id)).thenReturn(Optional.empty());

    assertThrows(RuntimeException.class, () -> service.delete(id));
    verify(repo, never()).deleteById(any());
  }

  @Test
  void deleteIsBlockedWhileEvaluationsUseTheProfile() {
    UUID id = existingProfile();
    when(repo.countEvaluationsUsing(id)).thenReturn(3L);

    uy.edu.prisma.domain.exception.InvalidRequestException ex =
        assertThrows(
            uy.edu.prisma.domain.exception.InvalidRequestException.class, () -> service.delete(id));

    assertTrue(ex.getMessage().contains("3 evaluaciones lo usan"));
    assertTrue(ex.getMessage().contains("Cambie el perfil"));
    verify(repo, never()).deleteById(any());
  }

  @Test
  void deleteMessageUsesTheSingularForOneEvaluation() {
    UUID id = existingProfile();
    when(repo.countEvaluationsUsing(id)).thenReturn(1L);

    uy.edu.prisma.domain.exception.InvalidRequestException ex =
        assertThrows(
            uy.edu.prisma.domain.exception.InvalidRequestException.class, () -> service.delete(id));

    assertTrue(ex.getMessage().contains("1 evaluación lo usa"));
  }

  // ---- Perfiles usados por evaluaciones aprobadas ----

  @Test
  void deleteIsBlockedByAnApprovedEvaluationWithoutSuggestingToChangeIt() {
    CommunityProfile profile = lockedProfile(Evaluation.Status.APPROVED, OffsetDateTime.now());

    ConflictException ex =
        assertThrows(ConflictException.class, () -> service.delete(profile.getId()));

    assertTrue(ex.getMessage().contains("1 evaluación aprobada lo usa"));
    assertFalse(ex.getMessage().contains("Cambie el perfil"));
    verify(repo, never()).deleteById(any());
  }

  @Test
  void anArchivedEvaluationThatHadBeenApprovedLocksTheProfile() {
    CommunityProfile profile = lockedProfile(Evaluation.Status.ARCHIVED, OffsetDateTime.now());

    assertThrows(ConflictException.class, () -> service.delete(profile.getId()));
    assertTrue(service.getById(profile.getId()).locked());
  }

  @Test
  void anArchivedEvaluationThatWasNeverApprovedDoesNotLockTheProfile() {
    CommunityProfile profile = lockedProfile(Evaluation.Status.ARCHIVED, null);

    assertFalse(service.getById(profile.getId()).locked());
    service.update(
        profile.getId(), new CreateCommunityProfileDto("Otro", null, "5.0", Set.of(other.getId())));

    assertEquals("Otro", profile.getName());
    assertEquals(Set.of(other), profile.getControls());
  }

  @Test
  void listByVersionMarksOnlyTheLockedProfiles() {
    CommunityProfile locked = lockedProfile(Evaluation.Status.APPROVED, OffsetDateTime.now());
    CommunityProfile free =
        CommunityProfile.builder()
            .id(UUID.randomUUID())
            .name("Libre")
            .catalogVersion("5.0")
            .build();
    when(repo.findByCatalogVersionOrderByNameAsc("5.0")).thenReturn(List.of(locked, free));
    Evaluation approved =
        Evaluation.builder().communityProfile(locked).status(Evaluation.Status.APPROVED).build();
    when(repo.findClosedEvaluationsUsing(List.of(locked.getId(), free.getId())))
        .thenReturn(List.of(approved));
    when(repo.findIdsInUse(List.of(locked.getId(), free.getId())))
        .thenReturn(List.of(locked.getId()));

    List<CommunityProfileSummaryDto> result = service.listByVersion("5.0");

    assertEquals(List.of(true, false), result.stream().map(p -> p.locked()).toList());
    assertEquals(List.of(true, false), result.stream().map(p -> p.inUse()).toList());
  }

  @Test
  void aLockedProfileAcceptsANewDescription() {
    CommunityProfile profile = lockedProfile(Evaluation.Status.APPROVED, OffsetDateTime.now());

    CommunityProfileDto result =
        service.update(
            profile.getId(),
            new CreateCommunityProfileDto("PYME", "Reemplazado", "5.0", Set.of(control.getId())));

    assertEquals("Reemplazado", result.description());
    assertTrue(result.locked());
    assertEquals(Set.of(control), profile.getControls());
  }

  @Test
  void aLockedProfileRejectsAnyOtherChange() {
    CommunityProfile profile = lockedProfile(Evaluation.Status.APPROVED, OffsetDateTime.now());
    List<CreateCommunityProfileDto> changes =
        List.of(
            new CreateCommunityProfileDto("Otro", null, "5.0", Set.of(control.getId())),
            new CreateCommunityProfileDto("PYME", null, "4.0", Set.of(control.getId())),
            new CreateCommunityProfileDto("PYME", null, "5.0", Set.of(other.getId())),
            new CreateCommunityProfileDto(
                "PYME", null, "5.0", Set.of(control.getId(), other.getId())),
            new CreateCommunityProfileDto("PYME", null, "5.0", Set.of()));

    for (CreateCommunityProfileDto change : changes) {
      assertThrows(
          ConflictException.class,
          () -> service.update(profile.getId(), change),
          change.toString());
    }
    assertEquals("PYME", profile.getName());
    assertEquals("5.0", profile.getCatalogVersion());
    assertEquals("desc", profile.getDescription());
    assertEquals(Set.of(control), profile.getControls());
  }

  // ---- Perfiles usados por evaluaciones sin aprobar ----

  @Test
  void aProfileInUseRejectsAnotherCatalogVersion() {
    CommunityProfile profile = lockedProfile(Evaluation.Status.ARCHIVED, null);
    when(repo.countEvaluationsUsing(profile.getId())).thenReturn(2L);

    ConflictException ex =
        assertThrows(
            ConflictException.class,
            () ->
                service.update(
                    profile.getId(),
                    new CreateCommunityProfileDto("Otro", null, "4.0", Set.of(control.getId()))));

    assertTrue(ex.getMessage().contains("2 evaluaciones lo usan"));
    assertEquals("catalogVersion", ex.getField());
    assertEquals("PYME", profile.getName());
    assertEquals("5.0", profile.getCatalogVersion());
    assertEquals(Set.of(control), profile.getControls());
  }

  @Test
  void aProfileInUseWithoutApprovalsStillAcceptsOtherChanges() {
    CommunityProfile profile = lockedProfile(Evaluation.Status.ARCHIVED, null);
    when(repo.countEvaluationsUsing(profile.getId())).thenReturn(1L);

    CommunityProfileDto result =
        service.update(
            profile.getId(),
            new CreateCommunityProfileDto("Otro", null, "5.0", Set.of(other.getId())));

    assertTrue(result.inUse());
    assertFalse(result.locked());
    assertEquals(Set.of(other.getId()), result.controlIds());
  }

  @Test
  void anUnusedProfileCanChangeItsCatalogVersion() {
    UUID id = existingProfile();
    CatalogVersion next = CatalogVersion.builder().version("6.0").build();
    control.getRequirement().setVersion(next);
    when(controlRepo.findAllById(Set.of(control.getId()))).thenReturn(List.of(control));

    CommunityProfileDto result =
        service.update(
            id, new CreateCommunityProfileDto("PYME", null, "6.0", Set.of(control.getId())));

    assertEquals("6.0", result.catalogVersion());
    assertFalse(result.inUse());
  }

  private UUID existingProfile() {
    UUID id = UUID.randomUUID();
    when(repo.findByIdForChange(id))
        .thenReturn(Optional.of(CommunityProfile.builder().id(id).catalogVersion("5.0").build()));
    return id;
  }

  /** Perfil «PYME» con un control, usado por una evaluación en el estado indicado. */
  private CommunityProfile lockedProfile(Evaluation.Status status, OffsetDateTime approvedAt) {
    CommunityProfile profile =
        CommunityProfile.builder()
            .id(UUID.randomUUID())
            .name("PYME")
            .description("desc")
            .catalogVersion("5.0")
            .controls(new HashSet<>(Set.of(control)))
            .build();
    Evaluation evaluation =
        Evaluation.builder()
            .id(UUID.randomUUID())
            .communityProfile(profile)
            .status(status)
            .approvedAt(approvedAt)
            .build();
    when(repo.findById(profile.getId())).thenReturn(Optional.of(profile));
    when(repo.findByIdForChange(profile.getId())).thenReturn(Optional.of(profile));
    when(repo.findClosedEvaluationsUsing(List.of(profile.getId()))).thenReturn(List.of(evaluation));
    when(controlRepo.findAllById(Set.of(other.getId()))).thenReturn(List.of(other));
    return profile;
  }
}
