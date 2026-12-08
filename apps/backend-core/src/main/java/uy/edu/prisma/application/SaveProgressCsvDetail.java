package uy.edu.prisma.application;

import java.util.ArrayList;
import java.util.List;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Texto de la columna «Detalle» del CSV de la bitácora para una entrada {@code SAVE_PROGRESS} (las
 * mismas frases que muestra la pantalla de actividad), en una sola línea.
 */
final class SaveProgressCsvDetail {

  /** Una celda de Excel admite 32.767 caracteres: se corta antes, en un cambio entero. */
  static final int MAX_LENGTH = 32_000;

  private static final String SEPARATOR = " | ";
  private static final ObjectMapper JSON = JsonMapper.builder().configureForJackson2().build();

  private SaveProgressCsvDetail() {}

  /** Vacío si el contenido no se entiende. */
  static String describe(String payload) {
    if (payload == null) {
      return "";
    }
    JsonNode data;
    try {
      data = JSON.readTree(payload);
    } catch (JacksonException e) {
      return "";
    }
    List<String> lines = new ArrayList<>();
    for (JsonNode c : data.path("controls")) {
      List<String> parts = new ArrayList<>();
      if (!c.path("from").equals(c.path("to"))) {
        parts.add(
            answer(c.path("from"))
                + " -> "
                + answer(c.path("to"))
                + (c.path("automatic").asBoolean(false) ? " (automático)" : ""));
      }
      if (c.path("observationsChanged").asBoolean(false)) {
        parts.add("observación modificada");
      }
      lines.add(
          "Control " + c.path("code").asString("") + ": " + String.join("; ", parts) + others(c));
    }
    for (JsonNode c : data.path("subcategoryComments")) {
      String change =
          switch (c.path("change").asString("")) {
            case "ADDED" -> "agregado";
            case "REMOVED" -> "eliminado";
            default -> "modificado";
          };
      lines.add("Comentario de «" + c.path("name").asString("") + "»: " + change + others(c));
    }
    if (lines.isEmpty()) {
      return "";
    }
    String origin =
        switch (data.path("origin").asString("")) {
          case "STATUS_CHANGE" -> "Cambios pendientes registrados al cambiar el estado";
          case "DELETE" -> "Cambios pendientes registrados al eliminar la evaluación";
          default -> "Guardado manual";
        };
    return join(origin, lines);
  }

  private static String join(String origin, List<String> lines) {
    StringBuilder text = new StringBuilder(origin);
    // Lugar reservado para el aviso de que quedaron cambios afuera.
    int limit = MAX_LENGTH - 100;
    for (int i = 0; i < lines.size(); i++) {
      String line = lines.get(i).replaceAll("[\\r\\n\\t]+", " ");
      if (text.length() + SEPARATOR.length() + line.length() > limit) {
        return text.append(SEPARATOR)
            .append("(y ")
            .append(lines.size() - i)
            .append(" cambios más que no entran en la celda)")
            .toString();
      }
      text.append(SEPARATOR).append(line);
    }
    return text.toString();
  }

  private static String answer(JsonNode value) {
    if (!value.isBoolean()) {
      return "sin respuesta";
    }
    return value.asBoolean() ? "Cumple" : "No cumple";
  }

  private static String others(JsonNode change) {
    return change.has("changedBy") ? " (incluye cambios de otro usuario)" : "";
  }
}
