export type UserRole =
  'PRISMA_ADMIN' | 'ORG_RESPONSIBLE' | 'INTERNAL_EVALUATOR' | 'AUDITOR' | 'VIEWER';

export interface User {
  id: string;
  email: string;
  firstName: string;
  lastName: string;
  roles: UserRole[];
  /** Organizaciones a las que accede el usuario (membresía M:N). ORG_RESPONSIBLE y VIEWER tienen
   * exactamente una, AUDITOR al menos una, INTERNAL_EVALUATOR una o varias; sin ninguna, un
   * evaluador es "general" (accede a todas) y un PRISMA_ADMIN es global. */
  organizationIds: string[];
  /** Nombres de esas organizaciones, ordenados. */
  organizationNames: string[];
  enabled: boolean;
  createdAt: string;
  /** false = todavía no tiene cuenta en Keycloak y por lo tanto no puede iniciar sesión. */
  canLogin: boolean;
  /** RF-USR-05 (PRI-240): última invitación por correo enviada; null si se dio de alta con
   * contraseña temporal. */
  invitedAt?: string | null;
  /** Primer ingreso del invitado. Con invitedAt y sin esto, la invitación está pendiente. */
  invitationAcceptedAt?: string | null;
  /** RF-AUTH-08: estado real de la cuenta en Keycloak. true = bloqueada ahora por demasiados
   * intentos fallidos; false = no lo está; null/ausente = no se sabe (sin cuenta o Keycloak no
   * respondió) y la pantalla no muestra nada. */
  locked?: boolean | null;
  /** Hasta cuándo dura el bloqueo (solo si `locked`). */
  lockedUntil?: string | null;
  /** Cuenta semilla del sistema: no se deshabilita ni se elimina, y solo ella edita sus datos. */
  systemAccount?: boolean;
  /** La cuenta de quien consulta (lo resuelve el backend: `id` no es el `sub` de Keycloak). */
  ownAccount?: boolean;
}

/** Alta por invitación: el rol es siempre Evaluador interno y lo fija el backend. */
export interface InviteUserPayload {
  email: string;
  firstName: string;
  lastName: string;
  /** Solo lo elige PRISMA_ADMIN; para un responsable el backend usa su propia organización. */
  organizationId?: string;
}

export interface Organization {
  id: string;
  name: string;
  /** Identificador de la organización (RUT u otro) -- opcional: no toda organización lo tiene
   * cargado al momento del alta. Si `identifierIsRut`, el servidor lo validó y lo guardó
   * normalizado (`AA-BBBBBB-001-D`). */
  identifier?: string | null;
  identifierIsRut: boolean;
  sector: string;
  size: string;
  responsibleId?: string;
  /** Nombre (o email) del responsable; null si no tiene (PRI-367, lo muestra Reportes). */
  responsibleName?: string | null;
  enabled: boolean;
  /** Modo investigación de la IA (C8): mientras está encendido se guardan las trazas. */
  researchMode?: boolean;
  createdAt: string;
}

/** Respuesta de reactivar una organización: `disabledUsers` = usuarios suyos que siguen
 * deshabilitados (la reactivación no los rehabilita, el admin lo hace desde Usuarios). */
export interface OrganizationReactivation {
  organization: Organization;
  disabledUsers: number;
}

/** Bitácora de acciones del sistema (append-only). Distinta de AuditObservation (hallazgos de
 * una evaluación MCU) -- ver el comentario en AuditLogDto del backend. */
export interface AuditLog {
  id: string;
  userId?: string | null;
  /** null = el usuario que hizo la acción ya no existe, o la acción no tuvo uno detrás. */
  userEmail?: string | null;
  userFullName?: string | null;
  tenantId?: string | null;
  /** null = la organización ya no existe, o la acción no tiene tenant (p.ej. un PRISMA_ADMIN
   * operando sobre algo global). */
  tenantName?: string | null;
  action: string;
  /** "tipo:id" crudo (p.ej. "user:38dab301-..."), tal cual lo graba el backend. */
  resource: string;
  /** Nombre real de la entidad afectada (p.ej. "Jane Doe" para un "user:<id>") -- null si el
   * tipo no tiene entidad propia (p.ej. "email-settings") o si ya no existe. */
  resourceName?: string | null;
  payload?: string | null;
  ipAddress?: string | null;
  userAgent?: string | null;
  createdAt: string;
}

