package uy.edu.prisma.web.controller;

import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import uy.edu.prisma.application.EvaluationOrgCommentService;
import uy.edu.prisma.web.dto.Dto.CreateOrgCommentDto;
import uy.edu.prisma.web.dto.Dto.OrgCommentDto;
import uy.edu.prisma.web.dto.Dto.UpdateOrgCommentDto;

/**
 * Comentarios propios del Responsable de Organización. Los lee quien accede a la evaluación; la
 * organización, el estado y la autoría los valida {@link EvaluationOrgCommentService}.
 */
@RestController
@RequestMapping("/api/evaluations/{id}/org-comments")
public class EvaluationOrgCommentController {

  private final EvaluationOrgCommentService service;

  public EvaluationOrgCommentController(EvaluationOrgCommentService service) {
    this.service = service;
  }

  @GetMapping
  public ResponseEntity<List<OrgCommentDto>> list(@PathVariable UUID id) {
    return ResponseEntity.ok(service.list(id));
  }

  @PostMapping
  @PreAuthorize("hasRole('ORG_RESPONSIBLE')")
  public ResponseEntity<OrgCommentDto> create(
      @PathVariable UUID id, @Valid @RequestBody CreateOrgCommentDto dto) {
    return ResponseEntity.status(HttpStatus.CREATED).body(service.create(id, dto));
  }

  @PutMapping("/{commentId}")
  @PreAuthorize("hasRole('ORG_RESPONSIBLE')")
  public ResponseEntity<OrgCommentDto> update(
      @PathVariable UUID id,
      @PathVariable UUID commentId,
      @Valid @RequestBody UpdateOrgCommentDto dto) {
    return ResponseEntity.ok(service.update(id, commentId, dto));
  }

  @DeleteMapping("/{commentId}")
  @PreAuthorize("hasRole('ORG_RESPONSIBLE')")
  public ResponseEntity<Void> delete(@PathVariable UUID id, @PathVariable UUID commentId) {
    service.delete(id, commentId);
    return ResponseEntity.noContent().build();
  }
}
