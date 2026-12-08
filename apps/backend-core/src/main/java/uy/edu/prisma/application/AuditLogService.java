package uy.edu.prisma.application;

import java.text.Normalizer;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import uy.edu.prisma.domain.entity.AuditLog;
import uy.edu.prisma.domain.entity.CatalogVersion;
import uy.edu.prisma.domain.entity.Evaluation;
import uy.edu.prisma.domain.entity.Organization;
import uy.edu.prisma.domain.entity.User;
import uy.edu.prisma.domain.exception.ResourceNotFoundException;
import uy.edu.prisma.domain.repository.AuditLogRepository;
import uy.edu.prisma.domain.repository.CatalogVersionRepository;
import uy.edu.prisma.domain.repository.EvaluationRepository;
import uy.edu.prisma.domain.repository.OrganizationRepository;
import uy.edu.prisma.domain.repository.UserRepository;
import uy.edu.prisma.web.dto.Dto.AuditLogDto;
import uy.edu.prisma.web.dto.Dto.EvaluationAuditCycleEventDto;
import uy.edu.prisma.web.dto.Dto.PaginatedDto;

/** Registro de auditoría (append-only) de las acciones sensibles. */
@Service
@Transactional
public class AuditLogService {

  private final AuditLogRepository auditRepo;
  private final UserRepository userRepo;
  private final OrganizationRepository orgRepo;
  private final EvaluationRepository evaluationRepo;
  private final CatalogVersionRepository catalogVersionRepo;
  private final CurrentUserService currentUser;

  public AuditLogService(
      AuditLogRepository auditRepo,
      UserRepository userRepo,
      OrganizationRepository orgRepo,
      EvaluationRepository evaluationRepo,
      CatalogVersionRepository catalogVersionRepo,
      CurrentUserService currentUser) {
    this.auditRepo = auditRepo;
    this.userRepo = userRepo;
    this.orgRepo = orgRepo;
    this.evaluationRepo = evaluationRepo;
    this.catalogVersionRepo = catalogVersionRepo;
    this.currentUser = currentUser;
  }

  /**
   * Lista paginada de la bitácora. PRISMA_ADMIN ve las acciones de TODOS los tenants (sección
   * "administradores globales"); cualquier otro rol con acceso a este endpoint (hoy sólo
   * ORG_RESPONSIBLE, ver AuditLogController) sólo ve las de su propio tenant -- mismo criterio de
   * aislamiento multi-tenant que UserService.list. Sin tenant asignado (no debería pasar para
   * ORG_RESPONSIBLE, pero por las dudas) devuelve una página vacía en vez de fallar.
   */
  @Transactional(readOnly = true)
  public PaginatedDto<AuditLogDto> list(String search, String action, int page, int pageSize) {
    UUID tenantId = null;
    if (!currentUser.isPrismaAdmin()) {
      tenantId = currentUser.currentTenantId();
      if (tenantId == null) {
        return new PaginatedDto<>(List.of(), 0, page, pageSize);
      }
    }
    PageRequest pageable = PageRequest.of(page, pageSize, Sort.by("createdAt").descending());
    Page<AuditLog> result = searchLogs(tenantId, action, search, pageable);

    return new PaginatedDto<>(
        toDtos(result.getContent()), result.getTotalElements(), page, pageSize);
  }

