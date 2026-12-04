package uy.edu.prisma.web.controller;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import uy.edu.prisma.application.EvaluationService;
import uy.edu.prisma.web.dto.Dto.ChangeProfileDto;
import uy.edu.prisma.web.dto.Dto.CreateEvaluationDto;

/**
 * Permisos por rol ejercidos con la seguridad de método real (el @PreAuthorize se evalúa), no solo
 * leyendo la anotación. El límite por organización lo aplica EvaluationService.
 */
class EvaluationControllerRolesTest {

  @Configuration
  @EnableMethodSecurity
  static class MethodSecurity {}

  private final EvaluationService service = mock(EvaluationService.class);
  private AnnotationConfigApplicationContext context;
  private EvaluationController controller;

  @BeforeEach
  void setUp() {
    context = new AnnotationConfigApplicationContext();
    context.register(MethodSecurity.class);
    context.registerBean(EvaluationController.class, () -> new EvaluationController(service));
    context.refresh();
    controller = context.getBean(EvaluationController.class);
  }

  @AfterEach
  void tearDown() {
    SecurityContextHolder.clearContext();
    context.close();
  }

  private static void loginAs(String role) {
    SecurityContextHolder.getContext()
        .setAuthentication(new TestingAuthenticationToken("usuario", "n/a", "ROLE_" + role));
  }

  @ParameterizedTest
  @ValueSource(strings = {"PRISMA_ADMIN", "ORG_RESPONSIBLE", "INTERNAL_EVALUATOR"})
  void theseRolesCreateEvaluationsAndChangeTheirProfile(String role) {
    loginAs(role);
    CreateEvaluationDto create = mock(CreateEvaluationDto.class);
    UUID id = UUID.randomUUID();

    assertDoesNotThrow(() -> controller.create(create));
    assertDoesNotThrow(() -> controller.changeProfile(id, new ChangeProfileDto(null)));

    verify(service, times(1)).create(create);
    verify(service, times(1)).changeProfile(id, null);
  }

  @ParameterizedTest
  @ValueSource(strings = {"AUDITOR", "VIEWER"})
  void theOtherRolesCannotCreateNorChangeTheProfile(String role) {
    loginAs(role);
    CreateEvaluationDto create = mock(CreateEvaluationDto.class);
    UUID id = UUID.randomUUID();

    assertThrows(AccessDeniedException.class, () -> controller.create(create));
    assertThrows(
        AccessDeniedException.class,
        () -> controller.changeProfile(id, new ChangeProfileDto(null)));

    verify(service, never()).create(create);
    verify(service, never()).changeProfile(id, null);
  }

  @ParameterizedTest
  @ValueSource(strings = {"INTERNAL_EVALUATOR", "AUDITOR", "VIEWER"})
  void deletingAnEvaluationDidNotOpenUp(String role) {
    loginAs(role);

    assertThrows(AccessDeniedException.class, () -> controller.delete(UUID.randomUUID()));
  }
}
