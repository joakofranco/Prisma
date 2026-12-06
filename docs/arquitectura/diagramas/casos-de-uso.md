# 🎭 Diagrama de Casos de Uso — PRISMA

> Extraído directamente de los endpoints REST de `backend-core` (`@PreAuthorize` por rol) y
> `backend-ai`. Roles definidos en `UserRole` (`apps/backend-core/.../domain/entity/UserRole.java`).

## Actores

| Actor | Rol (`UserRole`) | Descripción |
|---|---|---|
| **Administrador PRISMA** | `PRISMA_ADMIN` | Rol global (no atado a una organización). Administra el catálogo, organizaciones, usuarios y perfiles comunitarios; puede todo lo que puede cualquier otro rol. |
| **Responsable de Organización** | `ORG_RESPONSIBLE` | Dueño de la evaluación dentro de su organización (tenant): la crea, carga evidencia, consulta el cuestionario sin responder y deja comentarios propios, arma el plan de mejora. |
| **Evaluador Interno** | `INTERNAL_EVALUATOR` | Responde el checklist de controles y calcula la madurez; puede cargar y reindexar evidencia. |
| **Auditor** | `AUDITOR` | **No es un rol global** (`CurrentUserService.isGlobalRole()` sólo devuelve `true` para `PRISMA_ADMIN`) — está acotado explícitamente a las organizaciones que un `PRISMA_ADMIN` le asignó (`organizationIds`), no ve ni audita el resto. Revisa evaluaciones en estado `IN_AUDIT`, registra observaciones/no conformidades, dictamina cada control y consulta las citas de evidencia de la IA. |
| **Visualizador** | `VIEWER` | Acceso de solo lectura a los recursos de su organización (todos los `GET` sin `@PreAuthorize` explícito solo requieren estar autenticado). |
| **Sistema RAG (backend-ai)** | — | Actor no humano: indexa evidencia en ChromaDB y responde consultas sobre el marco MCU 5.0 vía Ollama. Invocado por `backend-core` (`AiEvidenceClient`), no directamente por el usuario. |

Los roles no son excluyentes: un `User` tiene un `Set<UserRole>` (tabla `prisma.user_roles`), puede
combinar varios. El aislamiento multi-tenant (`CurrentUserService.assertOrganizationAccess`) aplica
a todos los roles salvo `PRISMA_ADMIN` (único rol verdaderamente global): `AUDITOR` está acotado a
sus organizaciones auditadas y el resto a las organizaciones a las que pertenece (tabla
`user_organizations`).

## Diagrama general

```mermaid
graph LR
  Admin((Administrador<br/>PRISMA_ADMIN))
  Resp((Responsable Org.<br/>ORG_RESPONSIBLE))
  Eval((Evaluador Interno<br/>INTERNAL_EVALUATOR))
  Audit((Auditor<br/>AUDITOR))
  Viewer((Visualizador<br/>VIEWER))
  RAG[["Sistema RAG<br/>(backend-ai)"]]

  subgraph UC_ORG["Gestión de organizaciones y usuarios"]
    UC1[Administrar organizaciones]
    UC2[Administrar usuarios]
    UC3[Administrar perfiles comunitarios]
    UC4[Administrar catálogo MCU]
  end

  subgraph UC_EVAL["Ciclo de evaluación"]
    UC5[Crear evaluación]
    UC6[Responder checklist de controles]
    UC7[Calcular madurez]
    UC8[Cargar evidencia]
    UC9[Consultar evidencia por RAG]
    UC10[Cambiar estado de evaluación]
  end

  subgraph UC_AUDIT["Auditoría"]
    UC11[Revisar evaluación en auditoría]
    UC12[Registrar observación / no conformidad]
  end

  subgraph UC_PLAN["Mejora continua y reportes"]
    UC13[Gestionar plan de mejora]
    UC14[Ver sugerencias automáticas de mejora]
    UC15[Ver dashboard / KPIs]
    UC16[Exportar reporte PDF / Excel]
  end

  Admin --> UC1
  Admin --> UC2
  Admin --> UC3
  Admin --> UC4
  Admin --> UC5
  Admin --> UC6
  Admin --> UC7
  Admin --> UC8
  Admin --> UC9
  Admin --> UC10
  Admin --> UC11
  Admin --> UC12
  Admin --> UC13
  Admin --> UC16

  Resp --> UC5
  Resp --> UC8
  Resp --> UC10
  Resp --> UC13
  Resp --> UC14
  Resp --> UC16

  Eval --> UC5
  Eval --> UC6
  Eval --> UC7
  Eval --> UC8
  Eval --> UC10

  Audit --> UC9
  Audit --> UC10
  Audit --> UC11
  Audit --> UC12
  Audit --> UC16

  Viewer --> UC15

  UC1 --> UC15
  UC5 --> UC15
  UC7 --> UC15
  UC7 --> UC14
  UC13 --> UC16
  UC7 --> UC16

  UC8 -. usa .-> RAG
  UC9 -. usa .-> RAG
```

