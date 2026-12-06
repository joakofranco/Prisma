package uy.edu.prisma.web.controller;

import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import uy.edu.prisma.application.DashboardService;
import uy.edu.prisma.web.dto.Dto.DashboardStatsDto;
import uy.edu.prisma.web.dto.Dto.MaturityByFunctionViewDto;

@RestController
@RequestMapping("/api/dashboard")
public class DashboardController {

  private final DashboardService service;

  public DashboardController(DashboardService service) {
    this.service = service;
  }

  @GetMapping("/stats")
  public ResponseEntity<DashboardStatsDto> stats() {
    return ResponseEntity.ok(service.getStats());
  }

  /**
   * Tarjeta «Madurez por Función», para cualquier usuario autenticado; el alcance por organización
   * lo aplica el servicio.
   */
  @GetMapping("/maturity-by-function")
  public ResponseEntity<MaturityByFunctionViewDto> maturityByFunction(
      @RequestParam(required = false) UUID organizationId,
      @RequestParam(required = false) UUID evaluationId) {
    return ResponseEntity.ok(service.getMaturityByFunction(organizationId, evaluationId));
  }
}
