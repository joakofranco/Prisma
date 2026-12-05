package uy.edu.prisma.application;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uy.edu.prisma.domain.entity.CatalogControl;
import uy.edu.prisma.domain.entity.CommunityProfile;
import uy.edu.prisma.domain.exception.ConflictException;
import uy.edu.prisma.domain.exception.InvalidRequestException;
import uy.edu.prisma.domain.exception.ResourceNotFoundException;
import uy.edu.prisma.domain.repository.CatalogControlRepository;
import uy.edu.prisma.domain.repository.CommunityProfileRepository;
import uy.edu.prisma.web.dto.Dto.CommunityProfileDto;
import uy.edu.prisma.web.dto.Dto.CommunityProfileSummaryDto;
import uy.edu.prisma.web.dto.Dto.CreateCommunityProfileDto;

/**
 * Perfiles comunitarios: subconjuntos curados de controles del catálogo (ver comentario en {@link
 * CommunityProfile}). Es catálogo de referencia compartido entre organizaciones (como el propio
 * catálogo MCU 5.0), no dato con aislamiento por tenant: cualquier usuario autenticado puede
 * listarlos/verlos, pero solo PRISMA_ADMIN puede crearlos/editarlos/borrarlos (aplicado en el
 * controller).
 *
 * <p>Un perfil usado por una evaluación aprobada (criterio de los reportes, {@link
 * ReportService#isReportable}) queda bloqueado: el objetivo y la brecha se calculan al leer, así
 * que cambiarlo o borrarlo cambiaría los reportes de esa evaluación. Solo admite editar la
 * descripción, que no figura en ningún reporte; para cambiar el resto se crea otro perfil.
 *
 * <p>Con cualquier evaluación que lo use, aprobada o no, tampoco cambia la versión de catálogo: la
 * evaluación conserva la suya y quedaría con un perfil de otra.
 */
@Service
@Transactional
public class CommunityProfileService {

  private final CommunityProfileRepository repo;
  private final CatalogControlRepository controlRepo;

  public CommunityProfileService(
      CommunityProfileRepository repo, CatalogControlRepository controlRepo) {
    this.repo = repo;
    this.controlRepo = controlRepo;
  }

  @Transactional(readOnly = true)
  public List<CommunityProfileSummaryDto> listByVersion(String catalogVersion) {
    List<CommunityProfile> profiles = repo.findByCatalogVersionOrderByNameAsc(catalogVersion);
    List<UUID> ids = profiles.stream().map(CommunityProfile::getId).toList();
    Set<UUID> locked = approvedUses(ids).keySet();
    Set<UUID> inUse = ids.isEmpty() ? Set.of() : new HashSet<>(repo.findIdsInUse(ids));
    return profiles.stream()
        .map(p -> toSummaryDto(p, locked.contains(p.getId()), inUse.contains(p.getId())))
        .toList();
  }

  @Transactional(readOnly = true)
  public CommunityProfileDto getById(UUID id) {
    return toDto(findOrThrow(id), approvedUseCount(id) > 0, repo.countEvaluationsUsing(id) > 0);
  }

  public CommunityProfileDto create(CreateCommunityProfileDto dto) {
    CommunityProfile profile =
        CommunityProfile.builder()
            .name(dto.name())
            .description(dto.description())
            .catalogVersion(dto.catalogVersion())
            .controls(resolveControls(dto.controlIds(), dto.catalogVersion()))
            .build();
    return toDto(repo.save(profile), false, false);
  }

  public CommunityProfileDto update(UUID id, CreateCommunityProfileDto dto) {
    CommunityProfile profile = findForChange(id);
    long approved = approvedUseCount(id);
    if (approved > 0) {
      assertOnlyDescriptionChanges(profile, dto, approved);
      profile.setDescription(dto.description());
      return toDto(profile, true, true);
    }
    long evaluations = repo.countEvaluationsUsing(id);
    if (evaluations > 0 && !Objects.equals(profile.getCatalogVersion(), dto.catalogVersion())) {
      throw new ConflictException(
          "No se puede cambiar la versión de catálogo del perfil: "
              + usesText(evaluations)
              + ". Para otra versión, cree un perfil nuevo.",
          "catalogVersion");
    }
    profile.setName(dto.name());
    profile.setDescription(dto.description());
    profile.setCatalogVersion(dto.catalogVersion());
    profile.setControls(resolveControls(dto.controlIds(), dto.catalogVersion()));
    // `profile` ya es la instancia administrada de la consulta: el dirty-checking de JPA
    // persiste los cambios al hacer commit, sin necesidad de un save() explícito (ver el mismo
    // patrón resuelto antes en EvidenceService/UserService).
    return toDto(profile, false, evaluations > 0);
  }

