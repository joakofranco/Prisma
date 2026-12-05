package uy.edu.prisma.web.dto;

import static org.junit.jupiter.api.Assertions.*;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import uy.edu.prisma.domain.PasswordPolicy;
import uy.edu.prisma.web.dto.Dto.ChangePasswordDto;
import uy.edu.prisma.web.dto.Dto.CreateUserDto;

/** RF-AUTH-02: toda contraseña nueva que entra por la API cumple la política. */
class PasswordValidationTest {

  private static ValidatorFactory factory;
  private static Validator validator;

  @BeforeAll
  static void setUp() {
    factory = Validation.buildDefaultValidatorFactory();
    validator = factory.getValidator();
  }

  @AfterAll
  static void tearDown() {
    factory.close();
  }

  private static List<String> messages(Object dto) {
    return validator.validate(dto).stream()
        .map(v -> v.getPropertyPath() + ": " + v.getMessage())
        .toList();
  }

  private static CreateUserDto user(String password) {
    return new CreateUserDto("a@test.com", "Ana", "Perez", null, Set.of("VIEWER"), password);
  }

  @ParameterizedTest
  @ValueSource(strings = {"Ab1-corta", "sinmayuscula-123", "SinSimbolo123456"})
  void rejectsAWeakPasswordWhenCreatingOrEditingAUser(String password) {
    assertEquals(
        List.of("password: " + PasswordPolicy.REQUIREMENTS_MESSAGE), messages(user(password)));
  }

  /** En la edición, null o en blanco es «no cambiar la contraseña»: no bloquea otros cambios. */
  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", "   ", "Valida-Clave-001"})
  void acceptsNoPasswordOrACompliantOne(String password) {
    assertEquals(List.of(), messages(user(password)));
  }

  @Test
  void ownPasswordChangeRequiresTheNewOneToComply() {
    assertEquals(
        List.of("newPassword: " + PasswordPolicy.REQUIREMENTS_MESSAGE),
        messages(new ChangePasswordDto("vieja", "Ab1-corta")));
  }

  /** La actual puede ser anterior a la política: no se le exige. */
  @Test
  void ownPasswordChangeDoesNotValidateTheCurrentOne() {
    assertEquals(List.of(), messages(new ChangePasswordDto("vieja", "Valida-Clave-001")));
  }
}
