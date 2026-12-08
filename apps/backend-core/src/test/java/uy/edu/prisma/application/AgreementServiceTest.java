package uy.edu.prisma.application;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.security.oauth2.jwt.Jwt;
import uy.edu.prisma.domain.entity.AgreementAcceptance;
import uy.edu.prisma.domain.entity.User;
import uy.edu.prisma.domain.exception.ConflictException;
import uy.edu.prisma.domain.exception.InvalidRequestException;
import uy.edu.prisma.domain.repository.AgreementAcceptanceRepository;

@ExtendWith(MockitoExtension.class)
class AgreementServiceTest {

  @Mock private AgreementAcceptanceRepository repo;
  @Mock private CurrentUserService currentUser;
  @Mock private AuditLogService auditLog;

  private final User user = User.builder().id(UUID.randomUUID()).email("ana@prisma.uy").build();
  private AgreementService service;

  private static Resource file(String version) {
    return new ByteArrayResource(
        ("---\nversion: \"" + version + "\"\nstatus: preliminar\n---\ntexto " + version)
            .getBytes(StandardCharsets.UTF_8));
  }

  private AgreementService serviceWith(Resource resource) {
    return new AgreementService(AgreementDocument.load(resource), repo, currentUser, auditLog);
  }

  @BeforeEach
  void setUp() {
    service = serviceWith(file("0.1"));
  }

  @Test
  void servesTheTextOfTheFile() {
    assertEquals("0.1", service.document().version());
    assertTrue(service.document().preliminary());
    assertEquals("texto 0.1", service.document().content());
  }

  @Test
  void acceptingRecordsUserVersionAndWritesTheAuditLog() {
    when(currentUser.currentUser()).thenReturn(Optional.of(user));
    when(repo.insertIfAbsent(eq(user.getId()), eq("0.1"), anyString())).thenReturn(1);
    OffsetDateTime when = OffsetDateTime.now();
    when(repo.findByUserIdAndVersion(user.getId(), "0.1"))
        .thenReturn(
            Optional.of(AgreementAcceptance.builder().version("0.1").acceptedAt(when).build()));

    var status = service.accept("0.1");

    assertTrue(status.accepted());
    assertEquals(when, status.acceptedAt());
    ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
    verify(auditLog).record(eq("ACCEPT_AGREEMENT"), eq("user:" + user.getId()), payload.capture());
    assertTrue(payload.getValue().contains("\"version\":\"0.1\""));
    assertTrue(payload.getValue().contains("\"sha256\":\""));
  }

  @Test
  void acceptingTwiceDoesNotWriteASecondAuditEntry() {
    when(currentUser.currentUser()).thenReturn(Optional.of(user));
    when(repo.insertIfAbsent(any(), any(), any())).thenReturn(0);
    when(repo.findByUserIdAndVersion(user.getId(), "0.1"))
        .thenReturn(Optional.of(AgreementAcceptance.builder().version("0.1").build()));

    assertTrue(service.accept("0.1").accepted());

    verifyNoInteractions(auditLog);
  }

  @Test
  void rejectsAcceptingAVersionThatIsNotTheCurrentOne() {
    when(currentUser.currentUser()).thenReturn(Optional.of(user));

    assertThrows(ConflictException.class, () -> service.accept("0.0"));

    verify(repo, never()).insertIfAbsent(any(), any(), any());
    verifyNoInteractions(auditLog);
  }

  @Test
  void aSessionWithoutAUserRecordCannotAccept() {
    when(currentUser.currentUser()).thenReturn(Optional.empty());

    assertThrows(InvalidRequestException.class, () -> service.accept("0.1"));
    assertFalse(service.status().accepted());
    verifyNoInteractions(repo, auditLog);
  }

  @Test
  void changingTheFileAsksAboutTheNewVersion() {
    AgreementService updated = serviceWith(file("1.0"));

    Jwt jwt = token();
    when(currentUser.userFor(jwt)).thenReturn(Optional.of(user));

    assertFalse(updated.hasAccepted(jwt));

    verify(repo).existsByUserIdAndVersion(user.getId(), "1.0");
  }

  @Test
  void theAcceptanceThatCountsIsTheOneOfTheRecordOfTheToken() {
    Jwt jwt = token();
    when(currentUser.userFor(jwt)).thenReturn(Optional.of(user));
    when(repo.existsByUserIdAndVersion(user.getId(), "0.1")).thenReturn(true);

    assertTrue(service.hasAccepted(jwt));
  }

  @Test
  void aTokenWithoutAUserRecordHasNotAccepted() {
    Jwt jwt = token();
    when(currentUser.userFor(jwt)).thenReturn(Optional.empty());

    assertFalse(service.hasAccepted(jwt));
    assertFalse(service.hasAccepted(null));
    verifyNoInteractions(repo);
  }

  private static Jwt token() {
    return Jwt.withTokenValue("t").header("alg", "none").claim("email", "ana@prisma.uy").build();
  }

  @Test
  void failsToStartWhenTheFileIsMissing() {
    Resource missing = new ClassPathResource("agreement/no-existe.md");

    assertThrows(IllegalStateException.class, () -> serviceWith(missing));
  }

  @Test
  void aReadErrorIsReportedAtStartup() {
    Resource broken =
        new ByteArrayResource(new byte[0]) {
          @Override
          public java.io.InputStream getInputStream() throws IOException {
            throw new IOException("disco");
          }
        };

    assertThrows(IllegalStateException.class, () -> serviceWith(broken));
  }
}
