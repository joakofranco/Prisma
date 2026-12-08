package uy.edu.prisma.application;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import uy.edu.prisma.domain.entity.AuditControlVerdict;
import uy.edu.prisma.domain.entity.AuditObservation;
import uy.edu.prisma.domain.entity.CatalogCategory;
import uy.edu.prisma.domain.entity.CatalogControl;
import uy.edu.prisma.domain.entity.CatalogFunction;
import uy.edu.prisma.domain.entity.CatalogSubcategory;
import uy.edu.prisma.domain.entity.Evaluation;
import uy.edu.prisma.domain.entity.ImprovementPlan;
import uy.edu.prisma.domain.entity.MaturityResult;
import uy.edu.prisma.domain.entity.Organization;
import uy.edu.prisma.domain.entity.User;
import uy.edu.prisma.domain.exception.ConflictException;
import uy.edu.prisma.domain.exception.ResourceNotFoundException;
import uy.edu.prisma.domain.repository.AuditControlVerdictRepository;
import uy.edu.prisma.domain.repository.AuditObservationRepository;
import uy.edu.prisma.domain.repository.CatalogControlRepository;
import uy.edu.prisma.domain.repository.CatalogSubcategoryRepository;
import uy.edu.prisma.domain.repository.EvaluationRepository;
import uy.edu.prisma.domain.repository.EvidenceRepository;
import uy.edu.prisma.domain.repository.ImprovementPlanRepository;
import uy.edu.prisma.domain.repository.MaturityResultRepository;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ReportServiceTest {

  @Mock private EvaluationRepository evalRepo;
  @Mock private MaturityResultRepository matRepo;
  @Mock private AuditObservationRepository obsRepo;
  @Mock private EvidenceRepository evidenceRepo;
  @Mock private CurrentUserService currentUser;
  @Mock private AuditControlVerdictRepository verdictRepo;
  @Mock private ImprovementPlanRepository planRepo;
  @Mock private CatalogSubcategoryRepository subcategoryRepo;
  @Mock private CatalogControlRepository controlRepo;

  private ReportService service;
  private Evaluation eval;

  @BeforeEach
  void setUp() {
    when(currentUser.isGlobalRole()).thenReturn(true);
    service =
        new ReportService(
            evalRepo,
            matRepo,
            obsRepo,
            evidenceRepo,
            currentUser,
            verdictRepo,
            planRepo,
            subcategoryRepo,
            controlRepo);
    eval =
        Evaluation.builder()
            .id(UUID.randomUUID())
            .name("Evaluacion 2026")
            .organization(Organization.builder().id(UUID.randomUUID()).name("Acme").build())
            .catalogVersion("5.0")
            .status(Evaluation.Status.APPROVED)
            .updatedAt(OffsetDateTime.now())
            .build();
  }

  private List<MaturityResult> results() {
    MaturityResult r =
        MaturityResult.builder()
            .functionName("Riesgos")
            .categoryName("Gobierno")
            .subcategoryName("Politica")
            .currentLevel(3)
            .targetLevel(4)
            .gap(1)
            .build();
    return List.of(r);
  }

  @Test
  void theMaturityColorScaleGoesFromZeroToFour() {
    java.awt.Color gray = ReportService.maturityColor(0);
    for (int level = 1; level <= 4; level++) {
      assertNotEquals(gray, ReportService.maturityColor(level));
    }
    // No existe el nivel 5 en la escala: se trata como cualquier valor fuera de rango.
    assertEquals(gray, ReportService.maturityColor(5));
  }

  @Test
  void generatePdfProducesValidDocument() {
    when(evalRepo.findById(eval.getId())).thenReturn(Optional.of(eval));
    when(matRepo.findByEvaluationId(eval.getId())).thenReturn(results());

    byte[] pdf = service.generatePdf(eval.getId());

    assertTrue(pdf.length > 100);
    String header = new String(pdf, 0, 5, java.nio.charset.StandardCharsets.UTF_8);
    assertEquals("%PDF-", header);
  }

  @Test
  void generateExcelProducesWorkbook() {
    when(evalRepo.findById(eval.getId())).thenReturn(Optional.of(eval));
    when(matRepo.findByEvaluationId(eval.getId())).thenReturn(results());

    byte[] xlsx = service.generateExcel(eval.getId());

    assertTrue(xlsx.length > 100);
    assertEquals('P', xlsx[0]);
    assertEquals('K', xlsx[1]);
  }

  // ---- PRI-378: el reporte final (PDF y Excel) lleva las observaciones del auditor ----

  private static List<AuditObservation> twoObservations() {
    return List.of(
        AuditObservation.builder()
            .type(AuditObservation.ObservationType.NON_CONFORMITY)
            .description("Falta política documentada de respaldo")
            .status(AuditObservation.ObservationStatus.OPEN)
            .createdAt(OffsetDateTime.now())
            .build(),
        AuditObservation.builder()
            .type(AuditObservation.ObservationType.RECOMMENDATION)
            .description("Revisar el inventario de activos")
            .status(AuditObservation.ObservationStatus.RESOLVED)
            .createdAt(OffsetDateTime.now())
            .build());
  }

  @Test
  void finalPdfIncludesTheAuditObservations() throws Exception {
    when(evalRepo.findById(eval.getId())).thenReturn(Optional.of(eval));
    when(matRepo.findByEvaluationId(eval.getId())).thenReturn(results());
    when(obsRepo.findByEvaluationIdOrderByCreatedAtDesc(eval.getId()))
        .thenReturn(twoObservations());

    String text = allText(service.generatePdf(eval.getId()));

    assertTrue(text.contains("Observaciones de Auditoría"), "sección de observaciones");
    assertTrue(text.contains("Falta política documentada de respaldo"), text);
    assertTrue(text.contains("Revisar el inventario de activos"), text);
    assertTrue(text.contains("Abierta") && text.contains("Resuelta"), "estados");
  }

  @Test
  void finalPdfSaysSoWhenThereAreNoObservations() throws Exception {
    when(evalRepo.findById(eval.getId())).thenReturn(Optional.of(eval));
    when(matRepo.findByEvaluationId(eval.getId())).thenReturn(results());
    when(obsRepo.findByEvaluationIdOrderByCreatedAtDesc(eval.getId())).thenReturn(List.of());

    String text = allText(service.generatePdf(eval.getId()));

    assertTrue(text.contains("Observaciones de Auditoría"), text);
    assertTrue(text.contains("Sin observaciones registradas."), text);
  }

  @Test
  void finalExcelHasAnObservationsSheetWithTheAuditObservations() throws Exception {
    when(evalRepo.findById(eval.getId())).thenReturn(Optional.of(eval));
    when(matRepo.findByEvaluationId(eval.getId())).thenReturn(results());
    when(obsRepo.findByEvaluationIdOrderByCreatedAtDesc(eval.getId()))
        .thenReturn(twoObservations());

    try (org.apache.poi.xssf.usermodel.XSSFWorkbook workbook =
        new org.apache.poi.xssf.usermodel.XSSFWorkbook(
            new java.io.ByteArrayInputStream(service.generateExcel(eval.getId())))) {
      org.apache.poi.ss.usermodel.Sheet sheet = workbook.getSheet("Observaciones");

      assertNotNull(sheet, "falta la hoja Observaciones");
      assertEquals("Descripción", sheet.getRow(0).getCell(1).getStringCellValue());
      assertEquals(
          "Falta política documentada de respaldo",
          sheet.getRow(1).getCell(1).getStringCellValue());
      assertEquals("Abierta", sheet.getRow(1).getCell(2).getStringCellValue());
      assertEquals(
          "Revisar el inventario de activos", sheet.getRow(2).getCell(1).getStringCellValue());
      assertEquals("Resuelta", sheet.getRow(2).getCell(2).getStringCellValue());
    }
  }

  @Test
  void generatePdfThrowsWhenEvaluationMissing() {
    UUID id = UUID.randomUUID();
    when(evalRepo.findById(id)).thenReturn(Optional.empty());

    assertThrows(ResourceNotFoundException.class, () -> service.generatePdf(id));
  }

  @Test
  void generateExcelThrowsWhenEvaluationMissing() {
    UUID id = UUID.randomUUID();
    when(evalRepo.findById(id)).thenReturn(Optional.empty());

    assertThrows(ResourceNotFoundException.class, () -> service.generateExcel(id));
  }

  @Test
  void generatePreliminaryPdfProducesValidDocument() {
    eval.setStatus(Evaluation.Status.IN_AUDIT);
    when(evalRepo.findById(eval.getId())).thenReturn(Optional.of(eval));
    when(matRepo.findByEvaluationId(eval.getId())).thenReturn(results());
    when(obsRepo.findByEvaluationIdOrderByCreatedAtDesc(eval.getId()))
        .thenReturn(
            List.of(
                AuditObservation.builder()
                    .type(AuditObservation.ObservationType.OBSERVATION)
                    .description("Falta política documentada")
                    .status(AuditObservation.ObservationStatus.OPEN)
                    .createdAt(OffsetDateTime.now())
                    .build()));
    when(evidenceRepo.findByEvaluationIdOrderByUploadedAtDesc(eval.getId())).thenReturn(List.of());

    byte[] pdf = service.generatePreliminaryPdf(eval.getId());

    assertTrue(pdf.length > 100);
    assertEquals("%PDF-", new String(pdf, 0, 5, java.nio.charset.StandardCharsets.UTF_8));
  }

  @Test
  void generatePreliminaryExcelProducesWorkbook() {
    eval.setStatus(Evaluation.Status.IN_AUDIT);
    when(evalRepo.findById(eval.getId())).thenReturn(Optional.of(eval));
    when(matRepo.findByEvaluationId(eval.getId())).thenReturn(results());
    when(obsRepo.findByEvaluationIdOrderByCreatedAtDesc(eval.getId())).thenReturn(List.of());
    when(evidenceRepo.findByEvaluationIdOrderByUploadedAtDesc(eval.getId())).thenReturn(List.of());

    byte[] xlsx = service.generatePreliminaryExcel(eval.getId());

    assertTrue(xlsx.length > 100);
    assertEquals('P', xlsx[0]);
    assertEquals('K', xlsx[1]);
  }

  @Test
  void generatePreliminaryPdfThrowsWhenEvaluationNotInAudit() {
    eval.setStatus(Evaluation.Status.DRAFT);
    when(evalRepo.findById(eval.getId())).thenReturn(Optional.of(eval));

    assertThrows(ConflictException.class, () -> service.generatePreliminaryPdf(eval.getId()));
  }

  @Test
  void generatePreliminaryExcelThrowsWhenEvaluationNotInAudit() {
    eval.setStatus(Evaluation.Status.APPROVED);
    when(evalRepo.findById(eval.getId())).thenReturn(Optional.of(eval));

    assertThrows(ConflictException.class, () -> service.generatePreliminaryExcel(eval.getId()));
  }

  // ---- PRI-309: el reporte final y el ejecutivo solo con la evaluación aprobada ----

  private static final List<Evaluation.Status> NOT_APPROVED =
      List.of(
          Evaluation.Status.DRAFT,
          Evaluation.Status.IN_PROGRESS,
          Evaluation.Status.READY_FOR_AUDIT,
          Evaluation.Status.IN_AUDIT,
          Evaluation.Status.RETURNED,
          Evaluation.Status.ARCHIVED);

  @Test
  void finalAndExecutiveReportsAreRejectedUnlessTheEvaluationIsApproved() {
    when(evalRepo.findById(eval.getId())).thenReturn(Optional.of(eval));
    when(matRepo.findByEvaluationId(eval.getId())).thenReturn(results());

    for (Evaluation.Status status : NOT_APPROVED) {
      eval.setStatus(status);
      for (var report :
          List.<java.util.function.Function<UUID, byte[]>>of(
              service::generatePdf, service::generateExcel, service::generateExecutivePdf)) {
        ConflictException error =
            assertThrows(ConflictException.class, () -> report.apply(eval.getId()), status.name());
        assertTrue(error.getMessage().contains("Aprobada"), error.getMessage());
      }
    }
    // Se rechaza antes de leer los resultados: no se calcula nada para un reporte que no va.
    verify(matRepo, never()).findByEvaluationId(any());
  }

  @Test
  void theRejectionMessageSaysTheCurrentStatus() {
    eval.setStatus(Evaluation.Status.IN_AUDIT);
    when(evalRepo.findById(eval.getId())).thenReturn(Optional.of(eval));

    ConflictException error =
        assertThrows(ConflictException.class, () -> service.generatePdf(eval.getId()));

    assertTrue(error.getMessage().contains("En Auditoría"), error.getMessage());
  }

  @Test
  void anApprovedEvaluationStillGetsTheFinalReports() {
    when(evalRepo.findById(eval.getId())).thenReturn(Optional.of(eval));
    when(matRepo.findByEvaluationId(eval.getId())).thenReturn(results());

    assertTrue(service.generatePdf(eval.getId()).length > 100);
    assertTrue(service.generateExcel(eval.getId()).length > 100);
    assertTrue(service.generateExecutivePdf(eval.getId()).length > 100);
  }

  @Test
  void thePreliminaryReportKeepsRequiringInAuditAndNotApproved() {
    when(evalRepo.findById(eval.getId())).thenReturn(Optional.of(eval));
    when(matRepo.findByEvaluationId(eval.getId())).thenReturn(results());
    when(obsRepo.findByEvaluationIdOrderByCreatedAtDesc(eval.getId())).thenReturn(List.of());
    when(evidenceRepo.findByEvaluationIdOrderByUploadedAtDesc(eval.getId())).thenReturn(List.of());

    // Aprobada: el preliminar ya no corresponde.
    assertThrows(ConflictException.class, () -> service.generatePreliminaryPdf(eval.getId()));
    // En auditoría: el preliminar sí, y el final no.
    eval.setStatus(Evaluation.Status.IN_AUDIT);
    assertTrue(service.generatePreliminaryPdf(eval.getId()).length > 100);
    assertThrows(ConflictException.class, () -> service.generatePdf(eval.getId()));
  }

  // ---- PRI-367: reportes de evaluaciones archivadas ----

  private void archivedAfterApproval() {
    eval.setStatus(Evaluation.Status.ARCHIVED);
    eval.setApprovedAt(OffsetDateTime.of(2025, 10, 15, 10, 0, 0, 0, java.time.ZoneOffset.UTC));
  }

  @Test
  void anArchivedEvaluationThatWasApprovedGetsTheFinalAndExecutiveReports() {
    archivedAfterApproval();
    when(evalRepo.findById(eval.getId())).thenReturn(Optional.of(eval));
    when(matRepo.findByEvaluationId(eval.getId())).thenReturn(results());

    assertTrue(service.generatePdf(eval.getId()).length > 100);
    assertTrue(service.generateExcel(eval.getId()).length > 100);
    assertTrue(service.generateExecutivePdf(eval.getId()).length > 100);
  }

  @Test
  void anArchivedEvaluationDiscardedWithoutApprovalHasNoReport() {
    eval.setStatus(Evaluation.Status.ARCHIVED);
    eval.setApprovedAt(null);
    when(evalRepo.findById(eval.getId())).thenReturn(Optional.of(eval));

    ConflictException error =
        assertThrows(ConflictException.class, () -> service.generatePdf(eval.getId()));

    assertTrue(error.getMessage().contains("Archivada"), error.getMessage());
  }

  @Test
  void theReportsOfAnArchivedEvaluationShowWhenItWasApproved() throws Exception {
    archivedAfterApproval();
    withExecutiveData(results(), List.of());

    String finalReport = allText(service.generatePdf(eval.getId()));
    String executive = allText(service.generateExecutivePdf(eval.getId()));

    for (String text : List.of(finalReport, executive)) {
      assertTrue(text.contains("APROBADA"), text);
      assertTrue(text.contains("15/10/2025"), text);
      assertTrue(text.contains("Archivada"), text);
    }
  }

  @Test
  void generatingAReportDoesNotModifyTheEvaluation() {
    archivedAfterApproval();
    when(evalRepo.findById(eval.getId())).thenReturn(Optional.of(eval));
    when(matRepo.findByEvaluationId(eval.getId())).thenReturn(results());

    service.generatePdf(eval.getId());
    service.generateExcel(eval.getId());
    service.generateExecutivePdf(eval.getId());

    assertEquals(Evaluation.Status.ARCHIVED, eval.getStatus());
    verify(evalRepo, never()).save(any());
    verify(planRepo, never()).markOverdue();
  }

  // ---- PRI-309: reporte ejecutivo ----

  private static final String[] FUNCTIONS = {
    "Gobernar", "Identificar", "Proteger", "Detectar", "Responder", "Recuperar"
  };

  /** Resultados de {@code functions} funciones, con {@code perFunction} subcategorías cada una. */
  private List<MaturityResult> functionResults(int functions, int perFunction) {
    List<MaturityResult> out = new java.util.ArrayList<>();
    for (int f = 0; f < functions; f++) {
      UUID functionId = UUID.randomUUID();
      for (int i = 0; i < perFunction; i++) {
        out.add(
            MaturityResult.builder()
                .functionId(functionId)
                .functionName(FUNCTIONS[f])
                .categoryName("Categoria " + f)
                .subcategoryName("Subcategoria " + f + "." + i)
                .currentLevel(1 + (f + i) % 4)
                .targetLevel(4)
                .gap((f + i) % 3)
                .build());
      }
    }
    return out;
  }

  private ImprovementPlan plan(
      String action,
      ImprovementPlan.Priority priority,
      java.time.LocalDate due,
      ImprovementPlan.PlanStatus status,
      int createdMinutesAgo) {
    return ImprovementPlan.builder()
        .id(UUID.randomUUID())
        .evaluation(eval)
        .action(action)
        .responsible("Ana")
        .priority(priority)
        .status(status)
        .dueDate(due)
        .createdAt(OffsetDateTime.now().minusMinutes(createdMinutesAgo))
        .build();
  }

  private static int pageCount(byte[] pdf) throws Exception {
    com.lowagie.text.pdf.PdfReader reader = new com.lowagie.text.pdf.PdfReader(pdf);
    try {
      return reader.getNumberOfPages();
    } finally {
      reader.close();
    }
  }

  private String allText(byte[] pdf) throws Exception {
    StringBuilder text = new StringBuilder();
    for (int p = 1; p <= pageCount(pdf); p++) {
      text.append(pdfPageText(pdf, p)).append('\n');
    }
    return text.toString();
  }

  private void withExecutiveData(List<MaturityResult> results, List<ImprovementPlan> plans) {
    when(evalRepo.findById(eval.getId())).thenReturn(Optional.of(eval));
    when(matRepo.findByEvaluationId(eval.getId())).thenReturn(results);
    when(planRepo.findByEvaluationIdOrderByCreatedAtDesc(eval.getId())).thenReturn(plans);
  }

  @Test
  void executiveReportIsAValidPdfOfOneOrTwoPagesWithAllTheRequestedData() throws Exception {
    eval.setCommunityProfile(
        uy.edu.prisma.domain.entity.CommunityProfile.builder()
            .id(UUID.randomUUID())
            .name("Perfil Básico")
            .build());
    withExecutiveData(
        functionResults(6, 5),
        List.of(
            plan(
                "Definir la política de respaldo",
                ImprovementPlan.Priority.HIGH,
                java.time.LocalDate.of(2026, 12, 15),
                ImprovementPlan.PlanStatus.PENDING,
                1)));

    byte[] pdf = service.generateExecutivePdf(eval.getId());

    assertEquals("%PDF-", new String(pdf, 0, 5, java.nio.charset.StandardCharsets.UTF_8));
    assertTrue(pageCount(pdf) <= 2, "páginas: " + pageCount(pdf));
    String text = allText(pdf);
    // Los seis datos que pide el Jira.
    assertTrue(text.contains("Acme"), "organización");
    assertTrue(text.contains("Evaluacion 2026"), "evaluación");
    assertTrue(text.contains("Perfil Básico"), "perfil comunitario");
    assertTrue(text.contains("NIVEL DE MADUREZ GLOBAL"), "madurez global");
    assertTrue(text.contains("Madurez por Función"), "radar");
    assertTrue(text.contains("Principales Brechas"), "mayores brechas");
    assertTrue(text.contains("Definir la política de respaldo"), "acciones del plan");
    assertTrue(text.contains("Reporte Ejecutivo"));
  }

  @Test
  void theRadarHasOneAxisPerFunction() throws Exception {
    withExecutiveData(functionResults(6, 3), List.of());

    String text = allText(service.generateExecutivePdf(eval.getId()));

    for (String function : FUNCTIONS) {
      assertTrue(text.contains(function), "falta el eje de " + function);
    }
    assertTrue(text.contains("Nivel actual") && text.contains("Nivel objetivo"), "leyenda");
  }

  @Test
  void aSmallNumberOfFunctionsFallsBackToATableInsteadOfAShapelessRadar() throws Exception {
    withExecutiveData(functionResults(2, 3), List.of());

    String text = allText(service.generateExecutivePdf(eval.getId()));

    assertTrue(text.contains("Gobernar") && text.contains("Identificar"));
    assertFalse(text.contains("Nivel objetivo"), "sin leyenda de radar");
  }

  @Test
  void anEvaluationWithoutResultsStillProducesAnExecutiveReport() throws Exception {
    withExecutiveData(List.of(), List.of());

    byte[] pdf = service.generateExecutivePdf(eval.getId());

    assertTrue(pageCount(pdf) <= 2);
    assertTrue(allText(pdf).contains("Sin resultados de madurez"));
  }

  @Test
  void withoutAnImprovementPlanTheSectionSaysSoInsteadOfDisappearing() throws Exception {
    withExecutiveData(functionResults(6, 3), List.of());

    String text = allText(service.generateExecutivePdf(eval.getId()));

    assertTrue(text.contains("Acciones Principales del Plan de Mejora"));
    assertTrue(text.contains("Sin acciones registradas"));
  }

  @Test
  void withoutACommunityProfileItSaysTheWholeCatalogApplies() throws Exception {
    eval.setCommunityProfile(null);
    withExecutiveData(functionResults(6, 2), List.of());

    assertTrue(allText(service.generateExecutivePdf(eval.getId())).contains("Sin perfil"));
  }

  @Test
  void theFiveMainActionsAreChosenByPriorityThenDueDate() throws Exception {
    var high = ImprovementPlan.Priority.HIGH;
    var medium = ImprovementPlan.Priority.MEDIUM;
    var low = ImprovementPlan.Priority.LOW;
    var pending = ImprovementPlan.PlanStatus.PENDING;
    var due =
        (java.util.function.IntFunction<java.time.LocalDate>)
            d -> java.time.LocalDate.of(2026, 12, d);
    withExecutiveData(
        functionResults(6, 2),
        List.of(
            plan("ACCION-baja-temprana", low, due.apply(1), pending, 1),
            plan("ACCION-media-tarde", medium, due.apply(28), pending, 2),
            plan("ACCION-alta-tarde", high, due.apply(30), pending, 3),
            plan("ACCION-alta-temprana", high, due.apply(2), pending, 4),
            plan("ACCION-media-temprana", medium, due.apply(3), pending, 5),
            plan("ACCION-alta-sin-fecha", high, null, pending, 6),
            plan("ACCION-baja-tarde", low, due.apply(29), pending, 7)));

    String text = allText(service.generateExecutivePdf(eval.getId()));

    // Orden esperado: alta (con fecha, luego sin fecha), después media por fecha. Son 5.
    List<String> expected =
        List.of(
            "ACCION-alta-temprana",
            "ACCION-alta-tarde",
            "ACCION-alta-sin-fecha",
            "ACCION-media-temprana",
            "ACCION-media-tarde");
    int last = -1;
    for (String action : expected) {
      int at = text.indexOf(action);
      assertTrue(at > last, action + " fuera de orden o ausente");
      last = at;
    }
    assertFalse(text.contains("ACCION-baja-temprana"), "la sexta y la séptima no entran");
    assertFalse(text.contains("ACCION-baja-tarde"));
  }

  @Test
  void anOverdueActionIsShownAsOverdueAndACompletedOneAsCompleted() throws Exception {
    withExecutiveData(
        functionResults(6, 2),
        List.of(
            plan(
                "Vencida una",
                ImprovementPlan.Priority.HIGH,
                java.time.LocalDate.of(2026, 1, 5),
                ImprovementPlan.PlanStatus.OVERDUE,
                1),
            plan(
                "Hecha una",
                ImprovementPlan.Priority.MEDIUM,
                java.time.LocalDate.of(2026, 3, 5),
                ImprovementPlan.PlanStatus.COMPLETED,
                2)));

    String text = allText(service.generateExecutivePdf(eval.getId()));

    assertTrue(text.contains("Vencida"));
    assertTrue(text.contains("Realizado"));
    assertTrue(text.contains("05/01/2026"));
  }

  @Test
  void veryLongActionsDoNotPushTheReportPastTwoPages() throws Exception {
    String longText =
        "Implementar un procedimiento de gestión de accesos privilegiados. ".repeat(40);
    List<ImprovementPlan> plans = new java.util.ArrayList<>();
    for (int i = 0; i < 8; i++) {
      plans.add(
          plan(
              longText,
              ImprovementPlan.Priority.HIGH,
              java.time.LocalDate.of(2026, 12, 1 + i),
              ImprovementPlan.PlanStatus.PENDING,
              i));
    }
    withExecutiveData(functionResults(6, 10), plans);

    byte[] pdf = service.generateExecutivePdf(eval.getId());

    assertTrue(pageCount(pdf) <= 2, "páginas: " + pageCount(pdf));
    assertTrue(allText(pdf).contains("…"), "la acción larga se recorta");
  }

  @Test
  void everyPageOfTheExecutiveReportRepeatsTheInstitutionalHeader() throws Exception {
    withExecutiveData(functionResults(6, 10), List.of());

    byte[] pdf = service.generateExecutivePdf(eval.getId());

    for (int p = 1; p <= pageCount(pdf); p++) {
      String text = pdfPageText(pdf, p);
      assertTrue(text.contains("Acme"), "organización en la página " + p);
      assertTrue(text.contains("MCU 5.0"), "versión del MCU en la página " + p);
    }
  }

  @Test
  void theExecutiveReportOfAnotherOrganizationIsRejected() {
    when(evalRepo.findById(eval.getId())).thenReturn(Optional.of(eval));
    doThrow(new org.springframework.security.access.AccessDeniedException("otra organización"))
        .when(currentUser)
        .assertOrganizationAccess(any());

    assertThrows(
        org.springframework.security.access.AccessDeniedException.class,
        () -> service.generateExecutivePdf(eval.getId()));
    verify(planRepo, never()).findByEvaluationIdOrderByCreatedAtDesc(any());
  }

  @Test
  void executiveReportOfAMissingEvaluationIsNotFound() {
    UUID id = UUID.randomUUID();
    when(evalRepo.findById(id)).thenReturn(Optional.empty());

    assertThrows(ResourceNotFoundException.class, () -> service.generateExecutivePdf(id));
  }

  // ---- PRI-311: metadatos de identidad en los reportes ----

  private List<MaturityResult> manyResults(int n) {
    List<MaturityResult> out = new java.util.ArrayList<>();
    for (int i = 0; i < n; i++) {
      out.add(
          MaturityResult.builder()
              .functionName("Funcion " + i)
              .categoryName("Categoria " + i)
              .subcategoryName("Subcategoria " + i)
              .currentLevel(i % 5)
              .targetLevel(4)
              .gap(i % 3)
              .build());
    }
    return out;
  }

  private static String pdfPageText(byte[] pdf, int page) throws Exception {
    com.lowagie.text.pdf.PdfReader reader = new com.lowagie.text.pdf.PdfReader(pdf);
    try {
      return new com.lowagie.text.pdf.parser.PdfTextExtractor(reader).getTextFromPage(page);
    } finally {
      reader.close();
    }
  }

  private void withAuditor(String first, String last) {
    User auditor = User.builder().id(UUID.randomUUID()).firstName(first).lastName(last).build();
    AuditObservation obs =
        AuditObservation.builder().description("x").createdBy(auditor).evaluation(eval).build();
    when(obsRepo.findByEvaluationIdOrderByCreatedAtDesc(eval.getId())).thenReturn(List.of(obs));
  }

  @Test
  void pdfRepeatsTheIdentityHeaderOnEveryPage() throws Exception {
    when(evalRepo.findById(eval.getId())).thenReturn(Optional.of(eval));
    when(matRepo.findByEvaluationId(eval.getId())).thenReturn(manyResults(120));

    byte[] pdf = service.generatePdf(eval.getId());

    com.lowagie.text.pdf.PdfReader reader = new com.lowagie.text.pdf.PdfReader(pdf);
    int pages = reader.getNumberOfPages();
    reader.close();
    assertTrue(pages >= 3, "el reporte de prueba debe ocupar varias paginas, tiene " + pages);
    for (int p = 1; p <= pages; p++) {
      String text = pdfPageText(pdf, p);
      assertTrue(text.contains("Acme"), "organizacion en pagina " + p);
      assertTrue(text.contains("Evaluacion 2026"), "evaluacion en pagina " + p);
      assertTrue(text.contains("MCU 5.0"), "version del MCU en pagina " + p);
      assertTrue(text.contains("Página " + p), "pie con numero en pagina " + p);
    }
  }

  @Test
  void pdfInfoBoxShowsUpdatedAndGeneratedDates() throws Exception {
    when(evalRepo.findById(eval.getId())).thenReturn(Optional.of(eval));
    when(matRepo.findByEvaluationId(eval.getId())).thenReturn(results());

    String first = pdfPageText(service.generatePdf(eval.getId()), 1);

    assertTrue(first.contains("ACTUALIZADA"));
    assertTrue(first.contains("GENERADO"));
  }

  @Test
  void pdfShowsAuditorOnlyWhenTheEvaluationHasOne() throws Exception {
    when(evalRepo.findById(eval.getId())).thenReturn(Optional.of(eval));
    when(matRepo.findByEvaluationId(eval.getId())).thenReturn(results());

    String without = pdfPageText(service.generatePdf(eval.getId()), 1);
    assertFalse(without.contains("AUDITOR"));
    assertFalse(without.contains("Auditor:"));

    withAuditor("Ana", "Pérez");
    String with = pdfPageText(service.generatePdf(eval.getId()), 1);
    assertTrue(with.contains("AUDITOR"));
    assertTrue(with.contains("Ana Pérez"));
    assertTrue(with.contains("Auditor: Ana Pérez"));
  }

  @Test
  void auditorsAlsoComeFromControlVerdicts() throws Exception {
    when(evalRepo.findById(eval.getId())).thenReturn(Optional.of(eval));
    when(matRepo.findByEvaluationId(eval.getId())).thenReturn(results());
    User auditor = User.builder().id(UUID.randomUUID()).firstName("Luis").lastName("Gómez").build();
    when(verdictRepo.findByEvaluationId(eval.getId()))
        .thenReturn(List.of(AuditControlVerdict.builder().setBy(auditor).build()));

    assertTrue(pdfPageText(service.generatePdf(eval.getId()), 1).contains("Luis Gómez"));
  }

  @Test
  void excelSummaryListsAuditorOnlyWhenPresentAndSetsPrintHeader() throws Exception {
    when(evalRepo.findById(eval.getId())).thenReturn(Optional.of(eval));
    when(matRepo.findByEvaluationId(eval.getId())).thenReturn(results());

    try (var wb =
        new org.apache.poi.xssf.usermodel.XSSFWorkbook(
            new java.io.ByteArrayInputStream(service.generateExcel(eval.getId())))) {
      assertFalse(summaryLabels(wb).contains("Auditor"));
    }

    withAuditor("Ana", "Pérez");
    try (var wb =
        new org.apache.poi.xssf.usermodel.XSSFWorkbook(
            new java.io.ByteArrayInputStream(service.generateExcel(eval.getId())))) {
      assertTrue(summaryLabels(wb).contains("Auditor"));
      for (org.apache.poi.ss.usermodel.Sheet sheet : wb) {
        String header = sheet.getHeader().getLeft();
        assertTrue(header.contains("Acme"), sheet.getSheetName());
        assertTrue(header.contains("Evaluacion 2026"), sheet.getSheetName());
        assertTrue(header.contains("MCU 5.0"), sheet.getSheetName());
        assertTrue(header.contains("Ana Pérez"), sheet.getSheetName());
      }
    }
  }

  private static List<String> summaryLabels(org.apache.poi.xssf.usermodel.XSSFWorkbook wb) {
    List<String> labels = new java.util.ArrayList<>();
    for (org.apache.poi.ss.usermodel.Row row : wb.getSheet("Resumen")) {
      org.apache.poi.ss.usermodel.Cell cell = row.getCell(0);
      if (cell != null) {
        labels.add(cell.getStringCellValue());
      }
    }
    return labels;
  }

  private List<ImprovementPlan> exportPlans() {
    java.time.LocalDate today = java.time.LocalDate.now();
    return List.of(
        plan(
            "Revisar privilegios",
            ImprovementPlan.Priority.HIGH,
            today.plusDays(10),
            ImprovementPlan.PlanStatus.PENDING,
            1),
        plan(
            "Inventariar datos sensibles",
            ImprovementPlan.Priority.MEDIUM,
            today.plusDays(30),
            ImprovementPlan.PlanStatus.IN_PROGRESS,
            2),
        plan(
            "Registrar excepciones",
            ImprovementPlan.Priority.LOW,
            today.minusDays(5),
            ImprovementPlan.PlanStatus.PENDING,
            3),
        plan(
            "Capacitar al personal",
            ImprovementPlan.Priority.LOW,
            today.minusDays(20),
            ImprovementPlan.PlanStatus.COMPLETED,
            4));
  }

  @Test
  void improvementPlanPdfListsActionsAndSummary() throws Exception {
    when(evalRepo.findById(eval.getId())).thenReturn(Optional.of(eval));
    when(planRepo.findByEvaluationIdOrderByCreatedAtDesc(eval.getId())).thenReturn(exportPlans());

    byte[] pdf = service.generateImprovementPlanPdf(eval.getId());

    assertEquals("%PDF-", new String(pdf, 0, 5, java.nio.charset.StandardCharsets.UTF_8));
    String text = pdfPageText(pdf, 1);
    assertTrue(text.contains("Plan de Mejora"));
    assertTrue(text.contains("Revisar privilegios"));
    assertTrue(text.contains("Capacitar al personal"));
    assertTrue(text.contains("25 %"));
    assertTrue(text.contains("1 de 4 cerradas"));
    assertTrue(text.contains("1 acción vencida"));
  }

  @Test
  void improvementPlanPdfMarksOpenActionsPastDueAsOverdue() throws Exception {
    when(evalRepo.findById(eval.getId())).thenReturn(Optional.of(eval));
    when(planRepo.findByEvaluationIdOrderByCreatedAtDesc(eval.getId())).thenReturn(exportPlans());

    String text = pdfPageText(service.generateImprovementPlanPdf(eval.getId()), 1);

    assertTrue(text.contains("Vencida"));
  }

  @Test
  void improvementPlanExcelHasOneFilteredSheetWithAllColumns() throws Exception {
    when(evalRepo.findById(eval.getId())).thenReturn(Optional.of(eval));
    when(planRepo.findByEvaluationIdOrderByCreatedAtDesc(eval.getId())).thenReturn(exportPlans());

    try (var wb =
        new org.apache.poi.xssf.usermodel.XSSFWorkbook(
            new java.io.ByteArrayInputStream(service.generateImprovementPlanExcel(eval.getId())))) {
      assertEquals(1, wb.getNumberOfSheets());
      var sheet = wb.getSheet("Plan de mejora");
      assertEquals(4, sheet.getLastRowNum());
      assertEquals("Acción", sheet.getRow(0).getCell(0).getStringCellValue());
      assertEquals("Comentarios", sheet.getRow(0).getCell(6).getStringCellValue());
      assertNotNull(sheet.getCTWorksheet().getAutoFilter());
      assertEquals("Revisar privilegios", sheet.getRow(1).getCell(0).getStringCellValue());
      assertEquals("Alta", sheet.getRow(1).getCell(2).getStringCellValue());
    }
  }

  @Test
  void improvementPlanExcelShowsOverdueStatusAndControlCode() throws Exception {
    ImprovementPlan overdue =
        plan(
            "Vieja",
            ImprovementPlan.Priority.HIGH,
            java.time.LocalDate.now().minusDays(3),
            ImprovementPlan.PlanStatus.OVERDUE,
            1);
    overdue.setControl(
        uy.edu.prisma.domain.entity.CatalogControl.builder().code("MCU-AA-11").build());
    when(evalRepo.findById(eval.getId())).thenReturn(Optional.of(eval));
    when(planRepo.findByEvaluationIdOrderByCreatedAtDesc(eval.getId()))
        .thenReturn(List.of(overdue));

    try (var wb =
        new org.apache.poi.xssf.usermodel.XSSFWorkbook(
            new java.io.ByteArrayInputStream(service.generateImprovementPlanExcel(eval.getId())))) {
      var row = wb.getSheet("Plan de mejora").getRow(1);
      assertEquals("MCU-AA-11", row.getCell(1).getStringCellValue());
      assertEquals("Vencida", row.getCell(3).getStringCellValue());
    }
  }

  @Test
  void improvementPlanExportRejectsAnEmptyPlan() {
    when(evalRepo.findById(eval.getId())).thenReturn(Optional.of(eval));
    when(planRepo.findByEvaluationIdOrderByCreatedAtDesc(eval.getId())).thenReturn(List.of());

    assertThrows(
        uy.edu.prisma.domain.exception.InvalidRequestException.class,
        () -> service.generateImprovementPlanPdf(eval.getId()));
    assertThrows(
        uy.edu.prisma.domain.exception.InvalidRequestException.class,
        () -> service.generateImprovementPlanExcel(eval.getId()));
  }

  @Test
  void improvementPlanExportThrowsWhenEvaluationMissing() {
    UUID id = UUID.randomUUID();
    when(evalRepo.findById(id)).thenReturn(Optional.empty());

    assertThrows(ResourceNotFoundException.class, () -> service.generateImprovementPlanPdf(id));
    assertThrows(ResourceNotFoundException.class, () -> service.generateImprovementPlanExcel(id));
  }

  @Test
  void improvementPlanExportDoesNotRequireAnApprovedEvaluation() {
    eval.setStatus(Evaluation.Status.IN_PROGRESS);
    when(evalRepo.findById(eval.getId())).thenReturn(Optional.of(eval));
    when(planRepo.findByEvaluationIdOrderByCreatedAtDesc(eval.getId())).thenReturn(exportPlans());

    assertTrue(service.generateImprovementPlanPdf(eval.getId()).length > 100);
  }

  // ---- PDF/A-1b (RNF-12, PRI-338) ----

  private java.util.Map<String, byte[]> allReportPdfs() {
    eval.setStatus(Evaluation.Status.IN_AUDIT);
    withExecutiveData(functionResults(6, 5), List.of());
    when(obsRepo.findByEvaluationIdOrderByCreatedAtDesc(eval.getId())).thenReturn(List.of());
    when(evidenceRepo.findByEvaluationIdOrderByUploadedAtDesc(eval.getId())).thenReturn(List.of());
    var pdfs = new java.util.LinkedHashMap<String, byte[]>();
    pdfs.put("preliminar", service.generatePreliminaryPdf(eval.getId()));
    eval.setStatus(Evaluation.Status.APPROVED);
    pdfs.put("final", service.generatePdf(eval.getId()));
    pdfs.put("ejecutivo", service.generateExecutivePdf(eval.getId()));
    when(planRepo.findByEvaluationIdOrderByCreatedAtDesc(eval.getId())).thenReturn(exportPlans());
    pdfs.put("plan-de-mejora", service.generateImprovementPlanPdf(eval.getId()));
    return pdfs;
  }

  private static String raw(byte[] pdf) {
    return new String(pdf, java.nio.charset.StandardCharsets.ISO_8859_1);
  }

  @Test
  void allReportPdfsDeclareThemselvesPdfA1b() {
    allReportPdfs()
        .forEach(
            (name, pdf) -> {
              String text = raw(pdf);
              assertTrue(text.startsWith("%PDF-1.4"), name + ": versión PDF 1.4");
              assertTrue(text.contains("<pdfaid:part>1</pdfaid:part>"), name + ": pdfaid:part");
              assertTrue(
                  text.contains("<pdfaid:conformance>B</pdfaid:conformance>"),
                  name + ": pdfaid:conformance");
              assertTrue(text.contains("/Metadata"), name + ": referencia a /Metadata");
            });
  }

  @Test
  void allReportPdfsEmbedEveryFontAndUseNoStandardOnes() {
    allReportPdfs()
        .forEach(
            (name, pdf) -> {
              String text = raw(pdf);
              int fonts = text.split("/Type ?/Font(?![A-Za-z])", -1).length - 1;
              assertTrue(text.contains("/FontFile2"), name + ": fuente TrueType embebida");
              assertFalse(text.contains("/BaseFont /Helvetica"), name + ": Helvetica sin embeber");
              assertFalse(text.contains("/BaseFont/Helvetica"), name + ": Helvetica sin embeber");
              assertTrue(fonts > 0, name + ": tiene fuentes");
              // Cada descriptor de fuente apunta a un archivo de fuente embebido.
              int descriptors = text.split("/Type ?/FontDescriptor", -1).length - 1;
              int files = text.split("/FontFile2", -1).length - 1;
              assertEquals(descriptors, files, name + ": un FontFile2 por FontDescriptor");
            });
  }

  @Test
  void allReportPdfsHaveAnOutputIntentAndNoTransparency() {
    allReportPdfs()
        .forEach(
            (name, pdf) -> {
              String text = raw(pdf);
              assertTrue(text.contains("/OutputIntents"), name + ": OutputIntents");
              assertTrue(text.contains("/GTS_PDFA1"), name + ": intención GTS_PDFA1");
              assertTrue(text.contains("/DestOutputProfile"), name + ": perfil ICC");
              assertFalse(text.contains("/SMask"), name + ": sin máscaras suaves");
              assertFalse(text.matches("(?s).*/ca +[0-9.]+.*"), name + ": sin opacidad /ca");
              assertFalse(text.matches("(?s).*/CA +[0-9.]+.*"), name + ": sin opacidad /CA");
              assertFalse(text.contains("/Encrypt"), name + ": sin cifrado");
              assertFalse(text.contains("/JavaScript"), name + ": sin JavaScript");
            });
  }

  @Test
  void theInfoDictionaryAndTheXmpAgreeOnTheTitle() {
    byte[] pdf = allReportPdfs().get("final");
    String text = raw(pdf);
    // El diccionario Info lleva el título en UTF-16 (BOM); el XMP en texto plano. Basta con el
    // fragmento ASCII del nombre de la evaluación en el XMP y la presencia de /Title.
    assertTrue(text.contains("/Title"));
    assertTrue(text.contains("Evaluacion 2026</rdf:li>"));
  }

  /**
   * Validación con veraPDF si está disponible: define {@code VERAPDF_CLI} con el ejecutable (por
   * ejemplo {@code verapdf}). Se omite si no está definido (ver docs/arquitectura/Codigo.md para
   * correrlo con Docker).
   */
  @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(
      named = "VERAPDF_CLI",
      matches = ".+")
  @Test
  void veraPdfValidatesEveryReportPdfAsPdfA1b() throws Exception {
    for (var entry : allReportPdfs().entrySet()) {
      java.nio.file.Path file =
          java.nio.file.Files.createTempFile("pdfa-" + entry.getKey(), ".pdf");
      try {
        java.nio.file.Files.write(file, entry.getValue());
        Process process =
            new ProcessBuilder(
                    System.getenv("VERAPDF_CLI"),
                    "--flavour",
                    "1b",
                    "--format",
                    "text",
                    file.toString())
                .redirectErrorStream(true)
                .start();
        String output = new String(process.getInputStream().readAllBytes());
        assertEquals(0, process.waitFor(), entry.getKey() + ": " + output);
        assertTrue(output.startsWith("PASS"), entry.getKey() + ": " + output);
      } finally {
        java.nio.file.Files.deleteIfExists(file);
      }
    }
  }

  /**
   * Vuelca los PDF de reportes a un directorio para validarlos con veraPDF (ver
   * docs/arquitectura/Codigo.md). Solo corre con {@code -Dpdfa.dumpDir=<directorio>}; en el CI
   * normal se omite.
   */
  @org.junit.jupiter.api.condition.EnabledIfSystemProperty(named = "pdfa.dumpDir", matches = ".+")
  @Test
  void dumpPdfsForVeraPdfValidation() throws Exception {
    java.nio.file.Path dir = java.nio.file.Path.of(System.getProperty("pdfa.dumpDir"));
    java.nio.file.Files.createDirectories(dir);
    eval.setStatus(Evaluation.Status.IN_AUDIT);
    withExecutiveData(
        functionResults(6, 5),
        List.of(
            plan(
                "Definir la política de respaldo",
                ImprovementPlan.Priority.HIGH,
                java.time.LocalDate.of(2026, 12, 15),
                ImprovementPlan.PlanStatus.PENDING,
                1)));
    when(obsRepo.findByEvaluationIdOrderByCreatedAtDesc(eval.getId()))
        .thenReturn(
            List.of(
                AuditObservation.builder()
                    .type(AuditObservation.ObservationType.OBSERVATION)
                    .description("Falta política documentada — ñandú")
                    .status(AuditObservation.ObservationStatus.OPEN)
                    .createdAt(OffsetDateTime.now())
                    .build()));
    when(evidenceRepo.findByEvaluationIdOrderByUploadedAtDesc(eval.getId())).thenReturn(List.of());

    java.nio.file.Files.write(
        dir.resolve("preliminar.pdf"), service.generatePreliminaryPdf(eval.getId()));
    eval.setStatus(Evaluation.Status.APPROVED);
    java.nio.file.Files.write(dir.resolve("final.pdf"), service.generatePdf(eval.getId()));
    java.nio.file.Files.write(
        dir.resolve("ejecutivo.pdf"), service.generateExecutivePdf(eval.getId()));
    when(planRepo.findByEvaluationIdOrderByCreatedAtDesc(eval.getId())).thenReturn(exportPlans());
    java.nio.file.Files.write(
        dir.resolve("plan-de-mejora.pdf"), service.generateImprovementPlanPdf(eval.getId()));
  }

  // ---- Madurez por categoría (reporte completo) ----

  private CatalogSubcategory catalogSub(
      String functionName, int functionOrder, String categoryCode, int categoryOrder) {
    CatalogFunction function =
        CatalogFunction.builder()
            .id(UUID.randomUUID())
            .name(functionName)
            .sortOrder(functionOrder)
            .build();
    CatalogCategory category =
        CatalogCategory.builder()
            .id(UUID.randomUUID())
            .function_(function)
            .code(categoryCode)
            .name("Cat " + categoryCode)
            .sortOrder(categoryOrder)
            .build();
    return CatalogSubcategory.builder()
        .id(UUID.randomUUID())
        .category(category)
        .code(categoryCode + "-01")
        .name("Sub " + categoryCode)
        .build();
  }

  private MaturityResult categoryResult(CatalogSubcategory sub, int level) {
    return MaturityResult.builder()
        .functionId(sub.getCategory().getFunction_().getId())
        .functionName(sub.getCategory().getFunction_().getName())
        .categoryId(sub.getCategory().getId())
        .categoryName(sub.getCategory().getName())
        .subcategoryId(sub.getId())
        .subcategoryName(sub.getName())
        .currentLevel(level)
        .targetLevel(4)
        .gap(Math.max(0, 4 - level))
        .build();
  }

  @Test
  void theCompleteReportShowsMaturityByCategoryBeforeTheSubcategoryDetail() throws Exception {
    var gvOc = catalogSub("Gobernar", 1, "GV.OC", 1);
    var gvRm = catalogSub("Gobernar", 1, "GV.RM", 2);
    var idAm = catalogSub("Identificar", 2, "ID.AM", 1);
    var prAa = catalogSub("Proteger", 3, "PR.AA", 1);
    when(subcategoryRepo.findAllById(any())).thenReturn(List.of(gvOc, gvRm, idAm, prAa));
    when(evalRepo.findById(eval.getId())).thenReturn(Optional.of(eval));
    when(matRepo.findByEvaluationId(eval.getId()))
        .thenReturn(
            List.of(
                categoryResult(gvOc, 2),
                categoryResult(gvOc, 3),
                categoryResult(gvRm, 1),
                categoryResult(idAm, 4),
                categoryResult(prAa, 0)));

    String text = allText(service.generatePdf(eval.getId()));

    int chart = text.indexOf("Madurez por Categoría");
    int detail = text.indexOf("Detalle de Resultados por Subcategoría");
    assertTrue(chart >= 0, "falta la sección");
    assertTrue(chart < detail, "va antes del detalle por subcategoría");
    for (String code : List.of("GV.OC", "GV.RM", "ID.AM", "PR.AA")) {
      assertTrue(text.contains(code), "falta la sigla " + code);
    }
    // GV.OC promedia (2 + 3) / 2 = 2.5 y se imprime en el eje y en la tabla.
    assertTrue(text.contains("GV.OC 2.5"), "etiqueta del eje");
    assertTrue(text.contains("Escala de 0 a 4"), "es un radar");
    // Como en la UI, el gráfico por categoría muestra solo el nivel actual.
    assertFalse(text.contains("Nivel objetivo"), "sin línea de objetivo");
  }

  @Test
  void categoriesFollowTheCatalogOrderNotTheOrderOfTheResults() throws Exception {
    var first = catalogSub("Gobernar", 1, "AA.01", 1);
    var second = catalogSub("Gobernar", 1, "BB.02", 2);
    var third = catalogSub("Identificar", 2, "CC.03", 1);
    when(subcategoryRepo.findAllById(any())).thenReturn(List.of(first, second, third));
    when(evalRepo.findById(eval.getId())).thenReturn(Optional.of(eval));
    when(matRepo.findByEvaluationId(eval.getId()))
        .thenReturn(
            List.of(categoryResult(third, 1), categoryResult(first, 2), categoryResult(second, 3)));

    String text = allText(service.generatePdf(eval.getId()));
    String table = text.substring(text.indexOf("Sigla"));

    assertTrue(table.indexOf("AA.01") < table.indexOf("BB.02"));
    assertTrue(table.indexOf("BB.02") < table.indexOf("CC.03"));
  }

  @Test
  void withFewerThanThreeCategoriesItShowsOnlyTheTable() throws Exception {
    var gvOc = catalogSub("Gobernar", 1, "GV.OC", 1);
    var gvRm = catalogSub("Gobernar", 1, "GV.RM", 2);
    when(subcategoryRepo.findAllById(any())).thenReturn(List.of(gvOc, gvRm));
    when(evalRepo.findById(eval.getId())).thenReturn(Optional.of(eval));
    when(matRepo.findByEvaluationId(eval.getId()))
        .thenReturn(List.of(categoryResult(gvOc, 2), categoryResult(gvRm, 3)));

    String text = allText(service.generatePdf(eval.getId()));

    assertTrue(text.contains("Madurez por Categoría"));
    assertTrue(text.contains("GV.OC") && text.contains("GV.RM"));
    assertFalse(text.contains("Escala de 0 a 4"), "sin radar");
  }

  @Test
  void categoriesNotFoundInTheCatalogAreLabelledByName() throws Exception {
    when(evalRepo.findById(eval.getId())).thenReturn(Optional.of(eval));
    when(matRepo.findByEvaluationId(eval.getId())).thenReturn(functionResults(4, 2));

    String text = allText(service.generatePdf(eval.getId()));

    assertTrue(text.contains("Madurez por Categoría"));
    assertTrue(text.contains("Categoria 0") && text.contains("Categoria 3"));
  }

  @Test
  void theCompleteReportWithoutResultsSaysThereIsNothingToChart() throws Exception {
    when(evalRepo.findById(eval.getId())).thenReturn(Optional.of(eval));
    when(matRepo.findByEvaluationId(eval.getId())).thenReturn(List.of());

    String text = allText(service.generatePdf(eval.getId()));

    assertTrue(text.contains("Madurez por Categoría"));
    assertTrue(text.contains("Sin resultados de madurez para graficar"));
  }

  @Test
  void theExecutiveReportDoesNotGetTheCategoryChart() throws Exception {
    withExecutiveData(functionResults(6, 3), List.of());

    assertFalse(allText(service.generateExecutivePdf(eval.getId())).contains("por Categoría"));
  }

  @Test
  void improvementPlanPdfIncludesTheBaselineComparison() throws Exception {
    java.time.LocalDate today = java.time.LocalDate.now();
    ImprovementPlan postponed =
        plan(
            "Revisar privilegios",
            ImprovementPlan.Priority.HIGH,
            today.plusDays(20),
            ImprovementPlan.PlanStatus.PENDING,
            1);
    postponed.setBaselineDueDate(today.minusDays(4));
    postponed.setBaselinePriority(ImprovementPlan.Priority.MEDIUM);
    postponed.setBaselineResponsible("Bruno");
    ImprovementPlan done =
        plan(
            "Capacitar al personal",
            ImprovementPlan.Priority.LOW,
            today.minusDays(2),
            ImprovementPlan.PlanStatus.COMPLETED,
            2);
    done.setBaselineDueDate(today.minusDays(2));
    done.setBaselinePriority(ImprovementPlan.Priority.LOW);
    done.setBaselineResponsible("Ana");
    done.setCompletedAt(OffsetDateTime.now().minusDays(3));
    when(evalRepo.findById(eval.getId())).thenReturn(Optional.of(eval));
    when(planRepo.findByEvaluationIdOrderByCreatedAtDesc(eval.getId()))
        .thenReturn(List.of(postponed, done));

    String text = allText(service.generateImprovementPlanPdf(eval.getId())).replaceAll("\\s+", " ");

    assertTrue(text.contains("Comparativa con la línea base"));
    assertTrue(text.contains("AVANCE PLANIFICADO"));
    assertTrue(text.contains("100 %"));
    assertTrue(text.contains("50 %"));
    assertTrue(text.contains("-50 pts"));
    assertTrue(text.contains("+24 días"));
    assertTrue(text.contains("Atrasada (4 días)"));
    assertTrue(text.contains("En plazo"));
    assertTrue(text.contains("Alta (antes: Media)"));
    assertTrue(text.contains("Ana (antes: Bruno)"));
    assertTrue(text.contains("Cumplimiento contra la fecha original"));
    assertTrue(text.contains("Corrimiento de la fecha límite (días)"));
  }

  // ---- Objetivo y brecha según el perfil ----

  /**
   * Tres subcategorías guardadas con el objetivo del marco (4). El perfil pide el nivel 1 de las
   * dos primeras («Respaldos», sin cumplir; «Accesos», cumplida) y nada de «Bitácoras».
   */
  private void withProfileData() {
    CatalogCategory category =
        CatalogCategory.builder()
            .id(UUID.randomUUID())
            .code("PR.DS")
            .name("Datos")
            .function_(CatalogFunction.builder().id(UUID.randomUUID()).name("Proteger").build())
            .build();
    List<CatalogControl> controls = new java.util.ArrayList<>();
    List<MaturityResult> results = new java.util.ArrayList<>();
    java.util.Set<CatalogControl> inProfile = new java.util.HashSet<>();
    for (String name : List.of("Respaldos", "Accesos", "Bitácoras")) {
      CatalogSubcategory sub =
          CatalogSubcategory.builder().id(UUID.randomUUID()).name(name).category(category).build();
      CatalogControl low = catalogControl(sub, 1);
      controls.add(low);
      controls.add(catalogControl(sub, 4));
      if (!"Bitácoras".equals(name)) {
        inProfile.add(low);
      }
      int current = "Accesos".equals(name) ? 1 : 0;
      results.add(
          MaturityResult.builder()
              .functionId(category.getFunction_().getId())
              .functionName("Proteger")
              .categoryId(category.getId())
              .categoryName("Datos")
              .subcategoryId(sub.getId())
              .subcategoryName(name)
              .currentLevel(current)
              .targetLevel(4)
              .gap(4 - current)
              .build());
    }
    eval.setCommunityProfile(
        uy.edu.prisma.domain.entity.CommunityProfile.builder()
            .id(UUID.randomUUID())
            .name("Mínimo")
            .controls(inProfile)
            .build());
    when(controlRepo.findByVersionOrdered("5.0")).thenReturn(controls);
    when(evalRepo.findById(eval.getId())).thenReturn(Optional.of(eval));
    when(matRepo.findByEvaluationId(eval.getId())).thenReturn(results);
  }

  private static CatalogControl catalogControl(CatalogSubcategory sub, int level) {
    return CatalogControl.builder()
        .id(UUID.randomUUID())
        .targetLevel(level)
        .subcategories(java.util.Set.of(sub))
        .build();
  }

  @Test
  void theExcelUsesTheProfileTargetAndMarksWhatTheProfileDoesNotRequire() throws Exception {
    withProfileData();

    try (var wb =
        new org.apache.poi.xssf.usermodel.XSSFWorkbook(
            new java.io.ByteArrayInputStream(service.generateExcel(eval.getId())))) {
      var detail = wb.getSheet("Detalle de Madurez");
      // Respaldos: objetivo 1, brecha 1.
      assertEquals(1, detail.getRow(1).getCell(4).getNumericCellValue());
      assertEquals(1, detail.getRow(1).getCell(5).getNumericCellValue());
      // Accesos: objetivo 1, ya alcanzado.
      assertEquals(0, detail.getRow(2).getCell(5).getNumericCellValue());
      // Bitácoras: el perfil no la pide.
      assertEquals("No exigido", detail.getRow(3).getCell(4).getStringCellValue());
      assertEquals("—", detail.getRow(3).getCell(5).getStringCellValue());

      // La brecha promedio es sobre las dos exigidas: (1 + 0) / 2.
      var summary = wb.getSheet("Resumen");
      assertEquals(String.format("%.1f niveles", 0.5), summaryValue(summary, "Brecha Promedio"));
      assertEquals("1 de 1", summaryValue(summary, "Funciones con Brecha"));
      assertEquals("Mínimo", summaryValue(summary, "Objetivo según perfil"));
      assertEquals("1", summaryValue(summary, "Subcategorías no exigidas"));
    }
  }

  private static String summaryValue(org.apache.poi.ss.usermodel.Sheet sheet, String label) {
    for (org.apache.poi.ss.usermodel.Row row : sheet) {
      if (row.getCell(0) != null && label.equals(row.getCell(0).getStringCellValue())) {
        return row.getCell(1).getStringCellValue();
      }
    }
    return null;
  }

  @Test
  void theFinalAndExecutivePdfsExplainTheProfileTarget() throws Exception {
    withProfileData();

    String finalText = allText(service.generatePdf(eval.getId())).replaceAll("\\s+", " ");
    String executive = allText(service.generateExecutivePdf(eval.getId())).replaceAll("\\s+", " ");

    assertTrue(finalText.contains("No exigido"), finalText);
    for (String text : List.of(finalText, executive)) {
      assertTrue(text.contains("Objetivo según el perfil «Mínimo»"), text);
      assertTrue(text.contains("1 subcategoría no exigida queda fuera"), text);
      assertTrue(text.contains(String.format("%.1f niveles", 0.5)), text);
    }
    String topGaps = executive.substring(executive.indexOf("Principales Brechas"));
    assertTrue(topGaps.contains("Respaldos"), topGaps);
    assertFalse(topGaps.contains("Bitácoras"), topGaps);
  }

  @Test
  void aSubcategoryTheProfileDoesNotRequireIsNeverMissingEvidence() throws Exception {
    withProfileData();
    eval.setStatus(Evaluation.Status.IN_AUDIT);

    try (var wb =
        new org.apache.poi.xssf.usermodel.XSSFWorkbook(
            new java.io.ByteArrayInputStream(service.generatePreliminaryExcel(eval.getId())))) {
      var sheet = wb.getSheet("Evidencias Faltantes");
      assertEquals(1, sheet.getLastRowNum());
      assertEquals("Proteger › Respaldos", sheet.getRow(1).getCell(0).getStringCellValue());
    }
  }

  /**
   * Cuatro subcategorías en tres funciones. «Proteger» tiene dos, una con brecha; «Detectar», una
   * cumplida; «Recuperar», una que el perfil no pide (salvo sin perfil, donde tiene brecha).
   */
  private void withThreeFunctions(boolean withProfile) {
    List<CatalogControl> controls = new java.util.ArrayList<>();
    List<MaturityResult> results = new java.util.ArrayList<>();
    java.util.Set<CatalogControl> inProfile = new java.util.HashSet<>();
    java.util.Map<String, CatalogCategory> categories = new java.util.HashMap<>();
    for (String[] row :
        new String[][] {
          {"Proteger", "Respaldos", "0"},
          {"Proteger", "Accesos", "1"},
          {"Detectar", "Monitoreo", "1"},
          {"Recuperar", "Restauración", "0"}
        }) {
      CatalogCategory category =
          categories.computeIfAbsent(
              row[0],
              name ->
                  CatalogCategory.builder()
                      .id(UUID.randomUUID())
                      .code(name)
                      .name(name)
                      .function_(CatalogFunction.builder().id(UUID.randomUUID()).name(name).build())
                      .build());
      CatalogSubcategory sub =
          CatalogSubcategory.builder()
              .id(UUID.randomUUID())
              .name(row[1])
              .category(category)
              .build();
      CatalogControl control = catalogControl(sub, 1);
      controls.add(control);
      if (!"Recuperar".equals(row[0])) {
        inProfile.add(control);
      }
      int current = Integer.parseInt(row[2]);
      results.add(
          MaturityResult.builder()
              .functionId(category.getFunction_().getId())
              .functionName(row[0])
              .categoryId(category.getId())
              .categoryName(row[0])
              .subcategoryId(sub.getId())
              .subcategoryName(row[1])
              .currentLevel(current)
              .targetLevel(1)
              .gap(1 - current)
              .build());
    }
    eval.setCommunityProfile(
        withProfile
            ? uy.edu.prisma.domain.entity.CommunityProfile.builder()
                .id(UUID.randomUUID())
                .name("Mínimo")
                .controls(inProfile)
                .build()
            : null);
    when(controlRepo.findByVersionOrdered("5.0")).thenReturn(controls);
    when(evalRepo.findById(eval.getId())).thenReturn(Optional.of(eval));
    when(matRepo.findByEvaluationId(eval.getId())).thenReturn(results);
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.CsvSource({"true, 1 de 2", "false, 2 de 3"})
  void functionsWithGapAreCountedOverTheFunctionsThatRequireSomething(
      boolean withProfile, String expected) throws Exception {
    withThreeFunctions(withProfile);

    try (var wb =
        new org.apache.poi.xssf.usermodel.XSSFWorkbook(
            new java.io.ByteArrayInputStream(service.generateExcel(eval.getId())))) {
      assertEquals(expected, summaryValue(wb.getSheet("Resumen"), "Funciones con Brecha"));
    }
    for (byte[] pdf :
        List.of(service.generatePdf(eval.getId()), service.generateExecutivePdf(eval.getId()))) {
      String text = allText(pdf).replaceAll("\\s+", " ");
      assertTrue(text.contains("FUNCIONES CON BRECHA " + expected), text);
    }
    eval.setStatus(Evaluation.Status.IN_AUDIT);
    String preliminary =
        allText(service.generatePreliminaryPdf(eval.getId())).replaceAll("\\s+", " ");
    assertTrue(preliminary.contains("FUNCIONES CON BRECHA " + expected), preliminary);
  }
}
