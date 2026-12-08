package uy.edu.prisma.web.controller;

import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import uy.edu.prisma.application.AgreementService;
import uy.edu.prisma.web.dto.AgreementDtos.AcceptAgreementDto;
import uy.edu.prisma.web.dto.AgreementDtos.AgreementDocumentDto;
import uy.edu.prisma.web.dto.AgreementDtos.AgreementStatusDto;

/**
 * Términos de uso y política de privacidad. El texto es público (SecurityConfig): se puede leer
 * antes de ingresar. Consultar el estado propio y aceptar requieren sesión, con cualquier rol.
 */
@RestController
@RequestMapping("/api/agreement")
public class AgreementController {

  private final AgreementService service;

  public AgreementController(AgreementService service) {
    this.service = service;
  }

  @GetMapping
  public ResponseEntity<AgreementDocumentDto> document() {
    return ResponseEntity.ok(service.document());
  }

  @GetMapping("/status")
  public ResponseEntity<AgreementStatusDto> status() {
    return ResponseEntity.ok(service.status());
  }

  @PostMapping("/acceptance")
  public ResponseEntity<AgreementStatusDto> accept(@Valid @RequestBody AcceptAgreementDto dto) {
    return ResponseEntity.ok(service.accept(dto.version()));
  }
}
