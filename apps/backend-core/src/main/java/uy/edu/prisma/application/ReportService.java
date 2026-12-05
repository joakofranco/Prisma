package uy.edu.prisma.application;

import com.lowagie.text.Document;
import com.lowagie.text.DocumentException;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.Image;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.Rectangle;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfContentByte;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfPageEventHelper;
import com.lowagie.text.pdf.PdfWriter;
import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xssf.usermodel.XSSFColor;
import org.apache.poi.xssf.usermodel.XSSFFont;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uy.edu.prisma.domain.entity.AuditControlVerdict;
import uy.edu.prisma.domain.entity.AuditObservation;
import uy.edu.prisma.domain.entity.CatalogCategory;
import uy.edu.prisma.domain.entity.CatalogControl;
import uy.edu.prisma.domain.entity.CatalogSubcategory;
import uy.edu.prisma.domain.entity.Evaluation;
import uy.edu.prisma.domain.entity.Evidence;
import uy.edu.prisma.domain.entity.ImprovementPlan;
import uy.edu.prisma.domain.entity.MaturityResult;
import uy.edu.prisma.domain.entity.User;
import uy.edu.prisma.domain.exception.ConflictException;
import uy.edu.prisma.domain.exception.InvalidRequestException;
import uy.edu.prisma.domain.exception.ResourceNotFoundException;
import uy.edu.prisma.domain.repository.AuditControlVerdictRepository;
import uy.edu.prisma.domain.repository.AuditObservationRepository;
import uy.edu.prisma.domain.repository.CatalogControlRepository;
import uy.edu.prisma.domain.repository.CatalogSubcategoryRepository;
import uy.edu.prisma.domain.repository.EvaluationRepository;
import uy.edu.prisma.domain.repository.EvidenceRepository;
import uy.edu.prisma.domain.repository.ImprovementPlanRepository;
import uy.edu.prisma.domain.repository.MaturityResultRepository;
import uy.edu.prisma.web.dto.Dto.PlanBaselineDto;
import uy.edu.prisma.web.dto.Dto.PlanBaselineItemDto;
import uy.edu.prisma.web.dto.Dto.PlanBaselineSummaryDto;

/**
 * Genera reportes (PDF/XLSX) de madurez para una evaluacion. El estilo (colores, tipografia,
 * layout) espeja el de la UI: mismo azul de marca y misma escala de colores por nivel de madurez
 * que MATURITY_LEVELS/EVALUATION_STATUS_CONFIG en el frontend (utils/constants.ts), para que un
 * reporte descargado se sienta parte de la misma aplicacion.
 */
@Service
@Transactional(readOnly = true)
public class ReportService {

  private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");
  private static final int TOP_GAPS = 5;
  private static final int TOP_ACTIONS = 5;
  // Una acción muy larga no puede romper el límite de dos páginas del reporte ejecutivo.
  private static final int MAX_ACTION_CHARS = 240;

  // Paleta compartida PDF/Excel, igual a MATURITY_LEVELS del frontend.
  private static final Color BRAND = new Color(30, 64, 175); // blue-800
  private static final Color BRAND_LIGHT = new Color(219, 234, 254); // blue-100
  private static final Color SLATE_900 = new Color(15, 23, 42);
  private static final Color SLATE_500 = new Color(100, 116, 139);
  private static final Color SLATE_200 = new Color(226, 232, 240);
  private static final Color SLATE_50 = new Color(248, 250, 252);
  private static final Color DANGER = new Color(220, 38, 38); // red-600

  private final EvaluationRepository evalRepo;
  private final MaturityResultRepository matRepo;
  private final AuditObservationRepository obsRepo;
  private final EvidenceRepository evidenceRepo;
  private final CurrentUserService currentUser;
  private final AuditControlVerdictRepository verdictRepo;
  private final ImprovementPlanRepository planRepo;
  private final CatalogSubcategoryRepository subcategoryRepo;
  private final CatalogControlRepository controlRepo;

  public ReportService(
      EvaluationRepository evalRepo,
      MaturityResultRepository matRepo,
      AuditObservationRepository obsRepo,
      EvidenceRepository evidenceRepo,
      CurrentUserService currentUser,
      AuditControlVerdictRepository verdictRepo,
      ImprovementPlanRepository planRepo,
      CatalogSubcategoryRepository subcategoryRepo,
      CatalogControlRepository controlRepo) {
    this.evalRepo = evalRepo;
    this.matRepo = matRepo;
    this.obsRepo = obsRepo;
    this.evidenceRepo = evidenceRepo;
    this.currentUser = currentUser;
    this.verdictRepo = verdictRepo;
    this.planRepo = planRepo;
    this.subcategoryRepo = subcategoryRepo;
    this.controlRepo = controlRepo;
  }

  // =====================================================================================
  // PDF
  // =====================================================================================

  public byte[] generatePdf(UUID evaluationId) {
    Evaluation eval = loadApproved(evaluationId);
    List<MaturityTargets.Result> results = results(eval);
    Summary summary = summarize(results);
    List<AuditObservation> observations =
        obsRepo.findByEvaluationIdOrderByCreatedAtDesc(evaluationId);
    List<String> auditors = auditorNames(evaluationId);

    try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      // Margen superior de 54 pt en TODAS las paginas: ahi va el encabezado institucional que
      // repite PageEvent (organizacion, evaluacion, version del MCU, fecha y auditor).
      Document document = new Document(PageSize.A4, 36, 36, 54, 54);
      PdfWriter writer = PdfWriter.getInstance(document, out);
      PdfA.prepare(
          writer,
          "Reporte de Madurez en Ciberseguridad — " + eval.getName(),
          OffsetDateTime.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS));
      writer.setPageEvent(new PageEvent(eval, auditors));
      document.open();
      PdfA.addOutputIntent(writer);

      addPdfBanner(document);
      addPdfInfoBox(document, eval, auditors);
      addPdfKpiRow(document, eval, summary);
      if (!summary.topGaps().isEmpty()) {
        addPdfTopGaps(document, summary.topGaps());
      }
      addCategoryMaturity(document, writer, results);
      // PRI-378: el reporte final también lleva las observaciones del auditor (antes solo las
      // incluían el informe preliminar y el reporte técnico).
      addPdfObservations(document, observations);
      addPdfResultsTable(document, results);

