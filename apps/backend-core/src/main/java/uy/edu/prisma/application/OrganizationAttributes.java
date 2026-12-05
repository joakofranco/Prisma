package uy.edu.prisma.application;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import uy.edu.prisma.domain.exception.InvalidRequestException;

/**
 * Valores admitidos para el sector y el tamaño de una organización: los mismos que ofrece el
 * formulario (OrganizationsView.vue). La columna sigue siendo texto y lo guardado es el valor
 * canónico, tal como se muestra en pantalla. La migración V48 corrigió con el mismo criterio de
 * comparación los datos anteriores.
 */
final class OrganizationAttributes {

  static final List<String> SECTORS =
      List.of(
          "Público", "Privado", "Mixto", "Tecnología", "Financiero", "Salud", "Educación", "Otro");

  static final List<String> SIZES = List.of("Micro", "Pequeña", "Mediana", "Grande");

  private OrganizationAttributes() {}

  static String sector(String value, String stored) {
    return resolve(value, stored, SECTORS, OrganizationMessages.INVALID_SECTOR, "sector");
  }

  static String size(String value, String stored) {
    return resolve(value, stored, SIZES, OrganizationMessages.INVALID_SIZE, "size");
  }

  /**
   * Sin texto no hay valor (NULL). Una variante sin tildes o ñ, con otras mayúsculas o con espacios
   * en los extremos se reemplaza por el valor canónico. Un valor fuera de la lista solo se admite
   * si es exactamente el que la organización ya tenía guardado ({@code stored}): así un dato
   * heredado no impide editar el resto de la ficha.
   */
  private static String resolve(
      String value, String stored, List<String> allowed, String message, String field) {
    if (value == null || value.isBlank()) {
      return null;
    }
    String key = comparisonKey(value);
    return allowed.stream()
        .filter(candidate -> comparisonKey(candidate).equals(key))
        .findFirst()
        .orElseGet(
            () -> {
              if (value.equals(stored)) {
                return stored;
              }
              throw new InvalidRequestException(message, field);
            });
  }

  private static String comparisonKey(String text) {
    return Normalizer.normalize(text.strip(), Normalizer.Form.NFD)
        .replaceAll("\\p{M}", "")
        .toLowerCase(Locale.ROOT);
  }
}