  // PRI-368: etiquetas en español que la bitácora muestra en pantalla. Se repiten acá (están en
  // apps/frontend/src/utils/constants.ts: AUDIT_ACTION_LABELS y AUDIT_RESOURCE_TYPE_LABELS) para
  // que quien busque pueda escribir lo que ve («Inicio de Sesión», «Usuario») además del código
  // interno («LOGIN», «user»). Si se agrega una acción o un tipo nuevo, sumarlo en los dos lados.
  private static final Map<String, String> ACTION_LABELS =
      Map.ofEntries(
          Map.entry("CREATE", "Creación"),
          Map.entry("UPDATE", "Actualización"),
          Map.entry("DELETE", "Eliminación"),
          Map.entry("UPDATE_STATUS", "Cambio de Estado"),
          Map.entry("UPDATE_PROFILE", "Actualización de Perfil"),
          Map.entry("CHANGE_PASSWORD", "Cambio de Contraseña"),
          Map.entry("ACCEPT_AGREEMENT", "Aceptación de Términos"),
          Map.entry("LINK_KEYCLOAK_ACCOUNT", "Vinculación de Cuenta"),
          Map.entry("REACTIVATE", "Reactivación"),
          Map.entry("SAVE_RESPONSE", "Respuesta Guardada"),
          Map.entry("SAVE_PROGRESS", "Progreso Guardado"),
          Map.entry("EVIDENCE_LINKED", "Evidencia vinculada a control"),
          Map.entry("EVIDENCE_UNLINKED", "Vínculo de evidencia quitado"),
          Map.entry("ORG_COMMENT_ADDED", "Comentario del responsable agregado"),
          Map.entry("ORG_COMMENT_UPDATED", "Comentario del responsable editado"),
          Map.entry("ORG_COMMENT_DELETED", "Comentario del responsable eliminado"),
          Map.entry("LOGIN", "Inicio de Sesión"),
          Map.entry("LOGOUT", "Cierre de Sesión"),
          Map.entry("SESSION_TIMEOUT", "Sesión Cerrada por Inactividad"),
          Map.entry("LOGIN_FAILED", "Inicio de Sesión Fallido"));

  private static final Map<String, String> RESOURCE_TYPE_LABELS =
      Map.of(
          "user", "Usuario",
          "organization", "Organización",
          "evaluation", "Evaluación",
          "catalog_version", "Versión de Catálogo",
          "email-settings", "Configuración de Email",
          "platform-service", "Servicio de Infraestructura",
          "alert-settings", "Configuración de Alertas",
          "session-settings", "Configuración de Sesión");

  // Marcador que no coincide con ninguna acción ni tipo real: el IN de la consulta no admite una
  // lista vacía.
  private static final List<String> NO_MATCH = List.of("__sin_coincidencia__");

  /** Minúsculas y sin tildes: «Sesión» y «sesion» comparan igual (la consulta pliega lo mismo). */
  static String fold(String text) {
    return Normalizer.normalize(text, Normalizer.Form.NFD)
        .replaceAll("\\p{M}", "")
        .toLowerCase(Locale.ROOT);
  }

  private Page<AuditLog> searchLogs(
      UUID tenantId, String action, String search, PageRequest pageable) {
    String term = blankToNull(search == null ? null : search.trim());
    if (term == null) {
      return auditRepo.search(tenantId, blankToNull(action), null, NO_MATCH, NO_MATCH, pageable);
    }
    String folded = fold(term);
    return auditRepo.search(
        tenantId,
        blankToNull(action),
        "%" + folded + "%",
        codesWhoseLabelContains(ACTION_LABELS, folded),
        codesWhoseLabelContains(RESOURCE_TYPE_LABELS, folded),
        pageable);
  }

  private static List<String> codesWhoseLabelContains(Map<String, String> labels, String folded) {
    List<String> codes =
        labels.entrySet().stream()
            .filter(e -> fold(e.getValue()).contains(folded))
            .map(Map.Entry::getKey)
            .toList();
    return codes.isEmpty() ? NO_MATCH : codes;
  }

  // Tope de filas de un export CSV: evita cargar en memoria una bitácora de años sin paginar. Para
  // "auditorías externas" (RF-TRZ-05) 50.000 filas ya es un volumen enorme -- quien necesite más
  // puede acotar el filtro de búsqueda/acción.
  private static final int EXPORT_MAX_ROWS = 50_000;

  // Tope del texto de «Detalle» sumado en un export: cada celda puede llevar miles de caracteres.
  static final int EXPORT_MAX_DETAIL_CHARS = 20_000_000;

  private static final String DETAIL_OMITTED =
      "(detalle omitido porque la exportación es muy grande: acotá la búsqueda)";

