package uy.edu.prisma.application;

import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uy.edu.prisma.domain.entity.AgreementAcceptance;
import uy.edu.prisma.domain.entity.User;
import uy.edu.prisma.domain.exception.ConflictException;
import uy.edu.prisma.domain.exception.InvalidRequestException;
import uy.edu.prisma.domain.repository.AgreementAcceptanceRepository;
import uy.edu.prisma.web.dto.AgreementDtos.AgreementDocumentDto;
import uy.edu.prisma.web.dto.AgreementDtos.AgreementStatusDto;

/**
 * Términos de uso y política de privacidad (RNF-PRV-02 y 03): sirve el texto vigente y registra
 * quién aceptó qué versión. El texto sale de un archivo versionado del repositorio; publicar uno
 * nuevo es cambiar ese archivo y su versión, y eso obliga a todos a aceptar de nuevo.
 */
@Service
@Transactional
public class AgreementService {

  private final AgreementDocument document;
  private final AgreementAcceptanceRepository repo;
  private final CurrentUserService currentUser;
  private final AuditLogService auditLog;

  public AgreementService(
      AgreementDocument document,
      AgreementAcceptanceRepository repo,
      CurrentUserService currentUser,
      AuditLogService auditLog) {
    this.document = document;
    this.repo = repo;
    this.currentUser = currentUser;
    this.auditLog = auditLog;
  }

  public AgreementDocumentDto document() {
    return new AgreementDocumentDto(
        document.version(), document.status(), document.preliminary(), document.content());
  }

  /**
   * Si la persona a quien corresponde el token (ver {@link CurrentUserService#userFor}) aceptó la
   * versión vigente. Sin token o sin ficha: no.
   */
  @Transactional(readOnly = true)
  public boolean hasAccepted(Jwt jwt) {
    return jwt != null
        && currentUser
            .userFor(jwt)
            .map(u -> repo.existsByUserIdAndVersion(u.getId(), document.version()))
            .orElse(false);
  }

  @Transactional(readOnly = true)
  public AgreementStatusDto status() {
    return currentUser
        .currentUser()
        .flatMap(u -> repo.findByUserIdAndVersion(u.getId(), document.version()))
        .map(this::accepted)
        .orElseGet(
            () -> new AgreementStatusDto(document.version(), document.status(), false, null));
  }

  /**
   * Registra la aceptación de la versión que la persona leyó. Repetirla no cambia la fecha original
   * ni vuelve a escribir en la bitácora.
   */
  public AgreementStatusDto accept(String version) {
    User user =
        currentUser
            .currentUser()
            .orElseThrow(
                () ->
                    new InvalidRequestException(
                        "Tu cuenta no está registrada en PRISMA; contactá a un administrador"));
    if (!document.version().equals(version)) {
      throw new ConflictException(
          "El texto cambió mientras lo leías: revisá la versión vigente antes de aceptar");
    }
    if (repo.insertIfAbsent(user.getId(), document.version(), document.sha256()) == 1) {
      // La versión y el hash salen del archivo y están acotados (ver AgreementDocument).
      auditLog.record(
          "ACCEPT_AGREEMENT",
          "user:" + user.getId(),
          "{\"version\":\"%s\",\"status\":\"%s\",\"sha256\":\"%s\"}"
              .formatted(document.version(), document.status(), document.sha256()));
    }
    return status();
  }

  private AgreementStatusDto accepted(AgreementAcceptance acceptance) {
    return new AgreementStatusDto(
        document.version(), document.status(), true, acceptance.getAcceptedAt());
  }
}