// RF-AUD-10: historial de ciclos de auditoría de UNA evaluación puntual (envíos y devoluciones),
// a diferencia de AuditLog (bitácora global, solo para PRISMA_ADMIN/ORG_RESPONSIBLE) -- este lo
// puede consultar cualquiera con acceso a la organización de la evaluación, en particular AUDITOR.
export interface EvaluationAuditCycleEvent {
  id: string;
  action: string;
  /** Estado al que pasó la evaluación en este evento; null para eventos que no son de cambio de
   * estado (p.ej. "CERTIFY"). */
  status: string | null;
  performedBy?: string | null;
  performedByName?: string | null;
  occurredAt: string;
  /** 0 = autoevaluación inicial, antes del primer envío a auditoría. Se incrementa cada vez que
   * la evaluación vuelve a READY_FOR_AUDIT -- un reenvío tras ser devuelta es un ciclo nuevo. */
  cycleNumber: number;
}

/** Nivel dentro de un Requisito del catálogo real MCU 5.0 (1 = más básico, 4 = más avanzado).
 * La madurez de una Subcategoría se alcanza de forma acumulativa: nivel N cuando TODOS sus
 * controles de nivel <= N están marcados como cumplidos (ver EvaluationService en el backend). */
export type MaturityLevel = 1 | 2 | 3 | 4;

export interface MaturityCatalog {
  id: string;
  version: string;
  functions: MaturityFunction[];
}

export interface MaturityFunction {
  id: string;
  /** Sigla del catálogo (p. ej. "GV"). El backend la manda en GET /catalog/{version}. */
  code?: string;
  name: string;
  description: string;
  categories: MaturityCategory[];
}

export interface MaturityCategory {
  id: string;
  /** Sigla del catálogo (p. ej. "GV.OC"). */
  code?: string;
  name: string;
  description: string;
  subcategories: MaturitySubcategory[];
}

export interface MaturitySubcategory {
  id: string;
  /** Sigla del catálogo (p. ej. "GV.OC-01"). */
  code?: string;
  name: string;
  description: string;
  requirements: MaturityRequirement[];
}

export interface MaturityRequirement {
  id: string;
  code: string;
  description: string;
  controls: MaturityControl[];
}

export interface ControlGuide {
  interpretation: string;
  example: string;
  evidence: string;
}

export interface MaturityControl {
  id: string;
  code: string;
  description: string;
  targetLevel: MaturityLevel;
  guide?: ControlGuide;
}

export interface ControlGuideItem {
  id: string;
  code: string;
  description: string;
  targetLevel: MaturityLevel;
  requirementCode: string;
  interpretation: string | null;
  example: string | null;
  evidence: string | null;
}

export interface ControlGuideImportResult {
  parsed: number;
  updated: number;
  notInCatalog: string[];
  incomplete: string[];
  catalogWithoutGuide: number;
}

/** Vista plana de un control del catálogo (GET /catalog/{version}/controls). La usa el selector
 * de controles de los perfiles comunitarios: agrupa por `domain` (prefijo del código del
 * requisito, p.ej. "AD" en "AD.2-1"). Un control aparece una sola vez. */
export interface CatalogControlFlat {
  id: string;
  code: string;
  description: string;
  targetLevel: MaturityLevel;
  requirementCode: string;
  requirementDescription: string;
  domain: string;
}

export type OverviewPriority = 'ALTA' | 'MEDIA' | 'BAJA' | null;

export interface OverviewRequirement {
  id: string;
  code: string;
  description: string;
}

export interface OverviewControl {
  id: string;
  code: string;
  description: string;
  targetLevel: MaturityLevel;
  requirementCode: string;
}

export interface OverviewSubcategory {
  id: string;
  code: string;
  name: string;
  description: string | null;
  priority: OverviewPriority;
  requirements: OverviewRequirement[];
  controls: OverviewControl[];
}

export interface OverviewCategory {
  id: string;
  code: string;
  name: string;
  subcategories: OverviewSubcategory[];
}

export interface OverviewFunction {
  id: string;
  code: string;
  name: string;
  categories: OverviewCategory[];
}

export interface OverviewPriorityCounts {
  alta: number;
  media: number;
  baja: number;
  sinPrioridad: number;
}

export interface EvaluationOverview {
  evaluationId: string;
  evaluationName: string;
  catalogVersion: string;
  catalogLabel: string;
  communityProfileId: string | null;
  communityProfileName: string | null;
  subcategoryCount: number;
  requirementCount: number;
  controlCount: number;
  priorityCounts: OverviewPriorityCounts;
  functions: OverviewFunction[];
}

export type EvaluationStatus =
  'DRAFT' | 'IN_PROGRESS' | 'READY_FOR_AUDIT' | 'IN_AUDIT' | 'APPROVED' | 'RETURNED' | 'ARCHIVED';