  /**
   * RF-TRZ-05: exporta a CSV la bitácora que matchea el mismo filtro de búsqueda/acción que {@link
   * #list}, sin paginar (hasta {@link #EXPORT_MAX_ROWS}), para que un auditor pueda llevarse el set
   * de datos filtrado a una herramienta externa.
   */
  @Transactional(readOnly = true)
  public String exportCsv(String search, String action) {
    UUID tenantId = null;
    if (!currentUser.isPrismaAdmin()) {
      tenantId = currentUser.currentTenantId();
      if (tenantId == null) {
        return CSV_HEADER;
      }
    }
    PageRequest pageable = PageRequest.of(0, EXPORT_MAX_ROWS, Sort.by("createdAt").descending());
    Page<AuditLog> result = searchLogs(tenantId, action, search, pageable);

    StringBuilder csv = new StringBuilder(CSV_HEADER);
    long detailChars = 0;
    for (AuditLogDto dto : toDtos(result.getContent())) {
      String detail =
          "SAVE_PROGRESS".equals(dto.action()) ? SaveProgressCsvDetail.describe(dto.payload()) : "";
      detailChars += detail.length();
      if (!detail.isEmpty() && detailChars > EXPORT_MAX_DETAIL_CHARS) {
        detail = DETAIL_OMITTED;
      }
      csv.append(
          String.join(
              ",",
              csvField(dto.createdAt() != null ? dto.createdAt().toString() : ""),
              csvField(dto.userFullName() != null ? dto.userFullName() : ""),
              csvField(dto.userEmail() != null ? dto.userEmail() : ""),
              csvField(dto.tenantName() != null ? dto.tenantName() : ""),
              csvField(dto.action()),
              csvField(dto.resourceName() != null ? dto.resourceName() : dto.resource()),
              csvField(dto.ipAddress() != null ? dto.ipAddress() : ""),
              csvField(detail)));
      csv.append("\r\n");
    }
    return csv.toString();
  }

  // Empieza con BOM (como el CSV de la guía de controles) para que Excel lo lea como UTF-8 y no
  // rompa las tildes.
  private static final String CSV_HEADER =
      "\uFEFFFecha,Usuario,Email,Organización,Acción,Recurso,IP,Detalle\r\n";

  // RFC 4180: un campo que contenga coma, comilla o salto de linea va entre comillas, con las
  // comillas internas duplicadas. El resto de los campos de esta bitacora no necesitan quoting,
  // pero nombres/recursos arbitrarios si pueden traer una coma.
  // Un valor que empieza como fórmula (=, +, -, @, tabulador o retorno) lleva un apóstrofo para que
  // la planilla lo muestre como texto en vez de ejecutarlo. El «;» también se entrecomilla porque
  // es
  // el separador de las planillas configuradas en español.
  private static String csvField(String value) {
    String safe =
        !value.isEmpty() && "=+-@\t\r".indexOf(value.charAt(0)) >= 0 ? "'" + value : value;
    if (safe.contains(",")
        || safe.contains(";")
        || safe.contains("\"")
        || safe.contains("\n")
        || safe.contains("\r")) {
      return "\"" + safe.replace("\"", "\"\"") + "\"";
    }
    return safe;
  }

