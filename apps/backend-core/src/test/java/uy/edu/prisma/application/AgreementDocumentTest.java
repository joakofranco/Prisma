package uy.edu.prisma.application;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AgreementDocumentTest {

  private static final String FILE =
      "---\nversion: \"1.0\"\nstatus: aprobado\n---\n\n# Términos\n\nTexto.\n";

  @Test
  void readsVersionStatusAndBody() {
    AgreementDocument document = AgreementDocument.parse(FILE);

    assertEquals("1.0", document.version());
    assertEquals("aprobado", document.status());
    assertFalse(document.preliminary());
    assertEquals("# Términos\n\nTexto.", document.content());
    assertEquals(64, document.sha256().length());
  }

  @Test
  void lineEndingsAndByteOrderMarkDoNotChangeTheText() {
    AgreementDocument windows = AgreementDocument.parse("\uFEFF" + FILE.replace("\n", "\r\n"));

    assertEquals(AgreementDocument.parse(FILE), windows);
  }

  @Test
  void anyChangeInTheTextChangesTheHash() {
    assertNotEquals(
        AgreementDocument.parse(FILE).sha256(),
        AgreementDocument.parse(FILE.replace("Texto.", "Otro texto.")).sha256());
  }

  @Test
  void preliminaryStatusIsFlagged() {
    assertTrue(AgreementDocument.parse(FILE.replace("aprobado", "preliminar")).preliminary());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "# Sin encabezado\n",
        "---\nstatus: aprobado\n---\ntexto",
        "---\nversion: \"1 0\"\nstatus: aprobado\n---\ntexto",
        "---\nversion: \"123456789012345678901\"\nstatus: aprobado\n---\ntexto",
        "---\nversion: \"1.0\"\n---\ntexto",
        "---\nversion: \"1.0\"\nstatus: vigente\n---\ntexto",
        "---\nversion: \"1.0\"\nstatus: aprobado\n---\n   \n",
      })
  void rejectsAFileThatDoesNotIdentifyTheText(String raw) {
    assertThrows(IllegalStateException.class, () -> AgreementDocument.parse(raw));
  }

  // No fija la versión ni el estado: publicar el texto aprobado no debe obligar a tocar pruebas.
  @Test
  void thePublishedFileIsValidAndConsistent() throws IOException {
    AgreementDocument document;
    try (InputStream in = getClass().getResourceAsStream("/agreement/agreement.md")) {
      assertNotNull(in);
      document = AgreementDocument.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
    }

    Matcher shown =
        Pattern.compile("\\*\\*Versión:\\*\\* ([0-9A-Za-z.-]+)").matcher(document.content());
    if (shown.find()) {
      assertEquals(
          document.version(),
          shown.group(1),
          "La versión que muestra el texto no es la del encabezado del archivo");
    }
  }
}