export interface Evaluation {
  id: string;
  name: string;
  organizationId: string;
  organizationName?: string;
  catalogVersion: string;
  /** undefined/null = evaluación sobre el catálogo completo (sin perfil comunitario). */
  communityProfileId?: string;
  communityProfileName?: string;
  status: EvaluationStatus;
  /** 0/undefined = ningún nivel alcanzado todavía. */
  globalMaturity?: number;
  createdBy: string;
  /** Nombre de quien creó/evalúa (undefined si createdBy no se pudo resolver). */
  createdByName?: string | null;
  /** Auditores con esta organización asignada (no necesariamente quien ya la auditó). */
  assignedAuditorNames?: string[];
  /** Quien consulta no puede auditarla: además es responsable de la organización. */
  auditConflict?: boolean;
  createdAt: string;
  updatedAt: string;
  // RF-AUD-09: sello de certificación, completado solo una vez que status === 'APPROVED'.
  approvedBy?: string | null;
  approvedAt?: string | null;
  /** Firma HMAC-SHA256 (hex) de los metadatos de cierre -- ver EvaluationService.sealApproval. */
  certificationSeal?: string | null;
  approvedByName?: string | null;
}

/** Subconjunto curado de controles del catálogo para un sector/comunidad (p.ej. "PYME"). */
export interface CommunityProfileSummary {
  id: string;
  name: string;
  description?: string;
  catalogVersion: string;
  controlCount: number;
  /** Lo usa una evaluación aprobada: solo se puede editar la descripción. */
  locked: boolean;
  /** Lo usa alguna evaluación: no se le puede cambiar la versión de catálogo. */
  inUse: boolean;
}

export interface CommunityProfile {
  id: string;
  name: string;
  description?: string;
  catalogVersion: string;
  controlIds: string[];
  createdAt: string;
  locked: boolean;
  inUse: boolean;
}

/** Comentario del evaluador sobre una subcategoría completa (RF-EVA-06). */
export interface SubcategoryComment {
  subcategoryId: string;
  comment: string | null;
  updatedBy: string | null;
  updatedAt: string | null;
  updatedByName?: string | null;
}

/** Observación de un control cargada al responder, con quién la escribió. */
export interface ResponseObservation {
  controlId: string;
  observations: string;
  /** `null` (igual que la fecha) cuando no se puede saber. */
  authorName: string | null;
  writtenAt: string | null;
}

/** AUTO no deja entrada en la bitácora; MANUAL deja una con todo lo todavía no registrado. */
export type SaveMode = 'AUTO' | 'MANUAL';

/** Un valor de una respuesta tal como puede estar en el servidor. */
export interface ResponseState {
  answered: boolean;
  compliant: boolean;
  observations: string;
}

export interface SaveProgressRequest {
  mode: SaveMode;
  responses: {
    controlId: string;
    compliant: boolean;
    observations: string;
    /** Valores del servidor sobre los que se puede escribir; otro distinto es un conflicto. */
    expected: ResponseState[];
    /** Observación de un control marcado automáticamente que no tiene respuesta propia. */
    noteOnly?: boolean;
  }[];
  subcategoryComments: { subcategoryId: string; comment: string; expected: string[] }[];
}

/** Algo que no se guardó porque en el servidor hay un cambio posterior. */
export interface SaveConflict {
  controlId: string | null;
  subcategoryId: string | null;
  response: EvaluationResponse | null;
  comment: string | null;
  changedByName: string | null;
  changedAt: string | null;
}

export interface SaveProgressResult {
  changed: number;
  auditEntryRecorded: boolean;
  conflicts: SaveConflict[];
  /** Controles que el guardado dejó (o sacó) de la marca automática. */
  synced?: SyncedResponse[];
}

export interface SyncedResponse {
  controlId: string;
  response: EvaluationResponse | null;
  /** Otra persona cuyo «Cumple» quedó reemplazado por la marca. */
  replacedAnswerOf: string | null;
}

export interface EvaluationResponse {
  id: string;
  evaluationId: string;
  controlId: string;
  /** ¿Se cumple este control puntual? Cada control es un ítem de checklist, no una
   * autoevaluación de madurez: el nivel (0 a 4) se calcula por subcategoría -- ver
   * MaturityResult.currentLevel. */
  compliant: boolean;
  observations?: string;
  respondedBy: string;
  respondedAt: string;
  /** «No cumple» automático por el Requisito (RF-EVA-05). */
  automatic?: boolean;
  /** Con `automatic`: lo que había respondido una persona; null = sin respuesta. */
  ownCompliant?: boolean | null;
}

export interface MaturityResult {
  functionId: string;
  functionName: string;
  categoryId: string;
  categoryName: string;
  subcategoryId: string;
  subcategoryName: string;
  /** 0-4: nivel acumulativo alcanzado (0 = ni siquiera el nivel 1 está completo). */
  currentLevel: number;
  /** 0-4 según el perfil de la evaluación; null = «No exigido» por el perfil. */
  targetLevel: number | null;
  /** null cuando la subcategoría no está exigida. */
  gap: number | null;
  nextLevel: number | null;
  missingControls: MissingControl[];
}

