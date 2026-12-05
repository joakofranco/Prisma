package uy.edu.prisma.domain;

/**
 * Política de contraseñas (RF-AUTH-02). Quien la hace cumplir en todos los caminos (incluidas las
 * pantallas de Keycloak) es el realm: ver {@code passwordPolicy} en
 * infra/keycloak/realm-prisma.json y scripts/keycloak/apply-auth-policy.sh. Acá se repiten las
 * reglas que backend-core puede revisar antes de llamar a Keycloak; el historial (no repetir las
 * últimas 5) solo lo conoce Keycloak.
 *
 * <p>Se aplica únicamente a contraseñas NUEVAS: las que ya existen siguen sirviendo hasta el
 * próximo cambio.
 */
public final class PasswordPolicy {

  public static final int MIN_LENGTH = 12;
  public static final int HISTORY = 5;

  public static final String REQUIREMENTS_MESSAGE =
      "La contraseña debe tener al menos 12 caracteres e incluir una mayúscula, una minúscula, un"
          + " número y un símbolo";
  public static final String SAME_AS_EMAIL_MESSAGE = "La contraseña no puede ser igual al email";
  public static final String SAME_AS_CURRENT_MESSAGE =
      "La contraseña nueva debe ser distinta a la actual";
  public static final String REUSED_MESSAGE =
      "La contraseña no puede repetir ninguna de las últimas 5 (incluida la actual)";

  private PasswordPolicy() {}

  /**
   * Largo mínimo y las cuatro clases de caracteres. Cada clase se cuenta como lo hace Keycloak (por
   * {@link Character}): las letras con tilde y la ñ valen como mayúscula o minúscula, y es símbolo
   * todo lo que no sea letra ni dígito.
   */
  public static boolean meetsRequirements(String password) {
    if (password == null || password.length() < MIN_LENGTH) {
      return false;
    }
    boolean upper = false;
    boolean lower = false;
    boolean digit = false;
    boolean symbol = false;
    for (int i = 0; i < password.length(); i++) {
      char c = password.charAt(i);
      upper |= Character.isUpperCase(c);
      lower |= Character.isLowerCase(c);
      digit |= Character.isDigit(c);
      symbol |= !Character.isLetterOrDigit(c);
    }
    return upper && lower && digit && symbol;
  }

  /** Sin distinguir mayúsculas: el email tampoco las distingue al iniciar sesión. */
  public static boolean isSameAsEmail(String password, String email) {
    return password != null && email != null && password.equalsIgnoreCase(email);
  }
}
