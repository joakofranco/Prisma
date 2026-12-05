package uy.edu.prisma.application;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import uy.edu.prisma.domain.repository.EvidenceRepository;
import uy.edu.prisma.web.dto.Dto.EvidenceCitationDto;

/**
 * Dónde buscar las citas de un control: las evidencias vinculadas a él más las que no tienen ningún
 * control asignado (D7). Los vínculos viven solo en la base: el índice de backend-ai no los conoce,
 * así que vincular o desvincular no obliga a reindexar.
 */
final class CitationScope {

  private final List<UUID> evidenceIds;
  private final Set<UUID> unassigned;

  private CitationScope(List<UUID> evidenceIds, Set<UUID> unassigned) {
    this.evidenceIds = evidenceIds;
    this.unassigned = unassigned;
  }

  static CitationScope of(EvidenceRepository repo, UUID evaluationId, UUID controlId) {
    List<UUID> ids = new ArrayList<>(repo.findIdsLinkedToControl(evaluationId, controlId));
    Set<UUID> unassigned = new HashSet<>(repo.findUnassignedIds(evaluationId));
    ids.addAll(unassigned);
    return new CitationScope(List.copyOf(ids), unassigned);
  }

  List<UUID> evidenceIds() {
    return List.copyOf(evidenceIds);
  }

  /** Marca «sin control asignado» las citas que salen de evidencia global. */
  List<EvidenceCitationDto> mark(List<EvidenceCitationDto> citations) {
    return citations.stream()
        .map(c -> c.withUnassigned(c.evidenceId() != null && unassigned.contains(c.evidenceId())))
        .toList();
  }
}