export interface MissingControl {
  id: string;
  code: string;
  description: string;
  targetLevel: number;
  status: 'NON_COMPLIANT' | 'UNANSWERED';
}

/** Reglas de carga de evidencias que define el backend (RF-EVI-02). */
export interface EvidenceRules {
  /** Extensiones permitidas, en minúscula y sin punto. */
  allowedExtensions: string[];
  /** Tamaño máximo de una evidencia, en bytes (RF-EVI-04). */
  maxSizeBytes: number;
}

/** Por qué el antivirus no puede revisar entera una evidencia. */
export type NotAnalyzableCause = 'LIMITS' | 'ENCRYPTED' | 'UNREADABLE';

/** Control al que está vinculada una evidencia. */
export interface EvidenceControl {
  id: string;
  code: string;
  description: string;
}

/** Comentario propio del Responsable de Organización sobre un control o una subcategoría. */
export interface OrgComment {
  id: string;
  controlId: string | null;
  subcategoryId: string | null;
  comment: string;
  authorName: string;
  createdAt: string;
  updatedAt: string | null;
  /** Lo escribió quien consulta: es el único que puede editarlo o eliminarlo. */
  mine: boolean;
}

export type OrgCommentTarget = { controlId: string } | { subcategoryId: string };

export interface Evidence {
  id: string;
  evaluationId: string;
  /** Controles que respalda el archivo; vacío = evidencia sin control asignado. */
  controls?: EvidenceControl[];
  fileName: string;
  fileSize: number;
  fileType: string;
  /** Hash SHA-256 del contenido del archivo, calculado por el backend al subirlo (RF-EVI-05). */
  fileHash?: string;
  uploadedBy: string;
  uploadedAt: string;
  description?: string;
  /** true si el asistente de IA pudo extraer e indexar el contenido para búsqueda de citas. */
  aiIndexed: boolean;
  /** Resultado del antivirus (RNF-09): CLEAN, QUARANTINED (a la espera del análisis) o INFECTED. */
  scanStatus?: 'CLEAN' | 'QUARANTINED' | 'INFECTED';
  /** En cuarentena porque el antivirus no puede revisarla entera; `indexError` dice por qué. */
  notAnalyzable?: boolean;
  /** Tipo del motivo cuando `notAnalyzable`. */
  notAnalyzableCause?: NotAnalyzableCause | null;
  /** Estado de la indexación para el asistente de IA (C7). */
  indexStatus?: IndexStatus;
  /** Por qué falló o por qué no se indexa (para mostrarlo). */
  indexError?: string | null;
  /** Si el usuario actual puede eliminarla por quién es (RF-EVI-08); el estado se evalúa aparte. */
  canDelete?: boolean;
}

/** En cola, indexando, indexada, con error (reintentable) o no indexable (ZIP, imágenes, cuarentena). */
export type IndexStatus = 'QUEUED' | 'INDEXING' | 'INDEXED' | 'ERROR' | 'NOT_INDEXABLE';

/**
 * Fragmento de evidencia recuperado por el asistente RAG para un control. Es sólo un puntero a
 * dónde mirar (archivo/ubicación/texto) — nunca un veredicto: el auditor valida manualmente.
 */
export interface EvidenceCitation {
  /** Id de la cita guardada (C2) y su estado: viajan al decidir para guardar la decisión. */
  citationId?: string | null;
  fragmentId?: string | null;
  status?: 'PENDING' | 'ACCEPTED' | 'REJECTED' | 'VALIDATED' | null;
  position?: number | null;
  controlId?: string | null;
  /** La evidencia del control cambió: la próxima búsqueda actualiza (conserva las decisiones). */
  stale?: boolean;
  /** El fragmento sale de evidencia sin control asignado (global). */
  unassigned?: boolean;
  evidenceId: string | null;
  fileName: string | null;
  location: string | null;
  snippet: string;
  score: number;
}

/** Decisión del auditor sobre una cita de la IA (PRI-359): alimenta la medición de la búsqueda. */
export interface CitationFeedbackItem {
  controlId: string;
  fileName: string | null;
  location: string | null;
  snippet: string;
  score: number | null;
  decision: 'ACCEPTED' | 'REJECTED';
  /** Evidencia de la que sale la cita: queda como respaldo del dictamen. */
  evidenceId?: string | null;
  /** Cita guardada sobre la que se decide (C2). */
  citationId?: string | null;
}

/** Qué pasó con el dictamen de un control al aceptar una cita (C4a). */
export interface VerdictChange {
  controlId: string;
  /** null = se revirtió: vuelve a «Sin dictamen» (se rechazó la única cita de respaldo). */
  verdict: AuditVerdict | null;
  source: 'MANUAL' | 'CITATION' | null;
  /** false = ya estaba Validado: la cita queda como respaldo adicional. */
  changed: boolean;
}