## Detalle de casos de uso

### UC1 — Administrar organizaciones
- **Actor:** `PRISMA_ADMIN`.
- **Endpoints:** `GET/POST/PUT/DELETE /api/organizations` y `PUT /api/organizations/{id}/enable` para
  reactivar una dada de baja (`OrganizationController`).
- **Flujo principal:** alta con nombre/identificador/sector/tamaño → queda `enabled=true`.
- **Baja lógica:** `DELETE` no borra la fila (violaría la FK de
  `evaluations.organization_id`, que no tiene `ON DELETE CASCADE`); marca `enabled=false` y
  preserva todo el histórico (evaluaciones, evidencia, plan de mejora, auditoría) — ver
  `OrganizationService.delete()`.

### UC2 — Administrar usuarios
- **Actores:** `PRISMA_ADMIN` (sin restricción, cualquier organización o ninguna); `ORG_RESPONSIBLE`
  como "administrador" de SU PROPIA organización.
- **Endpoints:** `GET/POST/PUT/DELETE /api/users`, alta por invitación (`POST /api/users/invitations`)
  y desbloqueo de cuenta (`POST /api/users/{id}/unlock`, solo `PRISMA_ADMIN`) (`UserController`).
- **Flujo principal:** alta local (`prisma.users`) + provisioning automático en Keycloak
  (`KeycloakAdminClient.createUser`) para que el usuario pueda loguearse — ver `UserService.create()`.
- **Roles incompatibles:** nadie puede asignar `ORG_RESPONSIBLE` y `AUDITOR` a un mismo usuario
  (409); las cuentas que ya los tienen se conservan.
- **Acotamiento para `ORG_RESPONSIBLE`** (`UserService.create/update/delete`, no solo a nivel de UI):
  solo puede asignar su propia organización (`organizationIds`; pedir otra responde 403, no puede
  crear ni mover usuarios a otra organización) y no puede otorgarle a nadie el rol global
  `PRISMA_ADMIN`. Tampoco puede modificar a quien lo tiene, crear auditores, dar o quitar el rol
  `AUDITOR` (ni a sí mismo), cambiar el correo o la contraseña de un auditor, habilitarlo,
  deshabilitarlo o eliminarlo. Ver
  "Endurecimientos recientes" en [`SECURITY.md`](../../SECURITY.md).

### UC3 — Administrar perfiles comunitarios
- **Actor:** `PRISMA_ADMIN` (alta/baja/edición); cualquier usuario autenticado puede listarlos.
- **Endpoints:** `GET/POST/PUT/DELETE /api/community-profiles`.
- **Descripción:** subconjunto curado de controles del catálogo (p.ej. "Básico", "Estándar",
  "Avanzado") para acotar una evaluación a lo relevante de un sector, en vez del catálogo completo.
- **Restricción:** un perfil usado por una evaluación aprobada no admite cambios de nombre, versión ni
  controles, y no se elimina; para modificarlo se crea otro a partir de él. Un perfil usado por
  cualquier evaluación no cambia de versión de catálogo.

### UC4 — Administrar catálogo MCU
- **Actor:** `PRISMA_ADMIN`.
- **Endpoints:** `GET /api/catalog/versions`, `GET /api/catalog/{version}` (lectura, cualquier
  autenticado); alta de versiones con `POST /api/catalog/import` (`CatalogService`/`CatalogController`).