  private List<AuditLogDto> toDtos(List<AuditLog> content) {
    List<ResourceRef> resourceRefs =
        content.stream().map(log -> parseResource(log.getResource())).toList();

    // El actor (userId/tenantId) y el "resource" afectado (p.ej. "user:<id>") son cosas
    // DISTINTAS -- un PRISMA_ADMIN editando a otro usuario tiene su propio id como actor y el id
    // de ESE OTRO usuario como resource. Se unen ambos conjuntos para resolver los dos con una
    // sola consulta por tipo en vez de una por columna.
    Set<UUID> userIds =
        content.stream()
            .map(AuditLog::getUserId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
    resourceRefs.stream()
        .filter(r -> "user".equals(r.type()) && r.id() != null)
        .forEach(r -> userIds.add(r.id()));

    Set<UUID> orgIds =
        content.stream()
            .map(AuditLog::getTenantId)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
    resourceRefs.stream()
        .filter(r -> "organization".equals(r.type()) && r.id() != null)
        .forEach(r -> orgIds.add(r.id()));

    Set<UUID> evaluationIds =
        resourceRefs.stream()
            .filter(r -> "evaluation".equals(r.type()) && r.id() != null)
            .map(ResourceRef::id)
            .collect(Collectors.toSet());
    Set<UUID> catalogVersionIds =
        resourceRefs.stream()
            .filter(r -> "catalog_version".equals(r.type()) && r.id() != null)
            .map(ResourceRef::id)
            .collect(Collectors.toSet());

    Map<UUID, User> usersById =
        userIds.isEmpty()
            ? Map.of()
            : userRepo.findAllById(userIds).stream().collect(Collectors.toMap(User::getId, u -> u));
    Map<UUID, Organization> orgsById =
        orgIds.isEmpty()
            ? Map.of()
            : orgRepo.findAllById(orgIds).stream()
                .collect(Collectors.toMap(Organization::getId, o -> o));
    Map<UUID, Evaluation> evaluationsById =
        evaluationIds.isEmpty()
            ? Map.of()
            : evaluationRepo.findAllById(evaluationIds).stream()
                .collect(Collectors.toMap(Evaluation::getId, e -> e));
    Map<UUID, CatalogVersion> catalogVersionsById =
        catalogVersionIds.isEmpty()
            ? Map.of()
            : catalogVersionRepo.findAllById(catalogVersionIds).stream()
                .collect(Collectors.toMap(CatalogVersion::getId, cv -> cv));

    List<AuditLogDto> dtos = new ArrayList<>(content.size());
    for (int i = 0; i < content.size(); i++) {
      dtos.add(
          toDto(
              content.get(i),
              resourceRefs.get(i),
              usersById,
              orgsById,
              evaluationsById,
              catalogVersionsById));
    }
    return dtos;
  }

  // Tolera espacios alrededor de «:»: el payload es JSONB y Postgres lo devuelve normalizado como
  // {"status": "X"} (con espacio), no como se guardó. Sin esto el estado quedaba null y el reporte
  // técnico, el aviso de reapertura y el historial de ciclos mostraban «UPDATE_STATUS».
  private static final Pattern STATUS_PAYLOAD_PATTERN =
      Pattern.compile("\"status\"\\s*:\\s*\"(\\w+)\"");

  /**
   * RF-AUD-10: historial completo de ciclos de auditoría de UNA evaluación puntual -- todas sus
   * transiciones de estado (y el "CERTIFY" si llegó a aprobarse), en orden cronológico, agrupadas
   * por ciclo (cada reenvío a auditoría tras una devolución cuenta como un ciclo nuevo). A
   * diferencia de {@link #list}, que es la bitácora global (solo PRISMA_ADMIN/ORG_RESPONSIBLE),
   * esto lo puede consultar cualquiera con acceso a la organización de la evaluación -- en
   * particular el AUDITOR, que es quien más necesita reconstruir cuántas idas y vueltas tuvo esta
   * auditoría puntual (antes no tenía forma de verlo: AuditLogController exige esos dos roles).
   */
  @Transactional(readOnly = true)
  public List<EvaluationAuditCycleEventDto> getEvaluationAuditTrail(UUID evaluationId) {
    Evaluation eval =
        evaluationRepo
            .findById(evaluationId)
            .orElseThrow(() -> new ResourceNotFoundException("Evaluación", evaluationId));
    currentUser.assertOrganizationAccess(eval.getOrganization().getId());

    List<AuditLog> logs =
        auditRepo.findByResourceAndActionInOrderByCreatedAtAsc(
            "evaluation:" + evaluationId, List.of("UPDATE_STATUS", "CERTIFY"));
    Set<UUID> userIds =
        logs.stream().map(AuditLog::getUserId).filter(Objects::nonNull).collect(Collectors.toSet());
    Map<UUID, User> usersById =
        userIds.isEmpty()
            ? Map.of()
            : userRepo.findAllById(userIds).stream().collect(Collectors.toMap(User::getId, u -> u));

    List<EvaluationAuditCycleEventDto> result = new ArrayList<>(logs.size());
    int cycle = 0;
    for (AuditLog log : logs) {
      String status =
          "UPDATE_STATUS".equals(log.getAction()) ? extractStatus(log.getPayload()) : null;
      if ("READY_FOR_AUDIT".equals(status)) {
        cycle++;
      }
      User actor = log.getUserId() != null ? usersById.get(log.getUserId()) : null;
      result.add(
          new EvaluationAuditCycleEventDto(
              log.getId(),
              log.getAction(),
              status,
              log.getUserId(),
              actor != null ? (actor.getFirstName() + " " + actor.getLastName()).trim() : null,
              log.getCreatedAt(),
              cycle));
    }
    return result;
  }

  // El payload de UPDATE_STATUS siempre es exactamente {"status":"X"} (ver
  // EvaluationService.updateStatus) -- no amerita traer una dependencia de parseo JSON para esto.
  private static String extractStatus(String payload) {
    if (payload == null) return null;
    Matcher m = STATUS_PAYLOAD_PATTERN.matcher(payload);
    return m.find() ? m.group(1) : null;
  }

  private AuditLogDto toDto(
      AuditLog log,
      ResourceRef resourceRef,
      Map<UUID, User> usersById,
      Map<UUID, Organization> orgsById,
      Map<UUID, Evaluation> evaluationsById,
      Map<UUID, CatalogVersion> catalogVersionsById) {
    User user = log.getUserId() != null ? usersById.get(log.getUserId()) : null;
    Organization tenant = log.getTenantId() != null ? orgsById.get(log.getTenantId()) : null;
    return new AuditLogDto(
        log.getId(),
        log.getUserId(),
        user != null ? user.getEmail() : null,
        user != null ? user.getFirstName() + " " + user.getLastName() : null,
        log.getTenantId(),
        tenant != null ? tenant.getName() : null,
        log.getAction(),
        log.getResource(),
        resolveResourceName(resourceRef, usersById, orgsById, evaluationsById, catalogVersionsById),
        log.getPayload(),
        log.getIpAddress(),
        log.getUserAgent(),
        log.getCreatedAt());
  }

  // "resource" es siempre "tipo:id" (p.ej. "user:38dab301-...") salvo los singleton sin id propio
  // (p.ej. "email-settings") -- ver los usos de record() en UserService/OrganizationService/etc.
  // Antes el frontend sólo traducía el TIPO y mostraba el id crudo acortado ("Usuario #38dab301"),
  // que seguía sin decir nada útil sobre a quién/qué afectó la acción -- esto resuelve el nombre
  // real de la entidad para que la columna "Recurso" diga, por ejemplo, "Usuario: Jane Doe".
  private record ResourceRef(String type, UUID id) {}

  private static ResourceRef parseResource(String resource) {
    if (resource == null) return new ResourceRef(null, null);
    int idx = resource.indexOf(':');
    if (idx == -1) return new ResourceRef(resource, null);
    try {
      return new ResourceRef(
          resource.substring(0, idx), UUID.fromString(resource.substring(idx + 1)));
    } catch (IllegalArgumentException e) {
      // Id malformado (no debería pasar, los que graba record() siempre son UUID.toString()) --
      // se sigue mostrando el tipo, simplemente sin nombre resuelto.
      return new ResourceRef(resource.substring(0, idx), null);
    }
  }

  // null = tipo no resuelto acá (p.ej. "email-settings", que no tiene entidad propia) o la
  // entidad referenciada ya no existe (fue borrada después de quedar registrada en la bitácora,
  // que es append-only y no se toca) -- el frontend cae al id acortado en ese caso.
  private String resolveResourceName(
      ResourceRef ref,
      Map<UUID, User> usersById,
      Map<UUID, Organization> orgsById,
      Map<UUID, Evaluation> evaluationsById,
      Map<UUID, CatalogVersion> catalogVersionsById) {
    if (ref.id() == null || ref.type() == null) return null;
    return switch (ref.type()) {
      case "user" -> {
        User u = usersById.get(ref.id());
        yield u != null ? (u.getFirstName() + " " + u.getLastName()).trim() : null;
      }
      case "organization" -> {
        Organization o = orgsById.get(ref.id());
        yield o != null ? o.getName() : null;
      }
      case "evaluation" -> {
        Evaluation e = evaluationsById.get(ref.id());
        yield e != null ? e.getName() : null;
      }
      case "catalog_version" -> {
        CatalogVersion cv = catalogVersionsById.get(ref.id());
        yield cv != null ? cv.getLabel() : null;
      }
      default -> null;
    };
  }

  private static String blankToNull(String s) {
    return s == null || s.isBlank() ? null : s;
  }

  /**
   * Registra un intento de login FALLIDO -- llamada por LoginFailureAuditSyncService, nunca desde
   * un request HTTP interactivo (Keycloak maneja el login en sí, backend-core nunca ve ese POST;
   * esto sólo refleja en la bitácora propia lo que Keycloak ya audita internamente). Por eso, a
   * diferencia de {@link #record}, recibe el IP y el momento explícitos (los del evento de
   * Keycloak) en vez de leerlos del request actual -- no hay ningún request actual, esto corre en
   * un hilo del scheduler.
   *
   * <p>{@code resource} es directamente el email/username intentado, SIN el prefijo "tipo:" que usa
   * el resto de las acciones: si no matchea ningún tipo conocido, AuditLogController lo deja pasar
   * tal cual (ver AuditLogService.list -> parseResource), y el frontend termina mostrando el email
   * intentado tal cual en la columna "Recurso Afectado" -- que es exactamente el dato útil acá. Si
   * el email SÍ pertenece a un usuario real de PRISMA, además se lo linkea como actor/tenant: así
   * un ORG_RESPONSIBLE ve los intentos fallidos contra SUS propios usuarios (mismo aislamiento
   * multi-tenant que el resto de list()), no sólo PRISMA_ADMIN.
   */
  public void recordLoginFailure(String attemptedUsername, String ip, OffsetDateTime occurredAt) {
    User user =
        attemptedUsername == null ? null : userRepo.findByEmail(attemptedUsername).orElse(null);
    UUID tenantId = user != null ? user.singleOrganizationId() : null;
    AuditLog log =
        AuditLog.builder()
            .userId(user != null ? user.getId() : null)
            .tenantId(tenantId)
            .action("LOGIN_FAILED")
            .resource(attemptedUsername != null ? attemptedUsername : "desconocido")
            .ipAddress(ip)
            .createdAt(occurredAt != null ? occurredAt : OffsetDateTime.now())
            .build();
    auditRepo.save(log);
  }

  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public void recordIndependently(String action, String resource, String payloadJson) {
    record(action, resource, payloadJson);
  }

  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public void recordSystemEvent(
      String action, String resource, String payloadJson, UUID userId, UUID tenantId) {
    AuditLog log =
        AuditLog.builder()
            .userId(userId)
            .tenantId(tenantId)
            .action(action)
            .resource(resource)
            .payload(payloadJson)
            .build();
    auditRepo.save(log);
  }

  public void record(String action, String resource, String payloadJson) {
    User user = currentUser.currentUser().orElse(null);
    UUID tenantId = user != null ? user.singleOrganizationId() : null;
    AuditLog log =
        AuditLog.builder()
            .userId(user != null ? user.getId() : null)
            .tenantId(tenantId)
            .action(action)
            .resource(resource)
            .payload(payloadJson)
            .ipAddress(currentIp())
            .userAgent(currentUserAgent())
            .build();
    auditRepo.save(log);
  }

  // getRemoteAddr(), NO leer "X-Forwarded-For" a mano: "server.forward-headers-strategy: framework"
  // (application.yml) ya hace que Spring reescriba getRemoteAddr() a partir de ese header --
  // leerlo de nuevo acá era redundante y, peor, confiaba en el valor tal cual venía. nginx (único
  // proxy real frente a este servicio, ver infra/nginx/conf.d/prisma.conf y
  // apps/frontend/nginx.conf) SIEMPRE fija ese header con el IP que él mismo observó
  // ($remote_addr, no $proxy_add_x_forwarded_for) en vez de agregarle valor a lo que traiga el
  // cliente -- de lo contrario un cliente que manda su propio "X-Forwarded-For: 1.2.3.4" quedaba
  // registrado en la bitácora como si ese fuera el IP real (spoofing).
  private String currentIp() {
    var attrs = RequestContextHolder.getRequestAttributes();
    if (attrs instanceof ServletRequestAttributes servlet) {
      return servlet.getRequest().getRemoteAddr();
    }
    return null;
  }

  private String currentUserAgent() {
    var attrs = RequestContextHolder.getRequestAttributes();
    if (attrs instanceof ServletRequestAttributes servlet) {
      return servlet.getRequest().getHeader("User-Agent");
    }
    return null;
  }
}