export interface CitationFeedbackResult {
  verdicts: VerdictChange[];
}

/** La cita de la que sale una observación y el texto que la app precargó (C4b). */
export interface CitationSource {
  fileName: string | null;
  location: string | null;
  snippet: string;
  score: number | null;
  prefillText: string;
  /** Cita guardada de la que sale (para enlazar su traza, C8). */
  citationId?: string | null;
}

/** Traza de una llamada a la IA (modo investigación). En evidencia solo hay ids y puntajes. */
export interface AiTrace {
  id: string;
  kind: 'GUIDE' | 'CITATIONS' | 'CLASSIFY';
  seed: number | null;
  config: Record<string, unknown>;
  prompt: string | null;
  response: string | null;
  thinking: string | null;
  retrieval: Record<string, unknown>[];
  metrics: Record<string, unknown>;
  createdAt: string;
}

export interface AuditObservation {
  id: string;
  evaluationId: string;
  controlId?: string;
  /** Subcategoría del catálogo a la que está atada la observación (RF-AUD-05), si corresponde. */
  subcategoryId?: string;
  type: 'OBSERVATION' | 'NON_CONFORMITY' | 'RECOMMENDATION';
  description: string;
  status: 'OPEN' | 'IN_PROGRESS' | 'RESOLVED' | 'CLOSED';
  createdBy: string;
  createdAt: string;
  /** Nombre de quien la registró -- la "estampa" de qué auditor trabajó esta auditoría. */
  createdByName?: string | null;
  /** Código del control y de la subcategoría a los que está atada (PRI-354), si corresponde. */
  controlCode?: string | null;
  subcategoryCode?: string | null;
  /** Evidencia citada de la que sale la observación (RF-EVI-15) y su nombre de archivo. */
  evidenceId?: string | null;
  evidenceFileName?: string | null;
}

/** Marca «para revisar» de un control dentro de una evaluación (PRI-352). */
export interface ControlFlag {
  controlId: string;
  flaggedBy: string | null;
  flaggedByName: string | null;
  flaggedAt: string | null;
}

/** Dictamen del auditor sobre un control (RF-AUD-06). */
export type AuditVerdict = 'VALIDATED' | 'NOT_VALIDATED' | 'NEEDS_MORE_EVIDENCE';

export interface ControlVerdict {
  controlId: string;
  verdict: AuditVerdict;
  setBy: string | null;
  setByName: string | null;
  updatedAt: string | null;
  /** MANUAL (lo fijó el auditor) o CITATION (se aceptó una cita de la IA). */
  source?: 'MANUAL' | 'CITATION';
  /** La cita que respalda el dictamen cuando source = CITATION. */
  sourceRef?: {
    evidenceId?: string | null;
    fileName?: string | null;
    location?: string | null;
  } | null;
}

export interface ImprovementPlan {
  id: string;
  evaluationId: string;
  controlId: string;
  action: string;
  responsible: string;
  priority: 'HIGH' | 'MEDIUM' | 'LOW';
  status: 'PENDING' | 'IN_PROGRESS' | 'COMPLETED' | 'OVERDUE';
  dueDate: string;
  /** Comentarios libres del ítem (RF-PLN-02), hasta 2000 caracteres. */
  comments?: string | null;
  createdAt: string;
}

export type PlanCompliance =
  'ON_TIME' | 'LATE' | 'DELAYED' | 'IN_TERM' | 'NO_CLOSE_DATE' | 'NO_DATE';

export interface PlanBaselineItem {
  id: string;
  controlCode: string | null;
  action: string;
  status: ImprovementPlan['status'];
  baselineDueDate: string | null;
  dueDate: string | null;
  dueDateShiftDays: number | null;
  replanned: boolean;
  baselinePriority: ImprovementPlan['priority'];
  priority: ImprovementPlan['priority'];
  priorityChanged: boolean;
  baselineResponsible: string | null;
  responsible: string | null;
  responsibleChanged: boolean;
  completedAt: string | null;
  compliance: PlanCompliance;
  delayDays: number | null;
}

export interface PlanBaselineSummary {
  total: number;
  replanned: number;
  averageShiftDays: number | null;
  priorityChanged: number;
  responsibleChanged: number;
  onTime: number;
  late: number;
  delayed: number;
  plannedDue: number;
  completed: number;
  plannedPercent: number | null;
  actualPercent: number | null;
  deviationPoints: number | null;
}

export interface PlanBaselineComparison {
  summary: PlanBaselineSummary;
  items: PlanBaselineItem[];
}