      document.close();
      return out.toByteArray();
    } catch (Exception e) {
      throw new RuntimeException("No se pudo generar el reporte PDF", e);
    }
  }

  private void addPdfBanner(Document document) throws DocumentException {
    addPdfBanner(
        document, "Reporte de Madurez en Ciberseguridad — Marco de Ciberseguridad AGESIC MCU 5.0");
  }

  private void addPdfBanner(Document document, String subtitleText) throws DocumentException {
    PdfPTable banner = new PdfPTable(1);
    banner.setWidthPercentage(100);
    PdfPCell cell = new PdfPCell();
    cell.setBackgroundColor(BRAND);
    cell.setBorder(Rectangle.NO_BORDER);
    cell.setPadding(16);

    Paragraph title = new Paragraph("PRISMA", PdfA.font(true, 22, Color.WHITE));
    title.setSpacingAfter(2);
    Paragraph subtitle = new Paragraph(subtitleText, PdfA.font(false, 10, BRAND_LIGHT));
    cell.addElement(title);
    cell.addElement(subtitle);
    banner.addCell(cell);
    document.add(banner);
  }

  private void addPdfInfoBox(Document document, Evaluation eval, List<String> auditors)
      throws DocumentException {
    PdfPTable info = new PdfPTable(4);
    info.setWidthPercentage(100);
    info.setWidths(new float[] {1.1f, 2f, 1.1f, 2f});
    info.setSpacingBefore(14);
    info.setSpacingAfter(14);

    addInfoCell(info, "ORGANIZACIÓN", eval.getOrganization().getName());
    addInfoCell(info, "EVALUACIÓN", eval.getName());
    addInfoCell(info, "CATÁLOGO", "MCU " + eval.getCatalogVersion());
    addInfoCell(info, "ESTADO", statusLabel(eval.getStatus()));
    addInfoCell(info, "ACTUALIZADA", eval.getUpdatedAt().format(DATE_FMT));
    addInfoCell(info, "GENERADO", OffsetDateTime.now().format(DATE_FMT));
    // PRI-367: con una evaluación archivada, la fecha de aprobación dice a qué versión aprobada
    // corresponde el reporte.
    int cells = 6;
    if (eval.getApprovedAt() != null) {
      addInfoCell(info, "APROBADA", eval.getApprovedAt().format(DATE_FMT));
      cells++;
    }
    // El auditor solo se muestra si la evaluacion ya tiene uno (ver auditorNames). Ocupa lo que
    // queda de la segunda fila: dos celdas, o una si ya está la fecha de aprobación.
    if (!auditors.isEmpty()) {
      int span = 4 - cells % 4;
      addInfoCell(info, "AUDITOR", String.join(", ", auditors), span);
      cells += span;
    }
    padRow(info, cells, 4);
    document.add(info);
  }

  private void addInfoCell(PdfPTable table, String label, String value) {
    addInfoCell(table, label, value, 1);
  }

  private void addInfoCell(PdfPTable table, String label, String value, int colspan) {
    PdfPCell cell = new PdfPCell();
    cell.setColspan(colspan);
    cell.setBorder(Rectangle.BOTTOM);
    cell.setBorderColor(SLATE_200);
    cell.setPaddingTop(2);
    cell.setPaddingBottom(8);
    cell.setPaddingLeft(2);
    Paragraph labelP = new Paragraph(label, PdfA.font(false, 7, SLATE_500));
    Paragraph valueP = new Paragraph(value, PdfA.font(true, 10, SLATE_900));
    valueP.setSpacingBefore(1);
    cell.addElement(labelP);
    cell.addElement(valueP);
    table.addCell(cell);
  }

  private void addPdfKpiRow(Document document, Evaluation eval, Summary summary)
      throws DocumentException {
    String targetNote = targetNote(eval, summary);
    PdfPTable kpis = new PdfPTable(3);
    kpis.setWidthPercentage(100);
    kpis.setSpacingAfter(targetNote == null ? 16 : 5);
    kpis.addCell(
        kpiCard(
            "NIVEL DE MADUREZ GLOBAL",
            (eval.getGlobalMaturity() != null ? eval.getGlobalMaturity() : summary.avgCurrent())
                + " / 4",
            maturityColor(
                eval.getGlobalMaturity() != null
                    ? eval.getGlobalMaturity()
                    : summary.avgCurrent())));
    kpis.addCell(
        kpiCard("BRECHA PROMEDIO", String.format("%.1f niveles", summary.avgGap()), SLATE_900));
    kpis.addCell(
        kpiCard(
            "FUNCIONES CON BRECHA",
            summary.functionsWithGapText(),
            summary.functionsWithGap() > 0 ? DANGER : SLATE_900));
    document.add(kpis);
    if (targetNote != null) {
      Paragraph note = new Paragraph(targetNote, PdfA.font(false, 8, SLATE_500));
      note.setSpacingAfter(12);
      document.add(note);
    }
  }

  /** Cómo se lee el objetivo cuando la evaluación tiene perfil; {@code null} sin perfil. */
  private static String targetNote(Evaluation eval, Summary summary) {
    if (eval.getCommunityProfile() == null) {
      return null;
    }
    String note =
        "Objetivo según el perfil «"
            + eval.getCommunityProfile().getName()
            + "»: el nivel más alto alcanzable cumpliendo solo sus controles.";
    int excluded = summary.notRequired();
    if (excluded == 0) {
      return note;
    }
    return note
        + (excluded == 1
            ? " 1 subcategoría no exigida queda fuera de las brechas."
            : " " + excluded + " subcategorías no exigidas quedan fuera de las brechas.");
  }

  private PdfPCell kpiCard(String label, String value, Color valueColor) {
    PdfPCell cell = new PdfPCell();
    cell.setBackgroundColor(SLATE_50);
    cell.setBorder(Rectangle.BOX);
    cell.setBorderColor(SLATE_200);
    cell.setBorderWidth(0.5f);
    cell.setPadding(10);
    Paragraph labelP = new Paragraph(label, PdfA.font(false, 7, SLATE_500));
    Paragraph valueP = new Paragraph(value, PdfA.font(true, 16, valueColor));
    valueP.setSpacingBefore(3);
    cell.addElement(labelP);
    cell.addElement(valueP);
    return cell;
  }

  private void addPdfTopGaps(Document document, List<MaturityTargets.Result> topGaps)
      throws DocumentException {
    Paragraph heading = new Paragraph("Principales Brechas", PdfA.font(true, 12, SLATE_900));
    heading.setSpacingAfter(6);
    document.add(heading);

    PdfPTable table = new PdfPTable(4);
    table.setWidthPercentage(100);
    table.setWidths(new float[] {3.4f, 1f, 1f, 1f});
    table.setSpacingAfter(16);
    addTableHeader(table, "Subcategoría", "Actual", "Objetivo", "Brecha");
    boolean shaded = false;
    for (MaturityTargets.Result r : topGaps) {
      Color bg = shaded ? SLATE_50 : Color.WHITE;
      addBodyCell(
          table, r.functionName() + " › " + r.subcategoryName(), bg, Element.ALIGN_LEFT, SLATE_900);
      addLevelCell(table, r.currentLevel(), bg);
      addBodyCell(table, String.valueOf(r.targetLevel()), bg, Element.ALIGN_CENTER, SLATE_900);
      addBodyCell(table, String.valueOf(r.gap()), bg, Element.ALIGN_CENTER, DANGER);
      shaded = !shaded;
    }
    document.add(table);
  }

  /**
   * «Madurez por Categoría»: el mismo radar y la misma tabla de siglas que la pestaña «Tablas y
   * promedios» del detalle de la evaluación. Va antes del detalle por subcategoría.
   */
  private void addCategoryMaturity(
      Document document, PdfWriter writer, List<MaturityTargets.Result> results)
      throws DocumentException, IOException {
    Paragraph heading = new Paragraph("Madurez por Categoría", PdfA.font(true, 12, SLATE_900));
    heading.setSpacingAfter(4);

    List<CategoryMaturityChart.Point> points =
        categoryPoints(results.stream().map(MaturityTargets.Result::stored).toList());
    if (points.isEmpty()) {
      document.add(heading);
      Paragraph none =
          new Paragraph("Sin resultados de madurez para graficar.", PdfA.font(false, 9, SLATE_500));
      none.setSpacingAfter(16);
      document.add(none);
      return;
    }
    Paragraph note =
        new Paragraph(
            "Nivel actual promedio de las subcategorías de cada categoría, en escala de 0 a 4. En"
                + " el gráfico cada categoría se identifica por su sigla.",
            PdfA.font(false, 9, SLATE_500));
    note.setSpacingAfter(6);

    // Título, nota y gráfico forman un solo bloque: si no entran en lo que queda de la hoja pasan
    // juntos a la siguiente. Una imagen suelta que no entra queda «en espera» en iText y la tabla
    // que viene después se imprime primero, por delante del gráfico.
    PdfPTable block = new PdfPTable(1);
    block.setWidthPercentage(100);
    block.setKeepTogether(true);
    block.setSpacingAfter(8);
    PdfPCell cell = new PdfPCell();
    cell.setBorder(Rectangle.NO_BORDER);
    cell.setPadding(0);
    cell.addElement(heading);
    cell.addElement(note);
    if (CategoryMaturityChart.canRender(points)) {
      cell.addElement(
          CategoryMaturityChart.render(writer, points, document.right() - document.left()));
    }
    block.addCell(cell);
    document.add(block);

    PdfPTable table = new PdfPTable(4);
    table.setWidthPercentage(100);
    table.setWidths(new float[] {1.1f, 3.2f, 2.4f, 1.3f});
    table.setSpacingAfter(16);
    table.setHeaderRows(1);
    addTableHeader(table, "Sigla", "Categoría", "Función", "Nivel actual (prom.)");
    boolean shaded = false;
    for (CategoryMaturityChart.Point point : points) {
      Color bg = shaded ? SLATE_50 : Color.WHITE;
      addBodyCell(
          table,
          point.code() != null && !point.code().isBlank() ? point.code() : "—",
          bg,
          Element.ALIGN_LEFT,
          SLATE_900);
      addBodyCell(table, point.name(), bg, Element.ALIGN_LEFT, SLATE_900);
      addBodyCell(table, point.functionName(), bg, Element.ALIGN_LEFT, SLATE_900);
      addBodyCell(
          table,
          String.format(java.util.Locale.ROOT, "%.1f", point.level()),
          bg,
          Element.ALIGN_CENTER,
          SLATE_900);
      shaded = !shaded;
    }
    document.add(table);
  }

  /**
   * Una categoría por cada categoría presente en los resultados, con su nivel medio. El orden y la
   * sigla salen del catálogo; si no se pueden resolver (resultado sin subcategoría en el catálogo),
   * la categoría queda con su nombre y en el orden en que aparece.
   */
  private List<CategoryMaturityChart.Point> categoryPoints(List<MaturityResult> results) {
    Map<String, List<MaturityResult>> byCategory = new LinkedHashMap<>();
    for (MaturityResult r : results) {
      String key =
          r.getCategoryId() != null
              ? r.getCategoryId().toString()
              : r.getFunctionName() + "|" + r.getCategoryName();
      byCategory.computeIfAbsent(key, k -> new ArrayList<>()).add(r);
    }
    List<UUID> subcategoryIds =
        results.stream()
            .map(MaturityResult::getSubcategoryId)
            .filter(java.util.Objects::nonNull)
            .distinct()
            .toList();
    Map<UUID, CatalogSubcategory> subcategories = new java.util.HashMap<>();
    if (!subcategoryIds.isEmpty()) {
      for (CatalogSubcategory sub : subcategoryRepo.findAllById(subcategoryIds)) {
        subcategories.put(sub.getId(), sub);
      }
    }

    record Entry(int functionOrder, int categoryOrder, CategoryMaturityChart.Point point) {}
    List<Entry> entries = new ArrayList<>();
    for (List<MaturityResult> group : byCategory.values()) {
      MaturityResult first = group.get(0);
      CatalogCategory category =
          group.stream()
              .map(r -> subcategories.get(r.getSubcategoryId()))
              .filter(java.util.Objects::nonNull)
              .map(CatalogSubcategory::getCategory)
              .findFirst()
              .orElse(null);
      double level = group.stream().mapToInt(MaturityResult::getCurrentLevel).average().orElse(0);
      String functionName = first.getFunctionName() != null ? first.getFunctionName() : "—";
      entries.add(
          new Entry(
              category != null && category.getFunction_().getSortOrder() != null
                  ? category.getFunction_().getSortOrder()
                  : Integer.MAX_VALUE,
              category != null && category.getSortOrder() != null
                  ? category.getSortOrder()
                  : Integer.MAX_VALUE,
              new CategoryMaturityChart.Point(
                  functionName,
                  category != null ? category.getCode() : null,
                  first.getCategoryName(),
                  level)));
    }
    // El orden es estable: lo que no está en el catálogo conserva el orden de los resultados.
    entries.sort(
        Comparator.comparingInt(Entry::functionOrder).thenComparingInt(Entry::categoryOrder));
    return entries.stream().map(Entry::point).toList();
  }

  private void addPdfResultsTable(Document document, List<MaturityTargets.Result> results)
      throws DocumentException {
    Paragraph heading =
        new Paragraph("Detalle de Resultados por Subcategoría", PdfA.font(true, 12, SLATE_900));
    heading.setSpacingAfter(6);
    document.add(heading);

    PdfPTable table = new PdfPTable(5);
    table.setWidthPercentage(100);
    table.setWidths(new float[] {2f, 2f, 2.3f, 0.9f, 1.2f});
    table.setHeaderRows(1);
    addTableHeader(table, "Función", "Categoría", "Subcategoría", "Nivel", "Brecha");

    boolean shaded = false;
    for (MaturityTargets.Result r : results) {
      Color bg = shaded ? SLATE_50 : Color.WHITE;
      addBodyCell(table, r.functionName(), bg, Element.ALIGN_LEFT, SLATE_900);
      addBodyCell(table, r.categoryName(), bg, Element.ALIGN_LEFT, SLATE_900);
      addBodyCell(table, r.subcategoryName(), bg, Element.ALIGN_LEFT, SLATE_900);
      addLevelCell(table, r.currentLevel(), bg);
      addBodyCell(table, gapText(r), bg, Element.ALIGN_CENTER, r.hasGap() ? DANGER : SLATE_500);
      shaded = !shaded;
    }
    document.add(table);
  }

  /** La brecha, «—» si no hay, o «No exigido» si el perfil no pide la subcategoría. */
  private static String gapText(MaturityTargets.Result r) {
    if (!r.required()) {
      return MaturityTargets.NOT_REQUIRED;
    }
    return r.hasGap() ? String.valueOf(r.gap()) : "—";
  }

  private void addTableHeader(PdfPTable table, String... labels) {
    Font font = PdfA.font(true, 9, Color.WHITE);
    for (String label : labels) {
      PdfPCell cell = new PdfPCell(new Phrase(label, font));
      cell.setBackgroundColor(BRAND);
      cell.setBorderColor(BRAND);
      cell.setHorizontalAlignment(Element.ALIGN_CENTER);
      cell.setPadding(6);
      table.addCell(cell);
    }
  }

  private void addBodyCell(
      PdfPTable table, String text, Color background, int align, Color textColor) {
    PdfPCell cell = new PdfPCell(new Phrase(text, PdfA.font(false, 9, textColor)));
    cell.setBackgroundColor(background);
    cell.setBorderColor(SLATE_200);
    cell.setBorderWidth(0.5f);
    cell.setHorizontalAlignment(align);
    cell.setPadding(6);
    table.addCell(cell);
  }

  /** Celda de nivel de madurez con una pastilla de color de fondo, igual que en la UI. */
  private void addLevelCell(PdfPTable table, int level, Color rowBackground) {
    PdfPCell cell = new PdfPCell();
    cell.setBackgroundColor(rowBackground);
    cell.setBorderColor(SLATE_200);
    cell.setBorderWidth(0.5f);
    cell.setHorizontalAlignment(Element.ALIGN_CENTER);
    cell.setVerticalAlignment(Element.ALIGN_MIDDLE);
    cell.setPadding(4);

    PdfPTable badge = new PdfPTable(1);
    badge.setWidthPercentage(60);
    PdfPCell badgeCell =
        new PdfPCell(new Phrase(String.valueOf(level), PdfA.font(true, 9, Color.WHITE)));
    badgeCell.setBackgroundColor(maturityColor(level));
    badgeCell.setBorder(Rectangle.NO_BORDER);
    badgeCell.setHorizontalAlignment(Element.ALIGN_CENTER);
    badgeCell.setPadding(3);
    badge.addCell(badgeCell);
    cell.addElement(badge);
    table.addCell(cell);
  }

  /**
   * Encabezado institucional y pie en cada hoja del PDF. El encabezado repite los datos de
   * identidad del reporte (organizacion, evaluacion, version del MCU, fecha de generacion y, si lo
   * hay, el auditor) para que cualquier pagina suelta se identifique sola.
   */
  private static final class PageEvent extends PdfPageEventHelper {
    private final BaseFont baseFont;
    private final BaseFont boldFont;
    private final String generatedAt = OffsetDateTime.now().format(DATE_FMT);
    private final String headline;
    private final String detail;

    PageEvent(Evaluation eval, List<String> auditors) {
      this.baseFont = PdfA.regularBase();
      this.boldFont = PdfA.boldBase();
      this.headline = eval.getOrganization().getName() + " · " + eval.getName();
      this.detail =
          "MCU "
              + eval.getCatalogVersion()
              + " · "
              + generatedAt
              + (auditors.isEmpty() ? "" : " · Auditor: " + String.join(", ", auditors));
    }

    @Override
    public void onEndPage(PdfWriter writer, Document document) {
      PdfContentByte cb = writer.getDirectContent();
      float width = document.right() - document.left();
      float top = document.top();

      cb.saveState();
      cb.setColorFill(SLATE_900);
      cb.beginText();
      cb.setFontAndSize(boldFont, 9);
      cb.setTextMatrix(document.left(), top + 30);
      cb.showText(fit(headline, boldFont, 9, width));
      cb.endText();
      cb.setColorFill(SLATE_500);
      cb.beginText();
      cb.setFontAndSize(baseFont, 8);
      cb.setTextMatrix(document.left(), top + 19);
      cb.showText(fit(detail, baseFont, 8, width));
      cb.endText();
      cb.setColorStroke(SLATE_200);
      cb.setLineWidth(0.5f);
      cb.moveTo(document.left(), top + 12);
      cb.lineTo(document.right(), top + 12);
      cb.stroke();

      String footer = "PRISMA · Generado " + generatedAt + " · Página " + writer.getPageNumber();
      cb.setColorFill(SLATE_500);
      cb.beginText();
      cb.setFontAndSize(baseFont, 8);
      cb.setTextMatrix(document.left(), document.bottom() - 20);
      cb.showText(footer);
      cb.endText();
      cb.restoreState();
    }

    /** Recorta el texto con «…» para que nunca se salga del ancho util de la pagina. */
    private static String fit(String text, BaseFont font, float size, float maxWidth) {
      if (font.getWidthPoint(text, size) <= maxWidth) {
        return text;
      }
      String cut = text;
      while (cut.length() > 1 && font.getWidthPoint(cut + "…", size) > maxWidth) {
        cut = cut.substring(0, cut.length() - 1);
      }
      return cut + "…";
    }
  }

  // =====================================================================================
  // Excel
  // =====================================================================================

  public byte[] generateExcel(UUID evaluationId) {
    Evaluation eval = loadApproved(evaluationId);
    List<MaturityTargets.Result> results = results(eval);
    Summary summary = summarize(results);
    List<AuditObservation> observations =
        obsRepo.findByEvaluationIdOrderByCreatedAtDesc(evaluationId);
    List<String> auditors = auditorNames(evaluationId);

    try (XSSFWorkbook workbook = new XSSFWorkbook();
        ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      var props = workbook.getProperties().getCoreProperties();
      props.setTitle("Reporte de Madurez PRISMA - " + eval.getName());
      props.setCreator("PRISMA");

      addSummarySheet(workbook, eval, summary, auditors);
      // PRI-378: hoja con las observaciones del auditor, igual que en el informe preliminar.
      addObservationsSheet(workbook, observations);
      addDetailSheet(workbook, results);
      // Encabezado de impresion: se repite en cada hoja impresa de todas las pestañas.
      String printHeader = printHeader(eval, auditors);
      for (Sheet sheet : workbook) {
        sheet.getHeader().setLeft(printHeader);
      }

      workbook.write(out);
      return out.toByteArray();
    } catch (Exception e) {
      throw new RuntimeException("No se pudo generar el reporte Excel", e);
    }
  }

  private void addSummarySheet(
      XSSFWorkbook workbook, Evaluation eval, Summary summary, List<String> auditors) {
    Sheet sheet = workbook.createSheet("Resumen");
    sheet.setColumnWidth(0, 26 * 256);
    sheet.setColumnWidth(1, 40 * 256);

    XSSFCellStyle titleStyle =
        xlStyle(workbook, BRAND, Color.WHITE, true, 16, HorizontalAlignment.LEFT);
    XSSFCellStyle labelStyle =
        xlStyle(workbook, null, SLATE_500, false, 10, HorizontalAlignment.LEFT);
    XSSFCellStyle valueStyle =
        xlStyle(workbook, null, SLATE_900, true, 11, HorizontalAlignment.LEFT);
    XSSFCellStyle kpiLabelStyle =
        xlStyle(workbook, SLATE_50, SLATE_500, false, 9, HorizontalAlignment.LEFT);
    XSSFCellStyle kpiValueStyle =
        xlStyle(workbook, SLATE_50, BRAND, true, 14, HorizontalAlignment.LEFT);
    XSSFCellStyle sectionStyle =
        xlStyle(workbook, null, SLATE_900, true, 12, HorizontalAlignment.LEFT);

    int r = 0;
    Row title = sheet.createRow(r++);
    title.setHeightInPoints(28);
    setCell(title, 0, "PRISMA — Reporte de Madurez en Ciberseguridad", titleStyle);
    setCell(title, 1, "", titleStyle);
    sheet.addMergedRegion(new CellRangeAddress(0, 0, 0, 1));
    r++;

    r =
        summaryRow(
            sheet, r, "Organización", eval.getOrganization().getName(), labelStyle, valueStyle);
    r = summaryRow(sheet, r, "Evaluación", eval.getName(), labelStyle, valueStyle);
    r = summaryRow(sheet, r, "Catálogo", "MCU " + eval.getCatalogVersion(), labelStyle, valueStyle);
    r = summaryRow(sheet, r, "Estado", statusLabel(eval.getStatus()), labelStyle, valueStyle);
    if (eval.getApprovedAt() != null) {
      String approvedAt = eval.getApprovedAt().format(DATE_FMT);
      r = summaryRow(sheet, r, "Aprobada", approvedAt, labelStyle, valueStyle);
    }
    if (!auditors.isEmpty()) {
      r = summaryRow(sheet, r, "Auditor", String.join(", ", auditors), labelStyle, valueStyle);
    }
    r =
        summaryRow(
            sheet, r, "Generado", OffsetDateTime.now().format(DATE_FMT), labelStyle, valueStyle);
    r++;

    int globalLevel =
        eval.getGlobalMaturity() != null ? eval.getGlobalMaturity() : summary.avgCurrent();
    r =
        summaryRow(
            sheet,
            r,
            "Nivel de Madurez Global",
            globalLevel + " / 4",
            kpiLabelStyle,
            kpiValueStyle);
    r =
        summaryRow(
            sheet,
            r,
            "Brecha Promedio",
            String.format("%.1f niveles", summary.avgGap()),
            kpiLabelStyle,
            kpiValueStyle);
    r =
        summaryRow(
            sheet,
            r,
            "Funciones con Brecha",
            summary.functionsWithGapText(),
            kpiLabelStyle,
            kpiValueStyle);
    if (eval.getCommunityProfile() != null) {
      r =
          summaryRow(
              sheet,
              r,
              "Objetivo según perfil",
              eval.getCommunityProfile().getName(),
              labelStyle,
              valueStyle);
      r =
          summaryRow(
              sheet,
              r,
              "Subcategorías no exigidas",
              String.valueOf(summary.notRequired()),
              labelStyle,
              valueStyle);
    }
    r++;

    if (!summary.topGaps().isEmpty()) {
      Row sectionRow = sheet.createRow(r++);
      setCell(sectionRow, 0, "Principales Brechas", sectionStyle);
      r++;

      XSSFCellStyle headStyle =
          xlStyle(workbook, BRAND, Color.WHITE, true, 9, HorizontalAlignment.CENTER);
      Row head = sheet.createRow(r++);
      String[] cols = {"Subcategoría", "Actual", "Objetivo", "Brecha"};
      for (int i = 0; i < cols.length; i++) {
        setCell(head, i, cols[i], headStyle);
      }
      boolean shaded = false;
      for (MaturityTargets.Result g : summary.topGaps()) {
        Row row = sheet.createRow(r++);
        Color bg = shaded ? SLATE_50 : Color.WHITE;
        setCell(
            row,
            0,
            g.functionName() + " › " + g.subcategoryName(),
            xlStyle(workbook, bg, SLATE_900, false, 10, HorizontalAlignment.LEFT));
        setCell(
            row,
            1,
            g.currentLevel(),
            xlStyle(
                workbook,
                maturityColor(g.currentLevel()),
                Color.WHITE,
                true,
                10,
                HorizontalAlignment.CENTER));
        setCell(
            row,
            2,
            g.targetLevel(),
            xlStyle(workbook, bg, SLATE_900, false, 10, HorizontalAlignment.CENTER));
        setCell(
            row, 3, g.gap(), xlStyle(workbook, bg, DANGER, true, 10, HorizontalAlignment.CENTER));
        shaded = !shaded;
      }
    }
  }

  private int summaryRow(
      Sheet sheet,
      int rowIdx,
      String label,
      String value,
      XSSFCellStyle labelStyle,
      XSSFCellStyle valueStyle) {
    Row row = sheet.createRow(rowIdx);
    setCell(row, 0, label, labelStyle);
    setCell(row, 1, value, valueStyle);
    return rowIdx + 1;
  }

  private void addDetailSheet(XSSFWorkbook workbook, List<MaturityTargets.Result> results) {
    Sheet sheet = workbook.createSheet("Detalle de Madurez");
    XSSFCellStyle headerStyle =
        xlStyle(workbook, BRAND, Color.WHITE, true, 10, HorizontalAlignment.CENTER);

    Row header = sheet.createRow(0);
    header.setHeightInPoints(20);
    String[] cols = {"Función", "Categoría", "Subcategoría", "Nivel Actual", "Objetivo", "Brecha"};
    for (int i = 0; i < cols.length; i++) {
      setCell(header, i, cols[i], headerStyle);
    }

    boolean shaded = false;
    int rowIdx = 1;
    for (MaturityTargets.Result r : results) {
      Row row = sheet.createRow(rowIdx++);
      Color bg = shaded ? SLATE_50 : Color.WHITE;
      XSSFCellStyle textStyle =
          xlStyle(workbook, bg, SLATE_900, false, 10, HorizontalAlignment.LEFT);
      XSSFCellStyle centerStyle =
          xlStyle(workbook, bg, SLATE_900, false, 10, HorizontalAlignment.CENTER);
      setCell(row, 0, r.functionName(), textStyle);
      setCell(row, 1, r.categoryName(), textStyle);
      setCell(row, 2, r.subcategoryName(), textStyle);
      setCell(
          row,
          3,
          r.currentLevel(),
          xlStyle(
              workbook,
              maturityColor(r.currentLevel()),
              Color.WHITE,
              true,
              10,
              HorizontalAlignment.CENTER));
      XSSFCellStyle gapStyle =
          xlStyle(
              workbook,
              bg,
              r.hasGap() ? DANGER : SLATE_500,
              r.hasGap(),
              10,
              HorizontalAlignment.CENTER);
      if (r.required()) {
        setCell(row, 4, r.targetLevel(), centerStyle);
        setCell(row, 5, r.gap(), gapStyle);
      } else {
        setCell(row, 4, MaturityTargets.NOT_REQUIRED, centerStyle);
        setCell(row, 5, "—", gapStyle);
      }
      shaded = !shaded;
    }

    for (int i = 0; i < cols.length; i++) {
      sheet.autoSizeColumn(i);
      sheet.setColumnWidth(i, Math.min(sheet.getColumnWidth(i) + 512, 42 * 256));
    }
    sheet.createFreezePane(0, 1);
  }

  private void setCell(Row row, int col, String value, CellStyle style) {
    var cell = row.createCell(col);
    cell.setCellValue(value);
    cell.setCellStyle(style);
  }

  private void setCell(Row row, int col, int value, CellStyle style) {
    var cell = row.createCell(col);
    cell.setCellValue(value);
    cell.setCellStyle(style);
  }

  private XSSFCellStyle xlStyle(
      XSSFWorkbook workbook,
      Color background,
      Color fontColor,
      boolean bold,
      int size,
      HorizontalAlignment align) {
    XSSFCellStyle style = workbook.createCellStyle();
    if (background != null) {
      style.setFillForegroundColor(new XSSFColor(background, null));
      style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
    }
    style.setBorderBottom(BorderStyle.THIN);
    style.setBottomBorderColor(new XSSFColor(SLATE_200, null));
    style.setAlignment(align);
    style.setVerticalAlignment(org.apache.poi.ss.usermodel.VerticalAlignment.CENTER);
    XSSFFont font = workbook.createFont();
    font.setBold(bold);
    font.setFontHeightInPoints((short) size);
    if (fontColor != null) {
      font.setColor(new XSSFColor(fontColor, null));
    }
    style.setFont(font);
    return style;
  }

  // =====================================================================================
  // Informe preliminar (RF-AUD-11): hallazgos de auditoría antes de aprobar -- estado de los
  // controles revisados, observaciones del auditor y subcategorías con brecha sin evidencia.
  // =====================================================================================

  // =====================================================================================
  // Reporte ejecutivo (RF-REP-01)
  // =====================================================================================

  /**
   * Reporte ejecutivo gerencial: una o dos páginas con la identidad de la evaluación, el perfil
   * comunitario, la madurez global, el radar por función, las cinco mayores brechas y las cinco
   * acciones principales del plan de mejora. Es un reporte aparte del PDF de madurez, y solo existe
   * para evaluaciones aprobadas.
   */
  public byte[] generateExecutivePdf(UUID evaluationId) {
    Evaluation eval = loadApproved(evaluationId);
    List<MaturityTargets.Result> results = results(eval);
    Summary summary = summarize(results);
    List<String> auditors = auditorNames(evaluationId);
    List<ImprovementPlan> actions = topActions(evaluationId);

    try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      Document document = new Document(PageSize.A4, 36, 36, 54, 54);
      PdfWriter writer = PdfWriter.getInstance(document, out);
      PdfA.prepare(
          writer,
          "Informe preliminar de auditoría — " + eval.getName(),
          OffsetDateTime.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS));
      writer.setPageEvent(new PageEvent(eval, auditors));
      document.open();
      PdfA.addOutputIntent(writer);

      addPdfBanner(
          document, "Reporte Ejecutivo de Madurez en Ciberseguridad — Marco AGESIC MCU 5.0");
      addExecutiveInfoBox(document, eval, auditors);
      addPdfKpiRow(document, eval, summary);
      addFunctionMaturity(document, writer, results);
      if (!summary.topGaps().isEmpty()) {
        addPdfTopGaps(document, summary.topGaps());
      }
      addExecutiveActions(document, actions);

      document.close();
      return out.toByteArray();
    } catch (Exception e) {
      throw new RuntimeException("No se pudo generar el reporte ejecutivo en PDF", e);
    }
  }

  private void addExecutiveInfoBox(Document document, Evaluation eval, List<String> auditors)
      throws DocumentException {
    PdfPTable info = new PdfPTable(4);
    info.setWidthPercentage(100);
    info.setWidths(new float[] {1.1f, 2f, 1.1f, 2f});
    info.setSpacingBefore(14);
    info.setSpacingAfter(14);

    addInfoCell(info, "ORGANIZACIÓN", eval.getOrganization().getName());
    addInfoCell(info, "EVALUACIÓN", eval.getName());
    addInfoCell(
        info,
        "PERFIL COMUNITARIO",
        eval.getCommunityProfile() != null
            ? eval.getCommunityProfile().getName()
            : "Sin perfil (catálogo completo)");
    addInfoCell(info, "CATÁLOGO", "MCU " + eval.getCatalogVersion());
    addInfoCell(info, "ESTADO", statusLabel(eval.getStatus()));
    addInfoCell(info, "ACTUALIZADA", eval.getUpdatedAt().format(DATE_FMT));
    addInfoCell(info, "GENERADO", OffsetDateTime.now().format(DATE_FMT));
    int cells = 7;
    // PRI-367: con una evaluación archivada, la fecha de aprobación dice a qué versión aprobada
    // corresponde el reporte.
    if (eval.getApprovedAt() != null) {
      addInfoCell(info, "APROBADA", eval.getApprovedAt().format(DATE_FMT));
      cells++;
    }
    // El auditor solo se muestra si la evaluación ya tiene uno (ver auditorNames).
    if (!auditors.isEmpty()) {
      addInfoCell(info, "AUDITOR", String.join(", ", auditors));
      cells++;
    }
    padRow(info, cells, 4);
    document.add(info);
  }

  /**
   * Completa la última fila con celdas vacías sin borde: si no, iText la completa con cajas con
   * borde que se ven como campos vacíos.
   */
  private static void padRow(PdfPTable table, int usedCells, int columns) {
    for (int i = usedCells % columns; i != 0 && i < columns; i++) {
      PdfPCell blank = new PdfPCell();
      blank.setBorder(Rectangle.NO_BORDER);
      table.addCell(blank);
    }
  }

  /**
   * Nivel actual y objetivo medios de cada función, en el orden en que aparecen los resultados. Los
   * dos promedios usan la misma base (todas las subcategorías de la función; una no exigida suma 0
   * al objetivo): así, cumplir exactamente el perfil iguala ambos valores.
   */
  private static List<RadarChart.Axis> functionAxes(List<MaturityTargets.Result> results) {
    Map<String, List<MaturityTargets.Result>> byFunction = new LinkedHashMap<>();
    for (MaturityTargets.Result r : results) {
      byFunction
          .computeIfAbsent(
              r.functionName() != null ? r.functionName() : "Sin función", k -> new ArrayList<>())
          .add(r);
    }
    List<RadarChart.Axis> axes = new ArrayList<>();
    byFunction.forEach(
        (name, items) ->
            axes.add(
                new RadarChart.Axis(
                    name,
                    items.stream()
                        .mapToInt(MaturityTargets.Result::currentLevel)
                        .average()
                        .orElse(0),
                    averageTarget(items))));
    return axes;
  }

  private static Double averageTarget(List<MaturityTargets.Result> items) {
    if (items.stream().noneMatch(MaturityTargets.Result::required)) {
      return null;
    }
    return items.stream().mapToInt(r -> r.required() ? r.targetLevel() : 0).average().orElse(0);
  }

  private void addFunctionMaturity(
      Document document, PdfWriter writer, List<MaturityTargets.Result> results)
      throws DocumentException, IOException {
    Paragraph heading = new Paragraph("Madurez por Función", PdfA.font(true, 12, SLATE_900));
    heading.setSpacingAfter(6);
    document.add(heading);

    List<RadarChart.Axis> axes = functionAxes(results);
    if (axes.isEmpty()) {
      document.add(
          new Paragraph(
              "Sin resultados de madurez para graficar.", PdfA.font(false, 9, SLATE_500)));
      return;
    }
    if (axes.size() < 3) {
      // Con una o dos funciones un radar no tiene forma: se muestran los valores en una tabla.
      PdfPTable table = new PdfPTable(3);
      table.setWidthPercentage(100);
      table.setWidths(new float[] {3f, 1f, 1f});
      table.setSpacingAfter(16);
      addTableHeader(table, "Función", "Actual", "Objetivo");
      for (RadarChart.Axis axis : axes) {
        addBodyCell(table, axis.label(), Color.WHITE, Element.ALIGN_LEFT, SLATE_900);
        addBodyCell(
            table,
            String.format("%.1f", axis.current()),
            Color.WHITE,
            Element.ALIGN_CENTER,
            SLATE_900);
        addBodyCell(
            table,
            axis.target() == null
                ? MaturityTargets.NOT_REQUIRED
                : String.format("%.1f", axis.target()),
            Color.WHITE,
            Element.ALIGN_CENTER,
            SLATE_900);
      }
      document.add(table);
      return;
    }
    var radar = RadarChart.render(writer, axes, document.right() - document.left(), 215);
    radar.setSpacingAfter(12);
    document.add(radar);
  }

  /** Las cinco acciones principales del plan: por prioridad (alta primero) y fecha límite. */
  private List<ImprovementPlan> topActions(UUID evaluationId) {
    return planRepo.findByEvaluationIdOrderByCreatedAtDesc(evaluationId).stream()
        .sorted(
            Comparator.comparing(ImprovementPlan::getPriority, Comparator.reverseOrder())
                .thenComparing(
                    ImprovementPlan::getDueDate, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(ImprovementPlan::getCreatedAt))
        .limit(TOP_ACTIONS)
        .toList();
  }

  private void addExecutiveActions(Document document, List<ImprovementPlan> actions)
      throws DocumentException {
    // El título va como primera fila de la tabla y la tabla se mantiene junta: así el título no
    // queda solo al pie de una página con su tabla en la siguiente.
    PdfPTable table = new PdfPTable(5);
    table.setWidthPercentage(100);
    table.setWidths(new float[] {0.9f, 4f, 1.5f, 1.2f, 1.3f});
    table.setSpacingAfter(8);
    table.setKeepTogether(true);
    PdfPCell title =
        new PdfPCell(
            new Phrase("Acciones Principales del Plan de Mejora", PdfA.font(true, 12, SLATE_900)));
    title.setColspan(5);
    title.setBorder(Rectangle.NO_BORDER);
    title.setPaddingLeft(0);
    title.setPaddingBottom(6);
    table.addCell(title);

    if (actions.isEmpty()) {
      // La sección no se omite: quien lee el reporte tiene que ver que no hay plan, no suponerlo.
      PdfPCell none =
          new PdfPCell(new Phrase("Sin acciones registradas.", PdfA.font(false, 9, SLATE_500)));
      none.setColspan(5);
      none.setBorder(Rectangle.NO_BORDER);
      none.setPaddingLeft(0);
      table.addCell(none);
      document.add(table);
      return;
    }
    addTableHeader(table, "Prioridad", "Acción", "Responsable", "Fecha límite", "Estado");
    table.setHeaderRows(2);
    boolean shaded = false;
    for (ImprovementPlan plan : actions) {
      Color bg = shaded ? SLATE_50 : Color.WHITE;
      addBodyCell(table, priorityLabel(plan.getPriority()), bg, Element.ALIGN_CENTER, SLATE_900);
      addBodyCell(table, limit(plan.getAction()), bg, Element.ALIGN_LEFT, SLATE_900);
      addBodyCell(
          table,
          plan.getResponsible() != null && !plan.getResponsible().isBlank()
              ? plan.getResponsible()
              : "—",
          bg,
          Element.ALIGN_LEFT,
          SLATE_900);
      addBodyCell(
          table,
          plan.getDueDate() != null ? plan.getDueDate().format(DATE_ONLY) : "—",
          bg,
          Element.ALIGN_CENTER,
          SLATE_900);
      addBodyCell(
          table,
          planStatusLabel(plan.getStatus()),
          bg,
          Element.ALIGN_CENTER,
          plan.getStatus() == ImprovementPlan.PlanStatus.OVERDUE ? DANGER : SLATE_900);
      shaded = !shaded;
    }
    document.add(table);
  }

  private static final DateTimeFormatter DATE_ONLY = DateTimeFormatter.ofPattern("dd/MM/yyyy");

  private static String limit(String text) {
    if (text == null) {
      return "";
    }
    return text.length() <= MAX_ACTION_CHARS ? text : text.substring(0, MAX_ACTION_CHARS - 1) + "…";
  }

  private static String priorityLabel(ImprovementPlan.Priority priority) {
    return switch (priority) {
      case HIGH -> "Alta";
      case MEDIUM -> "Media";
      case LOW -> "Baja";
    };
  }

  private static String planStatusLabel(ImprovementPlan.PlanStatus status) {
    return switch (status) {
      case PENDING -> "Pendiente";
      // Etiquetas de RF-PLN-04: Pendiente / En curso / Realizado (Vencida la asigna el sistema).
      case IN_PROGRESS -> "En curso";
      case COMPLETED -> "Realizado";
      case OVERDUE -> "Vencida";
    };
  }

  private static final Color STATUS_DONE = new Color(22, 163, 74);
  private static final Color STATUS_PROGRESS = new Color(37, 99, 235);
  private static final Color STATUS_PENDING = new Color(148, 163, 184);
  private static final Color OVERDUE_ROW = new Color(254, 242, 242);
  private static final String[] PLAN_COLUMNS = {
    "Acción", "Control", "Prioridad", "Estado", "Responsable", "Vencimiento", "Comentarios"
  };

  public byte[] generateImprovementPlanPdf(UUID evaluationId) {
    Evaluation eval = load(evaluationId);
    List<ImprovementPlan> plans = exportablePlans(evaluationId);
    PlanStats stats = planStats(plans);
    List<String> auditors = auditorNames(evaluationId);

    try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      Document document = new Document(PageSize.A4.rotate(), 36, 36, 54, 54);
      PdfWriter writer = PdfWriter.getInstance(document, out);
      PdfA.prepare(
          writer,
          "Plan de Mejora — " + eval.getName(),
          OffsetDateTime.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS));
      writer.setPageEvent(new PageEvent(eval, auditors));
      document.open();
      PdfA.addOutputIntent(writer);

      addPdfBanner(
          document, "Plan de Mejora — Acciones correctivas basadas en las brechas detectadas");
      addPlanInfoLine(document, eval);
      addPlanSummary(document, stats);
      addPlanTable(document, plans);
      addBaselineSection(writer, document, PlanBaseline.compare(plans, LocalDate.now()));

      document.close();
      return out.toByteArray();
    } catch (Exception e) {
      throw new RuntimeException("No se pudo generar el PDF del plan de mejora", e);
    }
  }

  public byte[] generateImprovementPlanExcel(UUID evaluationId) {
    Evaluation eval = load(evaluationId);
    List<ImprovementPlan> plans = exportablePlans(evaluationId);
    List<String> auditors = auditorNames(evaluationId);

    try (XSSFWorkbook workbook = new XSSFWorkbook();
        ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      var props = workbook.getProperties().getCoreProperties();
      props.setTitle("Plan de Mejora PRISMA - " + eval.getName());
      props.setCreator("PRISMA");

      Sheet sheet = workbook.createSheet("Plan de mejora");
      addPlanSheet(workbook, sheet, plans);
      sheet.getHeader().setLeft(printHeader(eval, auditors));
      sheet.getPrintSetup().setLandscape(true);

      workbook.write(out);
      return out.toByteArray();
    } catch (Exception e) {
      throw new RuntimeException("No se pudo generar el Excel del plan de mejora", e);
    }
  }

  private List<ImprovementPlan> exportablePlans(UUID evaluationId) {
    List<ImprovementPlan> plans =
        planRepo.findByEvaluationIdOrderByCreatedAtDesc(evaluationId).stream()
            .sorted(
                Comparator.comparing(ImprovementPlan::getPriority, Comparator.reverseOrder())
                    .thenComparing(
                        ImprovementPlan::getDueDate,
                        Comparator.nullsLast(Comparator.naturalOrder()))
                    .thenComparing(ImprovementPlan::getCreatedAt))
            .toList();
    if (plans.isEmpty()) {
      throw new InvalidRequestException(
          "El plan de mejora no tiene acciones registradas para exportar");
    }
    return plans;
  }

  private static ImprovementPlan.PlanStatus effectiveStatus(ImprovementPlan plan) {
    boolean open =
        plan.getStatus() == ImprovementPlan.PlanStatus.PENDING
            || plan.getStatus() == ImprovementPlan.PlanStatus.IN_PROGRESS;
    if (open && plan.getDueDate() != null && plan.getDueDate().isBefore(LocalDate.now())) {
      return ImprovementPlan.PlanStatus.OVERDUE;
    }
    return plan.getStatus();
  }

  private record PlanStats(
      int total,
      int completed,
      int inProgress,
      int pending,
      int overdue,
      int high,
      int medium,
      int low) {
    int percent() {
      return total == 0 ? 0 : (int) Math.round(completed * 100.0 / total);
    }
  }

  private static PlanStats planStats(List<ImprovementPlan> plans) {
    int completed = 0;
    int inProgress = 0;
    int pending = 0;
    int overdue = 0;
    int high = 0;
    int medium = 0;
    int low = 0;
    for (ImprovementPlan plan : plans) {
      switch (effectiveStatus(plan)) {
        case COMPLETED -> completed++;
        case IN_PROGRESS -> inProgress++;
        case PENDING -> pending++;
        case OVERDUE -> overdue++;
      }
      switch (plan.getPriority()) {
        case HIGH -> high++;
        case MEDIUM -> medium++;
        case LOW -> low++;
      }
    }
    return new PlanStats(plans.size(), completed, inProgress, pending, overdue, high, medium, low);
  }

  private void addPlanInfoLine(Document document, Evaluation eval) throws DocumentException {
    PdfPTable info = new PdfPTable(4);
    info.setWidthPercentage(100);
    info.setSpacingBefore(12);
    info.setSpacingAfter(10);
    addInfoCell(info, "ORGANIZACIÓN", eval.getOrganization().getName());
    addInfoCell(info, "EVALUACIÓN", eval.getName());
    addInfoCell(
        info,
        "PERFIL",
        eval.getCommunityProfile() != null ? eval.getCommunityProfile().getName() : "—");
    addInfoCell(info, "GENERADO", OffsetDateTime.now().format(DATE_FMT));
    document.add(info);
  }

  private void addPlanSummary(Document document, PlanStats stats) throws DocumentException {
    PdfPTable summary = new PdfPTable(2);
    summary.setWidthPercentage(100);
    summary.setWidths(new float[] {1f, 3f});
    summary.setSpacingAfter(14);

    PdfPCell progress = kpiCard("AVANCE DEL PLAN", stats.percent() + " %", BRAND);
    Paragraph closed =
        new Paragraph(
            stats.completed() + " de " + stats.total() + " cerradas",
            PdfA.font(true, 9, SLATE_900));
    closed.setSpacingBefore(3);
    progress.addElement(closed);
    if (stats.overdue() > 0) {
      progress.addElement(
          new Paragraph(
              stats.overdue() + (stats.overdue() == 1 ? " acción vencida" : " acciones vencidas"),
              PdfA.font(true, 8, DANGER)));
    }
    summary.addCell(progress);

    PdfPCell breakdown = new PdfPCell();
    breakdown.setBackgroundColor(Color.WHITE);
    breakdown.setBorder(Rectangle.BOX);
    breakdown.setBorderColor(SLATE_200);
    breakdown.setBorderWidth(0.5f);
    breakdown.setPadding(10);
    breakdown.addElement(new Paragraph("ACCIONES POR ESTADO", PdfA.font(false, 7, SLATE_500)));
    breakdown.addElement(statusBar(stats));
    breakdown.addElement(statusCounts(stats));
    Paragraph priorities =
        new Paragraph(
            "POR PRIORIDAD   Alta "
                + stats.high()
                + "   ·   Media "
                + stats.medium()
                + "   ·   Baja "
                + stats.low(),
            PdfA.font(false, 8, SLATE_500));
    priorities.setSpacingBefore(6);
    breakdown.addElement(priorities);
    summary.addCell(breakdown);
    document.add(summary);
  }

  private PdfPTable statusBar(PlanStats stats) {
    int[] counts = {stats.completed(), stats.inProgress(), stats.pending(), stats.overdue()};
    Color[] colors = {STATUS_DONE, STATUS_PROGRESS, STATUS_PENDING, DANGER};
    List<Integer> used = new ArrayList<>();
    for (int i = 0; i < counts.length; i++) {
      if (counts[i] > 0) {
        used.add(i);
      }
    }
    PdfPTable bar = new PdfPTable(used.size());
    bar.setWidthPercentage(100);
    bar.setSpacingBefore(4);
    bar.setSpacingAfter(6);
    float[] widths = new float[used.size()];
    for (int i = 0; i < used.size(); i++) {
      widths[i] = counts[used.get(i)];
    }
    try {
      bar.setWidths(widths);
    } catch (DocumentException e) {
      throw new IllegalStateException(e);
    }
    for (int idx : used) {
      PdfPCell cell = new PdfPCell(new Phrase(" ", PdfA.font(false, 4, Color.BLACK)));
      cell.setBackgroundColor(colors[idx]);
      cell.setBorder(Rectangle.NO_BORDER);
      cell.setFixedHeight(7);
      bar.addCell(cell);
    }
    return bar;
  }

  private PdfPTable statusCounts(PlanStats stats) {
    PdfPTable counts = new PdfPTable(4);
    counts.setWidthPercentage(100);
    addStatusCount(counts, stats.completed(), "Completadas", STATUS_DONE);
    addStatusCount(counts, stats.inProgress(), "En progreso", STATUS_PROGRESS);
    addStatusCount(counts, stats.pending(), "Pendientes", SLATE_500);
    addStatusCount(counts, stats.overdue(), "Vencidas", DANGER);
    return counts;
  }

  private void addStatusCount(PdfPTable table, int value, String label, Color color) {
    PdfPCell cell = new PdfPCell();
    cell.setBorder(Rectangle.NO_BORDER);
    Paragraph number = new Paragraph(String.valueOf(value), PdfA.font(true, 16, color));
    number.setAlignment(Element.ALIGN_CENTER);
    Paragraph text = new Paragraph(label, PdfA.font(false, 7, SLATE_500));
    text.setAlignment(Element.ALIGN_CENTER);
    cell.addElement(number);
    cell.addElement(text);
    table.addCell(cell);
  }

  private void addPlanTable(Document document, List<ImprovementPlan> plans)
      throws DocumentException {
    PdfPTable table = new PdfPTable(PLAN_COLUMNS.length);
    table.setWidthPercentage(100);
    table.setWidths(new float[] {4f, 1.4f, 1f, 1.2f, 1.7f, 1.3f, 3f});
    table.setHeaderRows(1);
    addTableHeader(table, PLAN_COLUMNS);

    boolean shaded = false;
    for (ImprovementPlan plan : plans) {
      ImprovementPlan.PlanStatus status = effectiveStatus(plan);
      boolean overdue = status == ImprovementPlan.PlanStatus.OVERDUE;
      Color bg = overdue ? OVERDUE_ROW : (shaded ? SLATE_50 : Color.WHITE);
      addBodyCell(table, plan.getAction(), bg, Element.ALIGN_LEFT, SLATE_900);
      addBodyCell(table, controlCode(plan), bg, Element.ALIGN_CENTER, SLATE_900);
      addBodyCell(table, priorityLabel(plan.getPriority()), bg, Element.ALIGN_CENTER, SLATE_900);
      addBodyCell(
          table, planStatusLabel(status), bg, Element.ALIGN_CENTER, overdue ? DANGER : SLATE_900);
      addBodyCell(table, orEmpty(plan.getResponsible()), bg, Element.ALIGN_LEFT, SLATE_900);
      addBodyCell(table, dueDateLabel(plan), bg, Element.ALIGN_CENTER, SLATE_900);
      addBodyCell(table, orEmpty(plan.getComments()), bg, Element.ALIGN_LEFT, SLATE_900);
      shaded = !shaded;
    }
    document.add(table);
  }

  private void addBaselineSection(PdfWriter writer, Document document, PlanBaselineDto baseline)
      throws DocumentException, IOException {
    PlanBaselineSummaryDto summary = baseline.summary();
    Paragraph title =
        new Paragraph("Comparativa con la línea base", PdfA.font(true, 12, SLATE_900));
    title.setSpacingBefore(18);
    document.add(title);
    Paragraph legend =
        new Paragraph(
            "La línea base es el valor que tenía cada acción al crearse. El cumplimiento se mide"
                + " contra la fecha límite original.",
            PdfA.font(false, 8, SLATE_500));
    legend.setSpacingAfter(8);
    document.add(legend);

    PdfPTable kpis = new PdfPTable(4);
    kpis.setWidthPercentage(100);
    kpis.setSpacingAfter(10);
    kpis.addCell(kpiCard("AVANCE PLANIFICADO", summary.plannedPercent() + " %", SLATE_900));
    kpis.addCell(kpiCard("AVANCE REAL", summary.actualPercent() + " %", BRAND));
    kpis.addCell(
        kpiCard(
            "DESVÍO",
            signed(summary.deviationPoints()) + " pts",
            summary.deviationPoints() < 0 ? DANGER : STATUS_DONE));
    PdfPCell replanned =
        kpiCard("REPLANIFICADAS", summary.replanned() + " de " + summary.total(), SLATE_900);
    if (summary.averageShiftDays() != null) {
      replanned.addElement(
          new Paragraph(
              "Corrimiento promedio: " + signed(summary.averageShiftDays()) + " días",
              PdfA.font(false, 8, SLATE_500)));
    }
    kpis.addCell(replanned);
    document.add(kpis);

    Paragraph counts =
        new Paragraph(
            "Prioridad cambiada "
                + summary.priorityChanged()
                + "   ·   Responsable cambiado "
                + summary.responsibleChanged(),
            PdfA.font(false, 8, SLATE_500));
    counts.setSpacingAfter(8);
    document.add(counts);

    if (BaselineChart.canRender(baseline)) {
      Image chart = BaselineChart.render(writer, baseline, document.right() - document.left());
      chart.setSpacingAfter(10);
      document.add(chart);
    }

    PdfPTable table = new PdfPTable(8);
    table.setWidthPercentage(100);
    table.setWidths(new float[] {3.6f, 1.2f, 1.3f, 1.3f, 1.2f, 1.6f, 2.2f, 1.8f});
    table.setHeaderRows(1);
    addTableHeader(
        table,
        "Acción",
        "Control",
        "Fecha original",
        "Fecha actual",
        "Corrimiento",
        "Prioridad",
        "Responsable",
        "Cumplimiento");
    boolean shaded = false;
    for (PlanBaselineItemDto item : baseline.items()) {
      boolean bad =
          PlanBaseline.LATE.equals(item.compliance())
              || PlanBaseline.DELAYED.equals(item.compliance());
      Color bg = bad ? OVERDUE_ROW : (shaded ? SLATE_50 : Color.WHITE);
      addBodyCell(table, limit(item.action()), bg, Element.ALIGN_LEFT, SLATE_900);
      addBodyCell(
          table,
          item.controlCode() != null ? item.controlCode() : "—",
          bg,
          Element.ALIGN_CENTER,
          SLATE_900);
      addBodyCell(table, isoDateLabel(item.baselineDueDate()), bg, Element.ALIGN_CENTER, SLATE_900);
      addBodyCell(table, isoDateLabel(item.dueDate()), bg, Element.ALIGN_CENTER, SLATE_900);
      addBodyCell(table, shiftLabel(item), bg, Element.ALIGN_CENTER, SLATE_900);
      addBodyCell(
          table,
          changeLabel(
              priorityLabel(ImprovementPlan.Priority.valueOf(item.priority())),
              priorityLabel(ImprovementPlan.Priority.valueOf(item.baselinePriority())),
              item.priorityChanged()),
          bg,
          Element.ALIGN_CENTER,
          SLATE_900);
      addBodyCell(
          table,
          changeLabel(
              orDash(item.responsible()),
              orDash(item.baselineResponsible()),
              item.responsibleChanged()),
          bg,
          Element.ALIGN_LEFT,
          SLATE_900);
      addBodyCell(table, complianceLabel(item), bg, Element.ALIGN_CENTER, bad ? DANGER : SLATE_900);
      shaded = !shaded;
    }
    document.add(table);
  }

  private static String signed(int value) {
    return value > 0 ? "+" + value : String.valueOf(value);
  }

  private static String isoDateLabel(String isoDate) {
    return isoDate == null ? "—" : LocalDate.parse(isoDate).format(DATE_ONLY);
  }

  private static String shiftLabel(PlanBaselineItemDto item) {
    if (!item.replanned()) {
      return "Sin cambios";
    }
    return item.dueDateShiftDays() == null
        ? "Replanificada"
        : signed(item.dueDateShiftDays()) + " días";
  }

  private static String changeLabel(String current, String original, boolean changed) {
    return changed ? current + " (antes: " + original + ")" : current;
  }

  private static String orDash(String value) {
    return value == null || value.isBlank() ? "—" : value;
  }

  private static String complianceLabel(PlanBaselineItemDto item) {
    return switch (item.compliance()) {
      case PlanBaseline.ON_TIME -> "En plazo";
      case PlanBaseline.LATE -> "Tarde (" + item.delayDays() + " días)";
      case PlanBaseline.DELAYED -> "Atrasada (" + item.delayDays() + " días)";
      case PlanBaseline.IN_TERM -> "En curso";
      case PlanBaseline.NO_CLOSE_DATE -> "Sin fecha de cierre";
      default -> "Sin fecha";
    };
  }

  private void addPlanSheet(XSSFWorkbook workbook, Sheet sheet, List<ImprovementPlan> plans) {
    XSSFCellStyle headerStyle =
        xlStyle(workbook, BRAND, Color.WHITE, true, 10, HorizontalAlignment.CENTER);
    Row header = sheet.createRow(0);
    header.setHeightInPoints(20);
    for (int i = 0; i < PLAN_COLUMNS.length; i++) {
      setCell(header, i, PLAN_COLUMNS[i], headerStyle);
    }

    Color[] backgrounds = {Color.WHITE, SLATE_50, OVERDUE_ROW};
    XSSFCellStyle[] wrapStyles = new XSSFCellStyle[backgrounds.length];
    XSSFCellStyle[] centerStyles = new XSSFCellStyle[backgrounds.length];
    XSSFCellStyle overdueStatus =
        xlStyle(workbook, OVERDUE_ROW, DANGER, true, 10, HorizontalAlignment.CENTER);
    for (int i = 0; i < backgrounds.length; i++) {
      wrapStyles[i] =
          xlStyle(workbook, backgrounds[i], SLATE_900, false, 10, HorizontalAlignment.LEFT);
      wrapStyles[i].setWrapText(true);
      centerStyles[i] =
          xlStyle(workbook, backgrounds[i], SLATE_900, false, 10, HorizontalAlignment.CENTER);
    }

    int rowIdx = 1;
    boolean shaded = false;
    for (ImprovementPlan plan : plans) {
      ImprovementPlan.PlanStatus status = effectiveStatus(plan);
      boolean overdue = status == ImprovementPlan.PlanStatus.OVERDUE;
      int style = overdue ? 2 : (shaded ? 1 : 0);
      Row row = sheet.createRow(rowIdx++);
      setCell(row, 0, plan.getAction(), wrapStyles[style]);
      setCell(row, 1, controlCode(plan), centerStyles[style]);
      setCell(row, 2, priorityLabel(plan.getPriority()), centerStyles[style]);
      setCell(row, 3, planStatusLabel(status), overdue ? overdueStatus : centerStyles[style]);
      setCell(row, 4, orEmpty(plan.getResponsible()), wrapStyles[style]);
      setCell(row, 5, dueDateLabel(plan), centerStyles[style]);
      setCell(row, 6, orEmpty(plan.getComments()), wrapStyles[style]);
      shaded = !shaded;
    }

    int[] widths = {60, 16, 12, 14, 24, 14, 50};
    for (int i = 0; i < widths.length; i++) {
      sheet.setColumnWidth(i, widths[i] * 256);
    }
    sheet.createFreezePane(0, 1);
    sheet.setAutoFilter(new CellRangeAddress(0, plans.size(), 0, PLAN_COLUMNS.length - 1));
  }

  private static String controlCode(ImprovementPlan plan) {
    return plan.getControl() != null ? orEmpty(plan.getControl().getCode()) : "—";
  }

  private static String dueDateLabel(ImprovementPlan plan) {
    return plan.getDueDate() != null ? plan.getDueDate().format(DATE_ONLY) : "—";
  }

  private static String orEmpty(String value) {
    return value == null ? "" : value;
  }

  public byte[] generatePreliminaryPdf(UUID evaluationId) {
    Evaluation eval = loadForAudit(evaluationId);
    List<MaturityTargets.Result> results = results(eval);
    Summary summary = summarize(results);
    List<AuditObservation> observations =
        obsRepo.findByEvaluationIdOrderByCreatedAtDesc(evaluationId);
    List<MaturityTargets.Result> missingEvidence = missingEvidence(evaluationId, results);
    List<String> auditors = auditorNames(evaluationId);

    try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      // Igual que el reporte final (PRI-311): encabezado institucional en todas las paginas.
      Document document = new Document(PageSize.A4, 36, 36, 54, 54);
      PdfWriter writer = PdfWriter.getInstance(document, out);
      PdfA.prepare(
          writer,
          "Reporte Ejecutivo de Madurez en Ciberseguridad — " + eval.getName(),
          OffsetDateTime.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS));
      writer.setPageEvent(new PageEvent(eval, auditors));
      document.open();
      PdfA.addOutputIntent(writer);

      addPdfBanner(document);
      addPdfInfoBox(document, eval, auditors);
      addPdfKpiRow(document, eval, summary);
      addPdfObservations(document, observations);
      addPdfMissingEvidence(document, missingEvidence);
      addPdfResultsTable(document, results);

      document.close();
      return out.toByteArray();
    } catch (Exception e) {
      throw new RuntimeException("No se pudo generar el informe preliminar en PDF", e);
    }
  }

  public byte[] generatePreliminaryExcel(UUID evaluationId) {
    Evaluation eval = loadForAudit(evaluationId);
    List<MaturityTargets.Result> results = results(eval);
    Summary summary = summarize(results);
    List<AuditObservation> observations =
        obsRepo.findByEvaluationIdOrderByCreatedAtDesc(evaluationId);
    List<MaturityTargets.Result> missingEvidence = missingEvidence(evaluationId, results);
    List<String> auditors = auditorNames(evaluationId);

    try (XSSFWorkbook workbook = new XSSFWorkbook();
        ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      var props = workbook.getProperties().getCoreProperties();
      props.setTitle("Informe Preliminar de Auditoría PRISMA - " + eval.getName());
      props.setCreator("PRISMA");

      addSummarySheet(workbook, eval, summary, auditors);
      addObservationsSheet(workbook, observations);
      addMissingEvidenceSheet(workbook, missingEvidence);
      addDetailSheet(workbook, results);
      // Encabezado de impresion en cada hoja, como en el reporte final (PRI-311).
      String printHeader = printHeader(eval, auditors);
      for (Sheet sheet : workbook) {
        sheet.getHeader().setLeft(printHeader);
      }

      workbook.write(out);
      return out.toByteArray();
    } catch (Exception e) {
      throw new RuntimeException("No se pudo generar el informe preliminar en Excel", e);
    }
  }

  /**
   * Igual que {@link #load(UUID)}, pero exige que la evaluación haya sido aprobada: el reporte
   * final y el ejecutivo solo valen para una evaluación «Aprobada», o «Archivada» después de haber
   * sido aprobada (PRI-367: tiene {@code approvedAt}, así que el reporte refleja esa aprobación).
   * Una archivada que se descartó sin aprobar no tiene reporte. El preliminar, en cambio, solo en
   * auditoría (ver {@link #loadForAudit(UUID)}). El endpoint se puede llamar directo con el id de
   * cualquier evaluación, por eso se valida acá y no solo en la pantalla. Generar un reporte no
   * modifica la evaluación.
   */
  private Evaluation loadApproved(UUID evaluationId) {
    Evaluation eval = load(evaluationId);
    if (!isReportable(eval)) {
      throw new ConflictException(
          "El reporte final y el ejecutivo sólo pueden exportarse con la evaluación 'Aprobada', o"
              + " 'Archivada' después de haber sido aprobada (estado actual: "
              + statusLabel(eval.getStatus())
              + ")");
    }
    return eval;
  }

  // Package-private: TechnicalReportService (PRI-310) aplica el mismo criterio.
  static boolean isReportable(Evaluation eval) {
    return isReportable(eval.getStatus(), eval.getApprovedAt());
  }

  /** El mismo criterio para quien no tiene la entidad cargada. */
  static boolean isReportable(Evaluation.Status status, OffsetDateTime approvedAt) {
    return status == Evaluation.Status.APPROVED
        || (status == Evaluation.Status.ARCHIVED && approvedAt != null);
  }

  /** Igual que {@link #load(UUID)}, pero exige que la evaluación esté "En Auditoría". */
  private Evaluation loadForAudit(UUID evaluationId) {
    Evaluation eval = load(evaluationId);
    currentUser.assertNoAuditConflict(eval.getOrganization());
    if (eval.getStatus() != Evaluation.Status.IN_AUDIT) {
      throw new ConflictException(
          "El informe preliminar sólo puede exportarse con la evaluación en estado 'En"
              + " Auditoría' (estado actual: "
              + statusLabel(eval.getStatus())
              + ")");
    }
    return eval;
  }

  /**
   * Subcategorías con brecha (gap > 0) que no tienen ninguna evidencia cargada: ni evidencia
   * general (sin control asociado) ni evidencia de un control que pertenezca a esa subcategoría
   * (ver CatalogControl.effectiveSubcategories).
   */
  private List<MaturityTargets.Result> missingEvidence(
      UUID evaluationId, List<MaturityTargets.Result> results) {
    List<Evidence> evidences = evidenceRepo.findByEvaluationIdOrderByUploadedAtDesc(evaluationId);
    if (evidences.stream().anyMatch(Evidence::isUnassigned)) {
      // Hay evidencia general (no atada a un control puntual): no podemos afirmar que falte
      // evidencia en ninguna subcategoría puntual.
      return List.of();
    }
    Set<UUID> subcategoriesWithEvidence = new HashSet<>();
    for (Evidence e : evidences) {
      for (CatalogControl control : e.supportedControls()) {
        control.effectiveSubcategories().forEach(sc -> subcategoriesWithEvidence.add(sc.getId()));
      }
    }
    return results.stream()
        .filter(MaturityTargets.Result::hasGap)
        .filter(r -> !subcategoriesWithEvidence.contains(r.subcategoryId()))
        .toList();
  }

  private void addPdfObservations(Document document, List<AuditObservation> observations)
      throws DocumentException {
    Paragraph heading = new Paragraph("Observaciones de Auditoría", PdfA.font(true, 12, SLATE_900));
    heading.setSpacingAfter(6);
    document.add(heading);

    if (observations.isEmpty()) {
      Paragraph empty =
          new Paragraph("Sin observaciones registradas.", PdfA.font(false, 9, SLATE_500));
      empty.setSpacingAfter(16);
      document.add(empty);
      return;
    }

    PdfPTable table = new PdfPTable(4);
    table.setWidthPercentage(100);
    table.setWidths(new float[] {1.2f, 3.6f, 1.2f, 1f});
    table.setSpacingAfter(16);
    addTableHeader(table, "Tipo", "Descripción", "Estado", "Fecha");
    boolean shaded = false;
    for (AuditObservation o : observations) {
      Color bg = shaded ? SLATE_50 : Color.WHITE;
      addBodyCell(table, observationTypeLabel(o.getType()), bg, Element.ALIGN_LEFT, SLATE_900);
      addBodyCell(table, o.getDescription(), bg, Element.ALIGN_LEFT, SLATE_900);
      addBodyCell(
          table,
          observationStatusLabel(o.getStatus()),
          bg,
          Element.ALIGN_CENTER,
          o.getStatus() == AuditObservation.ObservationStatus.OPEN ? DANGER : SLATE_900);
      addBodyCell(table, o.getCreatedAt().format(DATE_FMT), bg, Element.ALIGN_CENTER, SLATE_500);
      shaded = !shaded;
    }
    document.add(table);
  }

  private void addPdfMissingEvidence(
      Document document, List<MaturityTargets.Result> missingEvidence) throws DocumentException {
    Paragraph heading = new Paragraph("Evidencias Faltantes", PdfA.font(true, 12, SLATE_900));
    heading.setSpacingAfter(6);
    document.add(heading);

    if (missingEvidence.isEmpty()) {
      Paragraph empty =
          new Paragraph(
              "No se detectaron subcategorías con brecha sin evidencia asociada.",
              PdfA.font(false, 9, SLATE_500));
      empty.setSpacingAfter(16);
      document.add(empty);
      return;
    }

    PdfPTable table = new PdfPTable(4);
    table.setWidthPercentage(100);
    table.setWidths(new float[] {3.4f, 1f, 1f, 1f});
    table.setSpacingAfter(16);
    addTableHeader(table, "Subcategoría", "Actual", "Objetivo", "Brecha");
    boolean shaded = false;
    for (MaturityTargets.Result r : missingEvidence) {
      Color bg = shaded ? SLATE_50 : Color.WHITE;
      addBodyCell(
          table, r.functionName() + " › " + r.subcategoryName(), bg, Element.ALIGN_LEFT, SLATE_900);
      addLevelCell(table, r.currentLevel(), bg);
      addBodyCell(table, String.valueOf(r.targetLevel()), bg, Element.ALIGN_CENTER, SLATE_900);
      addBodyCell(table, String.valueOf(r.gap()), bg, Element.ALIGN_CENTER, DANGER);
      shaded = !shaded;
    }
    document.add(table);
  }

  private void addObservationsSheet(XSSFWorkbook workbook, List<AuditObservation> observations) {
    Sheet sheet = workbook.createSheet("Observaciones");
    XSSFCellStyle headerStyle =
        xlStyle(workbook, BRAND, Color.WHITE, true, 10, HorizontalAlignment.CENTER);
    Row header = sheet.createRow(0);
    String[] cols = {"Tipo", "Descripción", "Estado", "Fecha"};
    for (int i = 0; i < cols.length; i++) {
      setCell(header, i, cols[i], headerStyle);
    }
    boolean shaded = false;
    int rowIdx = 1;
    for (AuditObservation o : observations) {
      Row row = sheet.createRow(rowIdx++);
      Color bg = shaded ? SLATE_50 : Color.WHITE;
      XSSFCellStyle textStyle =
          xlStyle(workbook, bg, SLATE_900, false, 10, HorizontalAlignment.LEFT);
      setCell(row, 0, observationTypeLabel(o.getType()), textStyle);
      setCell(row, 1, o.getDescription(), textStyle);
      setCell(row, 2, observationStatusLabel(o.getStatus()), textStyle);
      setCell(row, 3, o.getCreatedAt().format(DATE_FMT), textStyle);
      shaded = !shaded;
    }
    for (int i = 0; i < cols.length; i++) {
      sheet.autoSizeColumn(i);
      sheet.setColumnWidth(i, Math.min(sheet.getColumnWidth(i) + 512, 42 * 256));
    }
  }

  private void addMissingEvidenceSheet(
      XSSFWorkbook workbook, List<MaturityTargets.Result> missingEvidence) {
    Sheet sheet = workbook.createSheet("Evidencias Faltantes");
    XSSFCellStyle headerStyle =
        xlStyle(workbook, BRAND, Color.WHITE, true, 10, HorizontalAlignment.CENTER);
    Row header = sheet.createRow(0);
    String[] cols = {"Subcategoría", "Actual", "Objetivo", "Brecha"};
    for (int i = 0; i < cols.length; i++) {
      setCell(header, i, cols[i], headerStyle);
    }
    boolean shaded = false;
    int rowIdx = 1;
    for (MaturityTargets.Result r : missingEvidence) {
      Row row = sheet.createRow(rowIdx++);
      Color bg = shaded ? SLATE_50 : Color.WHITE;
      setCell(
          row,
          0,
          r.functionName() + " › " + r.subcategoryName(),
          xlStyle(workbook, bg, SLATE_900, false, 10, HorizontalAlignment.LEFT));
      setCell(
          row,
          1,
          r.currentLevel(),
          xlStyle(workbook, bg, SLATE_900, false, 10, HorizontalAlignment.CENTER));
      setCell(
          row,
          2,
          r.targetLevel(),
          xlStyle(workbook, bg, SLATE_900, false, 10, HorizontalAlignment.CENTER));
      setCell(row, 3, r.gap(), xlStyle(workbook, bg, DANGER, true, 10, HorizontalAlignment.CENTER));
      shaded = !shaded;
    }
    for (int i = 0; i < cols.length; i++) {
      sheet.autoSizeColumn(i);
      sheet.setColumnWidth(i, Math.min(sheet.getColumnWidth(i) + 512, 42 * 256));
    }
  }

  private static final Map<AuditObservation.ObservationType, String> OBSERVATION_TYPE_LABELS =
      Map.of(
          AuditObservation.ObservationType.OBSERVATION, "Observación",
          AuditObservation.ObservationType.NON_CONFORMITY, "No Conformidad",
          AuditObservation.ObservationType.RECOMMENDATION, "Recomendación");

  private static String observationTypeLabel(AuditObservation.ObservationType type) {
    return OBSERVATION_TYPE_LABELS.getOrDefault(type, type.name());
  }

  private static final Map<AuditObservation.ObservationStatus, String> OBSERVATION_STATUS_LABELS =
      Map.of(
          AuditObservation.ObservationStatus.OPEN, "Abierta",
          AuditObservation.ObservationStatus.IN_PROGRESS, "En Progreso",
          AuditObservation.ObservationStatus.RESOLVED, "Resuelta",
          AuditObservation.ObservationStatus.CLOSED, "Cerrada");

  private static String observationStatusLabel(AuditObservation.ObservationStatus status) {
    return OBSERVATION_STATUS_LABELS.getOrDefault(status, status.name());
  }

  // =====================================================================================
  // Datos compartidos
  // =====================================================================================

  /**
   * Auditores que efectivamente trabajaron la evaluacion: autores de sus observaciones de auditoria
   * y de sus dictamenes por control. Vacio mientras nadie auditó, y entonces el reporte omite el
   * campo.
   */
  private List<String> auditorNames(UUID evaluationId) {
    TreeSet<String> names = new TreeSet<>();
    for (AuditObservation o : obsRepo.findByEvaluationIdOrderByCreatedAtDesc(evaluationId)) {
      addName(names, o.getCreatedBy());
    }
    for (AuditControlVerdict v : verdictRepo.findByEvaluationId(evaluationId)) {
      addName(names, v.getSetBy());
    }
    return List.copyOf(names);
  }

  private static void addName(TreeSet<String> names, User user) {
    if (user == null) {
      return;
    }
    String name =
        ((user.getFirstName() == null ? "" : user.getFirstName())
                + " "
                + (user.getLastName() == null ? "" : user.getLastName()))
            .trim();
    if (!name.isEmpty()) {
      names.add(name);
    }
  }

  /** Texto del encabezado de impresion de Excel; «&» se duplica porque POI lo usa como escape. */
  private static String printHeader(Evaluation eval, List<String> auditors) {
    String text =
        "PRISMA · "
            + eval.getOrganization().getName()
            + " · "
            + eval.getName()
            + " · MCU "
            + eval.getCatalogVersion()
            + " · "
            + OffsetDateTime.now().format(DATE_FMT)
            + (auditors.isEmpty() ? "" : " · Auditor: " + String.join(", ", auditors));
    return text.replace("&", "&&");
  }

  private Evaluation load(UUID evaluationId) {
    Evaluation eval =
        evalRepo
            .findById(evaluationId)
            .orElseThrow(() -> new ResourceNotFoundException("Evaluación", evaluationId));
    currentUser.assertOrganizationAccess(eval.getOrganization().getId());
    return eval;
  }

  /** Los resultados con el objetivo y la brecha que corresponden al perfil de la evaluación. */
  private List<MaturityTargets.Result> results(Evaluation eval) {
    return MaturityTargets.apply(
        eval,
        matRepo.findByEvaluationId(eval.getId()),
        () -> controlRepo.findByVersionOrdered(eval.getCatalogVersion()));
  }

  private Summary summarize(List<MaturityTargets.Result> results) {
    double avgCurrent =
        results.stream().mapToInt(MaturityTargets.Result::currentLevel).average().orElse(0);
    // El promedio de brecha es sobre las subcategorías exigidas.
    double avgGap =
        results.stream()
            .filter(MaturityTargets.Result::required)
            .mapToInt(MaturityTargets.Result::gap)
            .average()
            .orElse(0);
    long functionsWithGap =
        results.stream()
            .filter(MaturityTargets.Result::hasGap)
            .map(MaturityTargets.Result::functionId)
            .distinct()
            .count();
    // Se cuentan sobre las funciones que podrían tener brecha: una sin ninguna subcategoría
    // exigida queda fuera, igual que sus subcategorías.
    long requiredFunctions =
        results.stream()
            .filter(MaturityTargets.Result::required)
            .map(MaturityTargets.Result::functionId)
            .distinct()
            .count();
    List<MaturityTargets.Result> topGaps =
        results.stream()
            .filter(MaturityTargets.Result::hasGap)
            .sorted(Comparator.comparingInt((MaturityTargets.Result r) -> r.gap()).reversed())
            .limit(TOP_GAPS)
            .toList();
    int notRequired = (int) results.stream().filter(r -> !r.required()).count();
    return new Summary(
        (int) Math.round(avgCurrent),
        avgGap,
        functionsWithGap,
        requiredFunctions,
        topGaps,
        notRequired);
  }

  private record Summary(
      int avgCurrent,
      double avgGap,
      long functionsWithGap,
      long requiredFunctions,
      List<MaturityTargets.Result> topGaps,
      int notRequired) {

    /** «n de X»: las funciones con brecha sobre las que tienen alguna subcategoría exigida. */
    String functionsWithGapText() {
      return functionsWithGap + " de " + requiredFunctions;
    }
  }

  /** Color de la escala de madurez 0 a 4; el 0 y cualquier valor fuera de escala van en gris. */
  static Color maturityColor(int level) {
    return switch (level) {
      case 1 -> new Color(239, 68, 68); // red-500
      case 2 -> new Color(249, 115, 22); // orange-500
      case 3 -> new Color(234, 179, 8); // amber-500
      case 4 -> new Color(34, 197, 94); // green-500
      default -> new Color(148, 163, 184); // slate-400
    };
  }

  private static final Map<Evaluation.Status, String> STATUS_LABELS =
      Map.of(
          Evaluation.Status.DRAFT, "Borrador",
          Evaluation.Status.IN_PROGRESS, "En Curso",
          Evaluation.Status.READY_FOR_AUDIT, "Lista para Auditoría",
          Evaluation.Status.IN_AUDIT, "En Auditoría",
          Evaluation.Status.APPROVED, "Aprobada",
          Evaluation.Status.RETURNED, "Devuelta",
          Evaluation.Status.ARCHIVED, "Archivada");

  static String statusLabel(Evaluation.Status status) {
    return STATUS_LABELS.getOrDefault(status, status.name());
  }
}