- **Descripción:** estructura jerárquica Función → Categoría → Subcategoría → Requisito → Control,
  versionada (`catalog_versions`).

### UC5 — Crear evaluación
- **Actores:** `PRISMA_ADMIN`, `ORG_RESPONSIBLE`, `INTERNAL_EVALUATOR` (los dos últimos, en las
  organizaciones a las que acceden).
- **Endpoint:** `POST /api/evaluations`.
- **Flujo:** se elige organización, versión de catálogo y, opcionalmente, un perfil comunitario que
  acota los controles a evaluar. Arranca en estado `DRAFT`.

### UC6 — Responder checklist de controles
- **Actores:** `PRISMA_ADMIN`, `INTERNAL_EVALUATOR`. El `ORG_RESPONSIBLE` abre el mismo cuestionario
  con las respuestas en solo lectura: adjunta evidencia, marca controles para revisar y deja
  comentarios propios (`/api/evaluations/{id}/org-comments`).
- **Endpoint:** `POST /api/evaluations/{id}/save` (por lote; autoguardado y guardado manual).
- **Descripción:** por cada `CatalogControl` se registra cumple/no cumple (`EvaluationResponse`),
  no una autoevaluación de madurez 1-5 libre. El guardado manual deja una entrada en la bitácora;
  el autoguardado, ninguna.

### UC7 — Calcular madurez
- **Actores:** `PRISMA_ADMIN`, `INTERNAL_EVALUATOR`.
- **Endpoint:** `POST /api/evaluations/{id}/calculate`.
- **Descripción:** `EvaluationService.calculateMaturity` recalcula, por subcategoría, el nivel
  acumulativo alcanzado (nivel N ⇔ todos los controles de nivel ≤ N cumplidos) y la madurez global:
  el promedio sobre **todas** las subcategorías de la versión del catálogo (0 en las no respondidas o
  que el perfil no cubre), redondeado a entero, como la planilla de AGESIC (no el promedio de las
  seis funciones, como enuncia RF-CALC-04). Sin ninguna respuesta queda sin calcular.

### UC8 — Cargar evidencia
- **Actores:** `PRISMA_ADMIN`, `INTERNAL_EVALUATOR`, `ORG_RESPONSIBLE`.
- **Endpoint:** `POST /api/evidence` (sube a RustFS) → dispara indexado asíncrono en `backend-ai`
  (`POST /api/v1/evidence/ingest`) para poder consultarla luego por RAG.
- **Varios controles:** un mismo archivo se vincula a más controles con
  `PUT /api/evidence/{id}/controls/{controlId}` y el vínculo se quita con `DELETE` sobre la misma ruta, sin
  borrar el archivo (mismos actores, solo con la evaluación editable). Vincular exige un archivo limpio
  para el antivirus y un control con «Cumple» guardado; también se hace desde el cuestionario.

### UC9 — Consultar evidencia por RAG
- **Actores:** `PRISMA_ADMIN`, `AUDITOR` (solo con la evaluación en `IN_AUDIT`).
- **Endpoint:** `GET /api/evidence/evaluation/{evaluationId}/control/{controlId}/citations` →
  `backend-ai` `POST /api/v1/evidence/citations`.
- **Descripción:** recupera los fragmentos de evidencia más relevantes para un control puntual,
  aislados por organización (colección Chroma `evidence-{organization_id}` separada por tenant).