// Sugerencia generada por el motor de reglas (RF-PLN-01). Todavía no es un ImprovementPlan
// persistido: el usuario la revisa/edita y recién ahí se crea vía improvementService.create().
export interface SuggestedImprovement {
  controlId: string;
  subcategoryId: string;
  functionName: string;
  categoryName: string;
  subcategoryName: string;
  /** Todas las subcategorías donde el control cuenta (la primera es subcategoryName). */
  subcategoryNames: string[];
  controlCode: string;
  action: string;
  currentLevel: number;
  targetLevel: number;
  priority: 'HIGH' | 'MEDIUM' | 'LOW';
  suggestedDueDate: string;
}

/** Guía práctica automática (LLM) para cerrar una brecha puntual -- pedida on-demand. */
export interface RemediationTips {
  summary: string;
  tips: string[];
  /** false = texto de reemplazo porque la IA falló: no se ofrece para usar ni se registra. */
  generated?: boolean;
  /** Id de la guía persistida (trabajo asíncrono): se manda al crear la acción para registrar
   * el feedback en el servidor. */
  guideId?: string;
}

/** Estados de un trabajo de IA (cola asíncrona). */
export type AiJobStatus = 'QUEUED' | 'RUNNING' | 'SUCCEEDED' | 'FAILED' | 'CANCELLED' | 'EXPIRED';

/** Guía ya generada y guardada por el servidor. */
export interface GeneratedGuide {
  id: string;
  controlId: string;
  summary: string;
  tips: string[];
  model?: string | null;
}

/** Trabajo de IA: se consulta por id hasta que termina. */
export interface AiJob {
  id: string;
  type: 'GUIDE';
  status: AiJobStatus;
  /** Solo en cola: 1 = el próximo. */
  queuePosition: number | null;
  attempts: number;
  maxAttempts: number;
  errorCode: string | null;
  errorMessage: string | null;
  createdAt: string;
  startedAt: string | null;
  finishedAt: string | null;
  /** Solo cuando terminó bien. */
  guide: GeneratedGuide | null;
  /** Control de la guía y lote al que pertenece (si se pidió como lote). */
  controlId?: string | null;
  batchId?: string | null;
}

/** Lote de guías: un trabajo por control (los que ya tenían uno lo reutilizan). */
export interface GuideBatchAccepted {
  batchId: string;
  jobs: { controlId: string; jobId: string; status: AiJobStatus }[];
}

/** Sugerencia de la IA de a qué control podría pertenecer una evidencia sin control (D7). */
export interface EvidenceSuggestion {
  id: string;
  evidenceId: string;
  fileName: string;
  controlId: string;
  controlCode: string;
  controlDescription: string;
  /** Puntaje de relevancia (0-1 aprox.): «confianza». */
  score: number;
  rank: number;
  status: 'PENDING' | 'ACCEPTED' | 'REJECTED';
  /** false = el puntaje no tiene un umbral calibrado con datos reales (AI_CLASSIFY_MIN_SCORE). */
  calibrated?: boolean;
}

export interface AiJobAccepted {
  jobId: string;
  status: AiJobStatus;
}

/** Qué se hizo con una guía de IA (PRI-370): alimenta el dataset de fine-tuning. */
export interface AiSuggestionFeedback {
  controlId: string;
  currentLevel: number;
  targetLevel: number;
  originalSummary: string;
  originalTips: string[];
  outcome: 'ACCEPTED_UNEDITED' | 'ACCEPTED_EDITED' | 'REJECTED';
  editedText?: string;
}

/** RF-VIZ-07 (PRI-321): una evaluación aprobada (o archivada tras aprobarse) en la tendencia. */
export interface MaturityTrendPoint {
  evaluationId: string;
  evaluationName: string;
  /** Estado de la evaluación (EVALUATION_STATUS_CONFIG). */
  status: string;
  /** true = en curso o en auditoría: valor de hoy, todavía no validado por el auditor. */
  provisional: boolean;
  /** Fecha del punto: la de aprobación, o «ahora» para una provisoria. */
  date: string;
  approvedAt: string | null;
  /** null = sin perfil comunitario («Catálogo completo»). */
  profileId: string | null;
  profileName: string;
  compliantControls: number;
  totalControls: number;
  /** Controles cumplidos sobre los del alcance, con un decimal (0–100). */
  compliancePercent: number;
  /** Madurez global sin redondear, con dos decimales (0–4). */
  maturityAverage: number;
  /** Nivel global oficial (entero). */
  globalMaturity: number | null;
}

/** Tendencia de UNA organización (multitenant: nunca mezcla organizaciones). */
export interface MaturityTrend {
  // null: el administrador sin organización elegida y sin ninguna con actividad.
  organizationId: string | null;
  organizationName: string | null;
  points: MaturityTrendPoint[];
}

