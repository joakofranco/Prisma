package uy.edu.prisma.web.controller;

import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import uy.edu.prisma.application.ResponseObservationService;
import uy.edu.prisma.web.dto.Dto.ResponseObservationDto;

/**
 * Observaciones por control de quien respondió, con autor. Solo lectura, con el mismo permiso que
 * las respuestas: cualquiera con acceso a la organización.
 */
@RestController
@RequestMapping("/api/evaluations/{id}/response-observations")
public class ResponseObservationController {

  private final ResponseObservationService service;

  public ResponseObservationController(ResponseObservationService service) {
    this.service = service;
  }

  @GetMapping
  public ResponseEntity<List<ResponseObservationDto>> list(@PathVariable UUID id) {
    return ResponseEntity.ok(service.list(id));
  }
}