### UC10 — Cambiar estado de evaluación
- **Actores:** `PRISMA_ADMIN` (cualquier transición), `ORG_RESPONSIBLE`/`INTERNAL_EVALUATOR`
  (lado autoevaluación), `AUDITOR` (lado auditoría) — ver la tabla de quién dispara cada
  transición puntual en [`API.md`](../API.md#ciclo-de-vida--transiciones-válidas).
- **Endpoint:** `PATCH /api/evaluations/{id}/status`.
- **Máquina de estados:** `DRAFT/RETURNED → IN_PROGRESS → READY_FOR_AUDIT → IN_AUDIT → APPROVED |
  RETURNED`; se puede archivar (`ARCHIVED`) desde `DRAFT`, `IN_PROGRESS`, `RETURNED` o `APPROVED`
  (`Evaluation.Status` + `EvaluationService.ALLOWED_TRANSITIONS`).
  El backend valida tanto la transición (rechaza saltos/retrocesos no listados) como el rol
  específico que puede dispararla — no sólo que el rol pueda llamar al endpoint.

### UC11 — Revisar evaluación en auditoría
- **Actores:** `PRISMA_ADMIN`, `AUDITOR`. Una cuenta que ya era además `ORG_RESPONSIBLE` (la
  combinación no se asigna más) no puede auditar la
  organización de la que es responsable (aplica a UC11, UC12 y a las transiciones de auditoría de
  UC10).
- **Endpoints:** `GET /api/audit/observations/{evaluationId}` y el dictamen por control
  (`GET /api/audit/verdicts/{evaluationId}`, `PUT /api/audit/verdicts/{evaluationId}/controls/{controlId}`).
  La organización ve las observaciones recién cuando la evaluación vuelve (`RETURNED`, `APPROVED` o
  `ARCHIVED`).
  La pantalla muestra además, en solo lectura, los comentarios del Responsable de Organización
  (`GET /api/evaluations/{id}/org-comments`) y lo anotado por el evaluador
  (`GET /api/evaluations/{id}/subcategory-comments` y `.../response-observations`), por subcategoría
  y por control, con el nombre del autor.

### UC12 — Registrar observación / no conformidad
- **Actores:** `PRISMA_ADMIN`, `AUDITOR`.
- **Endpoints:** `POST` / `PUT /api/audit/observations`.
- **Tipos:** `OBSERVATION`, `NON_CONFORMITY`, `RECOMMENDATION` (`AuditObservation.ObservationType`).
- **Estados:** `OPEN → IN_PROGRESS → RESOLVED → CLOSED`.

### UC13 — Gestionar plan de mejora
- **Actores:** `PRISMA_ADMIN`, `ORG_RESPONSIBLE`.
- **Endpoints:** `GET/POST/PUT /api/improvement`.
- **Descripción:** acciones correctivas por control, con responsable, prioridad, fecha límite y
  estado (`PENDING → IN_PROGRESS → COMPLETED` / `OVERDUE`).

### UC14 — Ver sugerencias automáticas de mejora
- **Actor:** cualquier usuario autenticado con acceso a la organización.
- **Endpoint:** `GET /api/improvement/{evaluationId}/suggestions`.
- **Descripción:** motor de sugerencias (RF-PLN-01) que propone acciones a partir de los controles
  con mayor `gap` (brecha entre nivel objetivo y nivel alcanzado).

### UC15 — Ver dashboard / KPIs
- **Actor:** cualquier usuario autenticado.
- **Endpoints:** `GET /api/dashboard/stats` y `GET /api/dashboard/maturity-by-function`.
- **Descripción:** evaluaciones totales, organizaciones activas (`countByEnabledTrue`), madurez
  promedio, mejoras pendientes y distribución por estado. La madurez por función es la de una
  evaluación con resultados calculados: por defecto la más reciente, con selector de organización
  (para quien ve varias) y de evaluación.

### UC16 — Exportar reporte PDF / Excel
- **Actores:** `PRISMA_ADMIN` y `ORG_RESPONSIBLE` (reporte final, ejecutivo y técnico, con la
  evaluación aprobada); `PRISMA_ADMIN` y `AUDITOR` (informe preliminar, con la evaluación en
  `IN_AUDIT`); los tres para la exportación del plan de mejora.
- **Endpoints:** `GET /api/reports/{id}/pdf`, `/excel`, `/executive/pdf`, `/technical/pdf`,
  `/preliminary/pdf`, `/preliminary/excel`, `/improvement-plan/pdf` e `/improvement-plan/excel`.
- **Descripción:** `ReportService` y `TechnicalReportService` generan los informes con OpenPDF /
  Apache POI (los PDF cumplen PDF/A-1b).

## Relación con otros documentos

- Modelo de datos completo: [`modelo-entidad-relacion.md`](modelo-entidad-relacion.md).
- Clases y relaciones del dominio: [`diagrama-clases.md`](diagrama-clases.md).
- Mapeo objeto-relacional detallado: [`../mapeo-jpa.md`](../mapeo-jpa.md).