/** Un control que pasó a «Cumple» (gained) o dejó de cumplirse (lost) en una semana. */
export interface ControlChange {
  controlId: string;
  code: string;
  description: string;
  functionName: string;
  changedAt: string;
  changedBy: string | null;
}

/** Escala del avance: día, semana o mes. */
export type ProgressGranularity = 'DAY' | 'WEEK' | 'MONTH';

/** Un período (día, semana o mes) del avance de una evaluación. */
export interface ProgressPeriod {
  periodStart: string;
  periodEnd: string;
  compliantControls: number;
  answeredControls: number;
  totalControls: number;
  /** Respuestas guardadas en el período (aunque repitan el valor). */
  responseActivity: number;
  /** Evidencias subidas en el período. */
  evidenceActivity: number;
  gained: ControlChange[];
  lost: ControlChange[];
}

/** RF-VIZ-07 (PRI-321): avance semana a semana, reconstruido con la bitácora de respuestas. */
export interface EvaluationProgress {
  evaluationId: string;
  evaluationName: string;
  status: string;
  statusLabel: string;
  profileName: string;
  startedAt: string | null;
  compliantControls: number;
  answeredControls: number;
  totalControls: number;
  last30DaysDelta: number;
  /** Controles respondidos ganados en los últimos 30 días (el trabajo, aunque no cambie «Cumple»). */
  last30DaysAnsweredDelta: number;
  /** Escala usada (con «automática», la elige el backend según lo que dura la historia). */
  granularity: ProgressGranularity;
  /** El primero es un período vacío anterior al inicio: la curva arranca en 0. */
  periods: ProgressPeriod[];
  statusEvents: { status: string; label: string; occurredAt: string }[];
}

/** RF-VIZ-06 (PRI-320): evaluación finalizada que se puede elegir para comparar. */
export interface ComparisonCandidate {
  id: string;
  name: string;
  profileName: string;
  approvedAt: string | null;
  globalMaturity: number | null;
}

/** Una de las dos evaluaciones comparadas, con su medición. */
export interface ComparedEvaluation {
  id: string;
  name: string;
  profileName: string;
  approvedAt: string | null;
  globalMaturity: number | null;
  maturityAverage: number;
  compliantControls: number;
  totalControls: number;
  compliancePercent: number;
}

/** Nivel promedio de una función en A y en B (0–4); null si esa evaluación no la tiene. */
export interface FunctionDelta {
  functionId: string;
  functionName: string;
  levelA: number | null;
  levelB: number | null;
  delta: number | null;
}

/** Nivel de una subcategoría en A y en B; levelA o levelB null = está en una sola. */
export interface SubcategoryDelta {
  subcategoryId: string;
  code: string | null;
  name: string;
  functionId: string;
  functionName: string;
  categoryName: string;
  levelA: number | null;
  levelB: number | null;
  delta: number | null;
  /** Objetivo según el perfil de B (el de A si solo está en A); null = «No exigido». */
  targetLevel: number | null;
}

/** RF-VIZ-06 (PRI-320): comparativo entre dos evaluaciones de la misma organización. */
export interface EvaluationComparison {
  organizationId: string;
  organizationName: string;
  evaluationA: ComparedEvaluation;
  evaluationB: ComparedEvaluation;
  sameProfile: boolean;
  subcategoriesUp: number;
  subcategoriesDown: number;
  subcategoriesSame: number;
  onlyInA: number;
  onlyInB: number;
  /** Una frase con lo principal: cambio global, mayor mejora y mayor baja. */
  reading: string;
  functions: FunctionDelta[];
  subcategories: SubcategoryDelta[];
}

export interface DashboardStats {
  totalEvaluations: number;
  activeOrganizations: number;
  avgMaturityLevel: number;
  pendingImprovements: number;
  evaluationsByStatus: Record<EvaluationStatus, number>;
}

/** Madurez de una función (0 a 4, un decimal): promedio de sus subcategorías. */
export interface FunctionMaturity {
  functionId: string;
  code: string | null;
  name: string;
  level: number;
}

/** Tarjeta «Madurez por Función». Sin evaluaciones con resultados, las listas vienen vacías. */
export interface MaturityByFunction {
  organizationId: string | null;
  organizationName: string | null;
  evaluationId: string | null;
  evaluationName: string | null;
  organizations: { id: string; name: string }[];
  evaluations: { id: string; name: string; status: EvaluationStatus; createdAt: string }[];
  functions: FunctionMaturity[];
}

export interface PaginatedResponse<T> {
  data: T[];
  total: number;
  page: number;
  pageSize: number;
}

export interface ApiError {
  message: string;
  code: string;
  details?: Record<string, string[]>;
}

