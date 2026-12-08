package uy.edu.prisma.web.dto;

import jakarta.validation.constraints.NotBlank;
import java.time.OffsetDateTime;

/** Términos de uso y política de privacidad (ver AgreementController). */
public final class AgreementDtos {

  private AgreementDtos() {}

  /** Texto vigente. {@code content} es Markdown. */
  public record AgreementDocumentDto(
      String version, String status, boolean preliminary, String content) {}

  /** Situación del usuario actual frente a la versión vigente. */
  public record AgreementStatusDto(
      String version, String status, boolean accepted, OffsetDateTime acceptedAt) {}

  /** La versión que la persona leyó y acepta. */
  public record AcceptAgreementDto(
      @NotBlank(message = "La versión es obligatoria") String version) {}
}
