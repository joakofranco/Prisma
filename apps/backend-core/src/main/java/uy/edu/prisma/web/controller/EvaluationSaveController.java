package uy.edu.prisma.web.controller;

import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import uy.edu.prisma.application.EvaluationSaveService;
import uy.edu.prisma.web.dto.Dto.EvaluationResponseDto;
import uy.edu.prisma.web.dto.Dto.SaveProgressDto;
import uy.edu.prisma.web.dto.Dto.SaveProgressResultDto;
import uy.edu.prisma.web.dto.Dto.SaveResponseDto;
import uy.edu.prisma.web.dto.Dto.SaveSubcategoryCommentDto;
import uy.edu.prisma.web.dto.Dto.SubcategoryCommentDto;

/** Escritura de la autoevaluación. La lectura está en {@link EvaluationController}. */
@RestController
@RequestMapping("/api/evaluations")
public class EvaluationSaveController {

  private final EvaluationSaveService service;

  public EvaluationSaveController(EvaluationSaveService service) {
    this.service = service;
  }

  @PostMapping("/{id}/save")
  @PreAuthorize("hasAnyRole('PRISMA_ADMIN','INTERNAL_EVALUATOR','ORG_RESPONSIBLE')")
  public ResponseEntity<SaveProgressResultDto> save(
      @PathVariable UUID id, @Valid @RequestBody SaveProgressDto dto) {
    return ResponseEntity.ok(service.save(id, dto));
  }

  @PostMapping("/{id}/responses")
  @PreAuthorize("hasAnyRole('PRISMA_ADMIN','INTERNAL_EVALUATOR','ORG_RESPONSIBLE')")
  public ResponseEntity<EvaluationResponseDto> saveResponse(
      @PathVariable UUID id, @Valid @RequestBody SaveResponseDto dto) {
    return ResponseEntity.ok(service.saveResponse(id, dto));
  }

  @PutMapping("/{id}/subcategory-comments/{subcategoryId}")
  @PreAuthorize("hasAnyRole('PRISMA_ADMIN','INTERNAL_EVALUATOR','ORG_RESPONSIBLE')")
  public ResponseEntity<SubcategoryCommentDto> saveSubcategoryComment(
      @PathVariable UUID id,
      @PathVariable UUID subcategoryId,
      @Valid @RequestBody SaveSubcategoryCommentDto dto) {
    return ResponseEntity.ok(service.saveSubcategoryComment(id, subcategoryId, dto));
  }
}