/** Configuración SMTP del realm de Keycloak (envía el email de "¿Olvidaste tu contraseña?").
 * El backend nunca devuelve la contraseña guardada -- `configured` indica si ya hay algo
 * guardado (host+from), no si las credenciales son correctas. */
export interface EmailSettings {
  host: string;
  port: number | null;
  from: string;
  fromDisplayName: string | null;
  authEnabled: boolean;
  username: string | null;
  starttls: boolean;
  ssl: boolean;
  configured: boolean;
}

/** Configuración de las alertas del sistema (Alertmanager). La contraseña SMTP nunca se devuelve:
 * `passwordSet` indica si ya hay una guardada. `warning` viene si se guardó pero Alertmanager no
 * respondió a la recarga. */
export interface AlertSettings {
  recipients: string;
  smtpHost: string;
  smtpPort: number;
  from: string;
  authEnabled: boolean;
  username: string | null;
  passwordSet: boolean;
  requireTls: boolean;
  configured: boolean;
  updatedAt: string;
  warning: string | null;
}

export interface UpdateAlertSettings {
  recipients: string;
  smtpHost: string;
  smtpPort: number;
  from: string;
  authEnabled: boolean;
  username: string | null;
  password: string | null;
  requireTls: boolean;
}

export interface AlertTestResult {
  smtpReachable: boolean;
  alertSent: boolean;
  message: string;
}

/** RF-PLN-03: plazos por defecto (en meses) con los que se sugiere la fecha límite de una acción
 * del plan de mejora según su prioridad. Los configura PRISMA_ADMIN (1–60, Alta ≤ Media ≤ Baja). */
export interface PlanDeadlines {
  highMonths: number;
  mediumMonths: number;
  lowMonths: number;
}

/** RF-AUTH-06: cierre de sesión por inactividad. La configura PRISMA_ADMIN. */
export interface SessionSettings {
  idleTimeoutMinutes: number;
  warningSeconds: number;
}

/** Servicio de la infraestructura del lanzador «Servicios» (solo PRISMA_ADMIN y solo desde la VPN). */
export interface PlatformService {
  id: string;
  key: string;
  name: string;
  description: string;
  category: string;
  url: string;
  defaultUrl: string;
}

/** Body de actualización: `password` es obligatorio si `authEnabled` es true (Keycloak nunca
 * devuelve el valor guardado, así que hay que reingresarlo en cada guardado). */
export interface UpdateEmailSettings {
  host: string;
  port: number;
  from: string;
  fromDisplayName?: string | null;
  authEnabled: boolean;
  username?: string | null;
  password?: string | null;
  starttls: boolean;
  ssl: boolean;
}

export interface ChangePasswordPayload {
  currentPassword: string;
  newPassword: string;
}

/**
 * Árbol editable para dar de alta una versión de catálogo (POST /api/catalog/import). `id` no
 * existe todavía (se genera al guardar) -- se usa solo del lado del cliente como key de Vue para
 * las filas del editor, nunca se manda al backend.
 */
export interface CatalogImportControl {
  clientId: string;
  code: string;
  description: string;
  targetLevel: MaturityLevel;
}

export interface CatalogImportRequirement {
  clientId: string;
  code: string;
  description: string;
  controls: CatalogImportControl[];
}

export interface CatalogImportSubcategory {
  clientId: string;
  code: string;
  name: string;
  description: string;
  requirements: CatalogImportRequirement[];
}

export interface CatalogImportCategory {
  clientId: string;
  code: string;
  name: string;
  description: string;
  subcategories: CatalogImportSubcategory[];
}

export interface CatalogImportFunction {
  clientId: string;
  code: string;
  name: string;
  description: string;
  categories: CatalogImportCategory[];
}

export interface CatalogImportPayload {
  version: string;
  label: string;
  functions: {
    code: string;
    name: string;
    description: string;
    categories: {
      code: string;
      name: string;
      description: string;
      subcategories: {
        code: string;
        name: string;
        description: string;
        requirements: {
          code: string;
          description: string;
          controls: { code: string; description: string; targetLevel: number }[];
        }[];
      }[];
    }[];
  }[];
}

export interface ReportSignature {
  role: 'PRISMA' | 'USER' | 'UNKNOWN';
  signerName: string;
  signerEmail: string | null;
  signerUserId: string | null;
  signedAt: string | null;
  integrityValid: boolean;
  trusted: boolean;
  coversWholeDocument: boolean;
}

export interface ReportVerification {
  sealingAvailable: boolean;
  signed: boolean;
  sealedByPrisma: boolean;
  signedByUser: boolean;
  intact: boolean;
  registered: boolean;
  registeredAt: string | null;
  registeredUserId: string | null;
  userMatchesRegistry: boolean;
  valid: boolean;
  sha256: string;
  message: string;
  signatures: ReportSignature[];
}
