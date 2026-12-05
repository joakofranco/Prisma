package uy.edu.prisma.domain;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class PasswordPolicyTest {

  @ParameterizedTest
  @ValueSource(
      strings = {"Abcdefgh-123", "Con Espacio 123", "Ñandúes-árbol-1", "Z9!zzzzzzzzzzzzzzzzzzzzz"})
  void acceptsPasswordsWithTwelveCharactersAndTheFourClasses(String password) {
    assertTrue(PasswordPolicy.meetsRequirements(password), password);
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(
      strings = {
        "Abcdefg-123", // 11 caracteres
        "abcdefgh-123", // sin mayúscula
        "ABCDEFGH-123", // sin minúscula
        "Abcdefgh-ijk", // sin número
        "Abcdefgh1234" // sin símbolo
      })
  void rejectsPasswordsThatMissARequirement(String password) {
    assertFalse(PasswordPolicy.meetsRequirements(password), password);
  }

  @Test
  void comparesWithTheEmailIgnoringCase() {
    assertTrue(PasswordPolicy.isSameAsEmail("Ana.Perez-1@Test.com", "ana.perez-1@test.com"));
    assertFalse(PasswordPolicy.isSameAsEmail("Ana.Perez-1@test.com!", "ana.perez-1@test.com"));
    assertFalse(PasswordPolicy.isSameAsEmail(null, "ana@test.com"));
    assertFalse(PasswordPolicy.isSameAsEmail("Abcdefgh-123", null));
  }
}