  public void delete(UUID id) {
    findForChange(id);
    long approved = approvedUseCount(id);
    if (approved > 0) {
      throw new ConflictException(
          "No se puede eliminar el perfil: "
              + approvedUsesText(approved)
              + " y sus reportes dependen de él.");
    }
    // Antes las evaluaciones que usaban el perfil quedaban con community_profile_id NULL (ON DELETE
    // SET NULL en la FK) y pasaban a verse, en silencio, como "catálogo completo": cambiaba cuántos
    // controles tenía que responder una evaluación ya armada y sus resultados dejaban de coincidir
    // con lo que se había evaluado. Ahora se bloquea mientras alguna evaluación lo use (la FK sigue
    // como red de seguridad).
    long evaluations = repo.countEvaluationsUsing(id);
    if (evaluations > 0) {
      throw new InvalidRequestException(
          "No se puede eliminar el perfil: "
              + usesText(evaluations)
              + ". Cambie el perfil de esas evaluaciones o elimínelas primero.");
    }
    repo.deleteById(id);
  }

  private CommunityProfile findOrThrow(UUID id) {
    return repo.findById(id)
        .orElseThrow(() -> new ResourceNotFoundException("Perfil comunitario", id));
  }

  // Toma el bloqueo de la fila antes de mirar las evaluaciones (ver findByIdForChange).
  private CommunityProfile findForChange(UUID id) {
    return repo.findByIdForChange(id)
        .orElseThrow(() -> new ResourceNotFoundException("Perfil comunitario", id));
  }

  /** Cuántas evaluaciones aprobadas usan cada perfil; los que no tienen ninguna no figuran. */
  private Map<UUID, Long> approvedUses(Collection<UUID> profileIds) {
    if (profileIds.isEmpty()) {
      return Map.of();
    }
    return repo.findClosedEvaluationsUsing(profileIds).stream()
        .filter(ReportService::isReportable)
        .collect(
            Collectors.groupingBy(e -> e.getCommunityProfile().getId(), Collectors.counting()));
  }

  private long approvedUseCount(UUID profileId) {
    return approvedUses(List.of(profileId)).getOrDefault(profileId, 0L);
  }

  private static String usesText(long count) {
    return count == 1 ? "1 evaluación lo usa" : count + " evaluaciones lo usan";
  }

  private static String approvedUsesText(long count) {
    return count == 1 ? "1 evaluación aprobada lo usa" : count + " evaluaciones aprobadas lo usan";
  }

  private static void assertOnlyDescriptionChanges(
      CommunityProfile profile, CreateCommunityProfileDto dto, long approved) {
    Set<UUID> current =
        profile.getControls().stream().map(CatalogControl::getId).collect(Collectors.toSet());
    if (!Objects.equals(profile.getName(), dto.name())
        || !Objects.equals(profile.getCatalogVersion(), dto.catalogVersion())
        || !current.equals(dto.controlIds())) {
      throw new ConflictException(
          "No se pueden cambiar el nombre, la versión de catálogo ni los controles del perfil: "
              + approvedUsesText(approved)
              + ". Solo se puede editar la descripción; para cambiar lo demás, cree un perfil nuevo"
              + " a partir de este.");
    }
  }

  private Set<CatalogControl> resolveControls(Set<UUID> controlIds, String catalogVersion) {
    if (controlIds.isEmpty()) {
      throw new InvalidRequestException("El perfil debe incluir al menos un control");
    }
    List<CatalogControl> found = controlRepo.findAllById(controlIds);
    if (found.size() != controlIds.size()) {
      throw new InvalidRequestException("Uno o más de los controles indicados no existen");
    }
    for (CatalogControl control : found) {
      // El requisito ahora tiene su propia FK directa a la version del catalogo (ya no hace falta
      // pasar por una subcategoria -- puede tener varias, ver CatalogRequirementSubcategory).
      String controlVersion = control.getRequirement().getVersion().getVersion();
      if (!controlVersion.equals(catalogVersion)) {
        throw new InvalidRequestException(
            "El control "
                + control.getCode()
                + " no pertenece a la versión de catálogo "
                + catalogVersion);
      }
    }
    return new HashSet<>(found);
  }

  private CommunityProfileSummaryDto toSummaryDto(
      CommunityProfile p, boolean locked, boolean inUse) {
    return new CommunityProfileSummaryDto(
        p.getId(),
        p.getName(),
        p.getDescription(),
        p.getCatalogVersion(),
        p.getControls().size(),
        locked,
        inUse);
  }

  private CommunityProfileDto toDto(CommunityProfile p, boolean locked, boolean inUse) {
    return new CommunityProfileDto(
        p.getId(),
        p.getName(),
        p.getDescription(),
        p.getCatalogVersion(),
        p.getControls().stream().map(CatalogControl::getId).collect(Collectors.toSet()),
        p.getCreatedAt(),
        locked,
        inUse);
  }
}
