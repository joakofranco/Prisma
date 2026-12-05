package uy.edu.prisma.application;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.core.io.Resource;

/**
 * Texto de los términos de uso y la política de privacidad tal como está en el archivo versionado:
 * un encabezado entre líneas {@code ---} con {@code version} y {@code status}, y el texto en
 * Markdown. La versión es la que obliga a volver a aceptar; el hash identifica el texto exacto.
 */
public record AgreementDocument(String version, String status, String content, String sha256) {

  public static final String PRELIMINARY = "preliminar";
  public static final String APPROVED = "aprobado";

  private static final Pattern FILE =
      Pattern.compile("\\A---\\n(?<header>.*?)\\n---\\n(?<body>.*)\\z", Pattern.DOTALL);
  private static final Pattern VERSION = Pattern.compile("[0-9A-Za-z][0-9A-Za-z.-]{0,19}");

  public boolean preliminary() {
    return !APPROVED.equals(status);
  }

  /** Lee e interpreta el archivo. Se llama una vez, al arrancar (ver AgreementConfig). */
  public static AgreementDocument load(Resource location) {
    try (InputStream in = location.getInputStream()) {
      return parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
    } catch (IOException e) {
      throw new IllegalStateException("No se pudo leer el texto de los términos: " + location, e);
    }
  }

  /**
   * Interpreta el archivo. Falla ante cualquier dato que falte o no se entienda: es preferible que
   * la aplicación no arranque a pedir que se acepte un texto mal identificado.
   */
  public static AgreementDocument parse(String raw) {
    String normalized = raw.replace("﻿", "").replace("\r\n", "\n");
    Matcher file = FILE.matcher(normalized);
    if (!file.matches()) {
      throw new IllegalStateException(
          "El texto de los términos debe empezar con un encabezado entre líneas «---»");
    }
    Map<String, String> header = new HashMap<>();
    for (String line : file.group("header").split("\n")) {
      int colon = line.indexOf(':');
      if (colon > 0) {
        header.put(line.substring(0, colon).strip(), unquote(line.substring(colon + 1).strip()));
      }
    }
    String version = header.getOrDefault("version", "");
    if (!VERSION.matcher(version).matches()) {
      throw new IllegalStateException(
          "El texto de los términos necesita «version» (hasta 20 letras, números, puntos o"
              + " guiones)");
    }
    String status = header.getOrDefault("status", "");
    if (!PRELIMINARY.equals(status) && !APPROVED.equals(status)) {
      throw new IllegalStateException(
          "El «status» del texto de los términos debe ser «preliminar» o «aprobado»");
    }
    String content = file.group("body").strip();
    if (content.isEmpty()) {
      throw new IllegalStateException("El texto de los términos está vacío");
    }
    return new AgreementDocument(version, status, content, sha256Of(content));
  }

  private static String unquote(String value) {
    if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
      return value.substring(1, value.length() - 1);
    }
    return value;
  }

  private static String sha256Of(String content) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(digest.digest(content.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 no disponible", e);
    }
  }
}
