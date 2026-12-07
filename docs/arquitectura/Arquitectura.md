# 🏛️ Arquitectura de PRISMA

## Vista general

PRISMA sigue una **arquitectura en capas** (aplicación, dominio, infraestructura y web) distribuida en servicios contenerizados, con estricto aislamiento multitenant y una capa de IA opcional basada en RAG.

## Componentes clave

### 1. Frontend (Vue 3)

- **Framework:** Vue 3 + Composition API
- **State management:** Pinia
- **Routing:** Vue Router 4 (guards por rol)
- **Estilos:** Tailwind CSS 4 + Headless UI + Heroicons — tema claro/oscuro (modo `class`,
  `stores/theme.ts`), toggle en el menú del usuario
- **Auth:** Keycloak-JS (OIDC/PKCE)
- **HTTP:** Axios con interceptors para JWT y refresh
- **Visualización:** Chart.js (radar/spider para madurez, KPIs)

### 2. Backend Core (Spring Boot)

Estructura por capas:

```
uy.edu.prisma
 ├── application      # Casos de uso, orquestación
 ├── domain           # Entidades JPA, repositorios y excepciones de dominio
 ├── infrastructure   # Adaptadores hacia sistemas externos: Keycloak Admin API, backend-ai (RAG)
 └── web              # Controllers REST, DTOs y manejo de errores
```

Responsabilidades:
- Gestión de organizaciones, usuarios, roles (RBAC)
- CRUD del catálogo MCU 5.0 (versionado)
- Motor de evaluación y cálculo de madurez
- Máquina de estados del workflow de auditoría
- Almacenamiento seguro de evidencias (RustFS), con análisis antivirus previo
- Bitácora inmutable de auditoría (append-only)
- Generación de reportes PDF/Excel (los PDF cumplen PDF/A-1b, RNF-12; ver [`Codigo.md`](Codigo.md#pdfa-1b-rnf-12))

### 3. Backend AI (FastAPI + RAG)

Pipeline RAG:

```
Documento → Loader → Splitter → Embeddings → ChromaDB
                                                 ↓
Pregunta → Embedding → Retriever (top-k) → LLM (Llama 3 vía Ollama) → Respuesta + citas
```

Endpoints:
- `POST /api/v1/rag/query` — Pregunta sobre un requisito MCU
- `POST /api/v1/rag/ingest` — Ingesta un nuevo documento
- `POST /api/v1/evaluate/evidence` — Evalúa si una evidencia satisface un control
- `POST /api/v1/rag/remediation-tips` — Guía de remediación de una brecha
- `GET /api/v1/runtime` — Modelo, `digest`, opciones efectivas y estado de carga de Ollama

**Ollama configurado, no por defecto.** Un solo Ollama por entorno. Se levanta con el modelo cargado
de forma permanente (`OLLAMA_KEEP_ALIVE=-1`), 2 pedidos en paralelo (`OLLAMA_NUM_PARALLEL=2`), 16k de
contexto por ranura, LLM y embedding cargados a la vez y una cola interna de 64. `backend-ai` envía
en **cada** pedido las mismas opciones (`num_ctx`, `keep_alive`, `num_predict` y, si se definen,
`temperature`, `seed`, `num_thread`), porque si cambian entre pedidos Ollama recarga el modelo. Al
arrancar precalienta el LLM y el embedding sin pedido de usuario, reintentando mientras Ollama no
responda. Si el prompt estimado no entra en `num_ctx`, devuelve `PROMPT_TOO_LARGE` en vez de dejar
que Ollama lo recorte en silencio. Cambiar el modelo de LLM es solo configuración; **cambiar el de
embedding exige reindexar todas las colecciones** (cambian las dimensiones: 768 → 1024 con `bge-m3`).
Detalle de variables en [`Ambientes-Despliegue.md`](../operacion/Ambientes-Despliegue.md#ollama-configuración-y-precalentamiento).

**IA asíncrona.** La guía de mejora ya no bloquea el pedido HTTP: `backend-core` encola un trabajo
(`ai_job`, migración V41) y responde `202`. Un trabajador por réplica (`AiJobWorker`) reclama
trabajos con `SELECT … FOR UPDATE SKIP LOCKED` bajo ShedLock, respeta un tope global de 2 contra
Ollama, reintenta ante caídas y guarda el resultado en `ai_generated_guide` (con modelo y versión del
prompt). El frontend consulta el trabajo cada 3-8 s y lo retoma si se cierra el modal o se recarga.
Ver [`API.md`](API.md#trabajos-de-ia--apiaijobs).

### 4. Base de datos (PostgreSQL 17)

- **Completamente relacional**, catálogo incluido: el catálogo MCU 5.0 es un árbol de tablas
  normalizadas (`catalog_versions → catalog_functions → catalog_categories →
  catalog_subcategories → catalog_requirements → catalog_controls`), con
  `catalog_requirement_subcategories` como tabla N:M explícita desde V15 (un Requisito puede
  pertenecer a más de una Subcategoría) — no hay ningún campo JSONB en el modelo del catálogo. Ver
  el detalle completo en [`diagramas/modelo-entidad-relacion.md`](diagramas/modelo-entidad-relacion.md)
  y [`mapeo-jpa.md`](mapeo-jpa.md).
- **Sin Row-Level Security**: el aislamiento multi-tenant se hace en la capa de aplicación
  (`CurrentUserService.assertOrganizationAccess()` llamado explícitamente por cada `Service`), no
  con políticas RLS de Postgres. Esto es deliberado pero tiene un costo real: es responsabilidad de
  cada `Service` nuevo llamarlo — nada a nivel de base de datos lo hace por vos. Ver
  [`SECURITY.md`](../SECURITY.md) para un caso real donde este chequeo faltaba en dos servicios
  enteros (`OrganizationService`/`UserService`) hasta que se detectó y corrigió.
- Migrations con Flyway (`src/main/resources/db/migration/V*__*.sql`).

### 5. Caché (Redis)

Declarado en el stack (`docker-compose.yml`, perfil `app`) pero **sin ningún uso activo en el
código todavía** — no hay sesiones, rate-limiting ni blacklist de tokens implementados sobre él a
la fecha (la autenticación es 100% stateless vía JWT de Keycloak). Queda reservado para si en el
futuro hace falta cachear resultados costosos (p.ej. el árbol completo del catálogo) o
implementar rate-limiting real.

### 6. Almacenamiento (RustFS)

- Servidor de objetos S3-compatible (RustFS); `backend-core` lo consume con el AWS SDK v2 (path-style).
- Bucket `prisma-evidences` — evidencias privadas; lo crea `backend-core` en la primera subida.
- Las descargas las sirve `backend-core` por streaming, validando JWT, organización y rol en cada una.
  Las URLs firmadas (SigV4) con TTL se usan solo dentro de la red de contenedores, para que
  `backend-ai` lea el archivo al indexarlo.

### 6b. Antivirus (ClamAV, RNF-09)

- Contenedor `clamav` (imagen `clamav/clamav`); `backend-core` le manda cada evidencia por el
  protocolo `INSTREAM` de `clamd` (puerto 3310) después de validar tamaño y firma, y antes de guardarla
  en RustFS. Toda evidencia se analiza.
- Archivo infectado: se rechaza con 422 (`MALWARE_DETECTED`) y no se guarda.
- Antivirus caído o sin responder: la evidencia **se guarda en cuarentena** (`scan_status = QUARANTINED`).
  Mientras está en cuarentena no se puede descargar, ver ni indexar en el asistente de IA; sí se puede
  eliminar. Una tarea programada (`EvidenceRescanScheduler`, cada `CLAMAV_RESCAN_INTERVAL_MS`, 60 s por
  defecto) la reanaliza apenas ClamAV responde: si está limpia pasa a `CLEAN` y se indexa; si tiene
  malware pasa a `INFECTED` y se borra el archivo del almacenamiento. Solo un análisis completo saca una
  evidencia de la cuarentena.
- Archivo que supera los límites de clamd: **no analizable**. clamd corre con `AlertExceedsMax yes`; sin esa
  alerta contesta `OK` aunque haya dejado de mirar parte del archivo. Sus respuestas
  `Heuristics.Limits.Exceeded.<límite>` (`MaxScanSize`, `MaxFileSize`, `MaxFiles`, `MaxRecursion`,
  `MaxScanTime`, `Email*`) las llama `FOUND`, pero `backend-core` no las trata como malware: la evidencia queda
  en cuarentena con el motivo (`index_error`), no se borra y nunca pasa a `CLEAN`. Se reconoce solo el nombre
  completo con ese prefijo, que es del motor; cualquier otra firma sigue siendo una infección.
  - Límites (`docker-compose.yml` y `docker-stack.yml`): `StreamMaxLength 105M`, `MaxScanSize 210M`,
    `MaxFileSize 220M`; el resto, los de la imagen (10.000 archivos, 17 niveles). `MaxFileSize` tiene que quedar
    **por encima** de `MaxScanSize`: la imagen 1.4 recorta sin alerta una entrada comprimida de un ZIP que
    supera `MaxFileSize`.
  - `backend-core` comprueba con una muestra inofensiva que el clamd en uso tenga la alerta
    (`AntivirusLimitsAlertCheck`) y avisa por log y por la métrica
    `prisma_evidence_antivirus_limits_alert{state}` (`active`, `missing`, `unknown`), sin bloquear subidas.
    Detalle: [`RUNBOOK.md`](../operacion/RUNBOOK.md#clamav-sin-la-alerta-de-límites).
- Contenido cifrado o que clamd no abre: también **no analizable** (cuarentena con motivo, sin borrar, nunca
  `CLEAN`).
  - clamd corre además con `AlertEncrypted yes` y responde `Heuristics.Encrypted.<formato>` (`Zip`, `7Zip`,
    `RAR`, `PDF`), a cualquier profundidad. Se reconoce el nombre completo, igual que con los límites. En un
    PDF la alerta salta cuando clamd no logra descifrarlo: con contraseña de apertura, siempre; con solo
    restricciones de permisos normalmente lo descifra y lo revisa (hay generadores, como PyMuPDF/MuPDF, cuyos
    PDF no logra descifrar y quedan en cuarentena).
  - Lo que clamd da por limpio sin haberlo abierto lo busca `backend-core` (`UnscannableContentInspector`) en
    los `.zip` y `.docx` y en los ZIP que lleven adentro: entradas con un método de compresión distinto de
    sin comprimir, Deflate, Deflate64 o BZip2 (por ejemplo LZMA, PPMd, XZ, Zstandard), cabeceras local y
    central que no coinciden, entradas o directorio en formato ZIP64 (clamd 1.4 no las abre y contesta
    `OK`; firma `PRISMA.Unreadable.Zip64`), ZIP anidados que no se pueden abrir y documentos de Office con contraseña
    (OOXML, `.xls`, `.doc`). Topes propios: 16 niveles, 10.000 entradas y 210 MB de ZIP y documentos
    anidados. Sus firmas empiezan con `PRISMA.`.
  - `backend-core` comprueba aparte, con un ZIP inofensivo marcado como cifrado, que el clamd en uso tenga
    `AlertEncrypted` (`AntivirusEncryptedAlertCheck`) y avisa por log y por la métrica
    `prisma_evidence_antivirus_encrypted_alert{state}`, sin bloquear subidas. Detalle:
    [`RUNBOOK.md`](../operacion/RUNBOOK.md#clamav-sin-la-alerta-de-contenido-cifrado).
  - Fuera de alcance: lo que vaya dentro de otro contenedor que no sea ZIP (por ejemplo un ZIP con LZMA o un
    `.docx` con contraseña dentro de un 7z, un RAR o un tar), un `.ppt` con contraseña, un documento
    OpenDocument con contraseña y el contenido cifrado por la propia aplicación que clamd no reconoce.
- Reanálisis y fallos:
  - Antes de leer nada se manda `PING` a clamd; si no contesta, la pasada no hace nada.
  - Si un archivo no se puede analizar (clamd responde error o vence `CLAMAV_TIMEOUT`) o su objeto falta en
    el almacenamiento, se sigue con los demás. Ese archivo pasa al final de la fila y se reintenta cada vez
    más espaciado (1, 2, 4… minutos, hasta 1 hora). Si tras el fallo clamd no contesta el `PING`, además se
    corta la pasada.
  - El que no se puede revisar entero se reintenta mucho más espaciado (1, 2, 4… horas, hasta 1 día): solo cambia
    si cambia la configuración. No cuenta como fallo del antivirus ni corta la pasada.
  - Ante otros errores (almacenamiento o base) se sigue con el siguiente; tres seguidos cortan la pasada.
  - Una pasada no empieza otro archivo después de 30 s, porque comparte el hilo de las tareas programadas.
  - El historial de intentos está en memoria de cada réplica: al reiniciar se reintenta todo desde cero.
- La pantalla Evidencias avisa cuando una evidencia lleva más de 1 hora en cuarentena y, desde el primer
  momento, cuando no se puede analizar entera (con el consejo según la causa). No hay reanálisis manual: el automático no se abandona nunca.
  Métricas en `/actuator/prometheus`: `prisma_evidence_quarantined`,
  `prisma_evidence_quarantine_not_analyzable`, `prisma_evidence_quarantine_oldest_age_seconds` y
  `prisma_evidence_rescan_failures_total{reason}` (`scan_error`, `limits_exceeded`, `antivirus_unavailable`,
  `missing_object`, `other`). Qué hacer: [`RUNBOOK.md`](../operacion/RUNBOOK.md#evidencias-que-siguen-en-cuarentena).
- Cada resultado queda en la bitácora de auditoría: `EVIDENCE_SCAN_CLEAN`, `EVIDENCE_SCAN_INFECTED`,
  `EVIDENCE_QUARANTINED`, `EVIDENCE_QUARANTINE_RELEASED` y `EVIDENCE_QUARANTINE_INFECTED`, con nombre,
  tamaño, SHA-256 y, si corresponde, la firma detectada. Se registran en una transacción aparte para que un
  rechazo no los borre. Las evidencias anteriores a RNF-09 quedan como `CLEAN` y no se reanalizan.

### 6c. Tiempos de una subida

Valen para todo envío de archivos desde la SPA: evidencias (pantalla «Evidencias» y cuestionario), guía de
controles y verificación de un PDF. El orden que hay que respetar es **antivirus < proxy < navegador**.

| Tramo | Límite | Qué mide | Dónde |
|---|---|---|---|
| Conexión con clamd | 5 s | abrir el socket | `ClamAvClient` |
| Respuesta de clamd | 60 s | espera una vez enviado el archivo; si vence, la evidencia queda en cuarentena | `CLAMAV_TIMEOUT` |
| NGINX → `backend-core` | 130 s | espera de la respuesta, desde que le entregó la petición entera | `proxy_read_timeout` (`prisma-locations.inc` y `apps/frontend/nginx.conf`) |
| Navegador → NGINX | 60 s | pausa máxima entre dos lecturas del cuerpo, no el total | `client_body_timeout` (valor por defecto) |
| SPA, subidas | 150 s + 8 s por MB (1 Mbit/s); unos 16,5 min con 100 MB | la petición entera, con la transferencia | `utils/uploadTimeout.ts` |
| SPA, resto | 30 s | la petición entera | `services/api.ts` |
| Token de acceso | 900 s, más 60 s de tolerancia de Spring | se valida cuando `backend-core` recibe la petición, ya transferido el archivo; por eso la SPA lo renueva al empezar cada subida | `accessTokenLifespan` |
| Cloudflare (si se publica así) | unos 100 s de respuesta y 100 MB de cuerpo | no se cambia desde el repositorio | [`PUBLICACION-CLOUDFLARE.md`](../operacion/PUBLICACION-CLOUDFLARE.md#límites-de-cloudflare-que-afectan-a-prisma) |

- Si la conexión se corta **mientras el archivo viaja**, NGINX no llega a entregar la petición y no se guarda
  nada. Si se corta **después** (antivirus, almacenamiento), `backend-core` sigue y la evidencia puede quedar
  guardada. Por eso, cuando no hay respuesta (plazo vencido, error de red, 502, 504 o 524), las pantallas de
  evidencia actualizan la lista y piden revisarla antes de repetir la subida. No se detectan duplicados.
- No hay un plazo total dentro de `backend-core`, y el cliente S3 usa los tiempos por defecto del SDK.
- Subir `CLAMAV_TIMEOUT` por encima de unos 90 s exige subir también `proxy_read_timeout` y
  `UPLOAD_SERVER_WAIT_MS` (con Cloudflare no hay margen por encima de su límite). Subir `EVIDENCE_MAX_SIZE`
  alarga solo el plazo de la SPA, pero la transferencia sigue acotada por la vida del token.
- Esperar a que termine una subida no cuenta como actividad para el
  [cierre por inactividad](../SECURITY.md#cierre-de-sesión-por-inactividad-rf-auth-06): si no se toca la
  pantalla durante más que ese tiempo (30 min por defecto, mínimo 5), la sesión se cierra y la subida en curso
  se corta.

### 7. IAM (Keycloak)

- Realm `prisma` con roles: `PRISMA_ADMIN`, `ORG_RESPONSIBLE`, `INTERNAL_EVALUATOR`, `AUDITOR`, `VIEWER`.
- **MFA (TOTP) obligatoria para `PRISMA_ADMIN` y `ORG_RESPONSIBLE`**: el flujo de login
  `browser-mfa-por-rol` (se instala con `make mfa-enable`, ver
  [`SECURITY.md`](../SECURITY.md#mfa-totp-obligatoria-por-rol)) obliga a registrar una app
  autenticadora en el primer login y a pedir el código en los siguientes. Está funcional y sus
  flujos están validados; el flujo no viene en `realm-prisma.json`, por eso hay que ejecutar el
  script (`scripts/keycloak/enable-mfa.sh`) en cada ambiente. El resto de los roles
  puede activarla voluntariamente desde su cuenta de Keycloak. La política OTP (TOTP, SHA1,
  6 dígitos, 30 s) está en `infra/keycloak/realm-prisma.json`.
- Política de contraseñas (RF-AUTH-02): 12 caracteres con mayúscula, minúscula, número y símbolo,
  distinta del email, sin repetir las últimas 5 y sin vencimiento (`passwordPolicy` de
  `realm-prisma.json`; en ambientes ya existentes se aplica con `make auth-policy`, ver
  [`SECURITY.md`](../SECURITY.md#política-de-contraseñas-rf-auth-02)).
- Brute-force protection habilitado (`bruteForceProtected: true`, 10 intentos en 15 min y bloqueo de 15 min, configurable en vivo
  desde la consola de Keycloak sin redeploy).
- `eventsEnabled: true` — Keycloak audita sus propios eventos de login (éxito/error); el rol
  `view-events` de `realm-management`, concedido al *service account* `prisma-backend`, es lo que
  le permite a `backend-core` leerlos (`LoginFailureAuditSyncService`) y reflejar los intentos
  fallidos en la bitácora propia — ver [`SECURITY.md`](../SECURITY.md).

## Seguridad transversal

- HTTPS en todos los entornos (certificado autofirmado propio o `mkcert` en local — ver
  [`Certificados-TLS.md`](../operacion/Certificados-TLS.md) —, Let's Encrypt o el certificado del balanceador en producción).
- Argon2id para el hash de contraseñas locales (`PasswordHasher`, ver [`Codigo.md`](Codigo.md));
  Keycloak gestiona el suyo propio para las credenciales con las que se loguea.
- JWT firmado por Keycloak (RS256), validado por `backend-core` contra las JWKS del realm; sin
  estado de sesión del lado de la API (no hay refresh-token store ni blacklist — ver la nota sobre
  Redis más arriba).
- Aislamiento multi-tenant verificado **explícitamente en cada `Service`**
  (`CurrentUserService.assertOrganizationAccess()`), no por un middleware/filtro transversal — ver
  la advertencia en la sección de PostgreSQL y el detalle en [`SECURITY.md`](../SECURITY.md).
- Rate limiting a nivel de nginx (zonas `limit_req`/`limit_conn` en `infra/nginx/nginx.conf`,
  aplicadas en `infra/nginx/conf.d/prisma-locations.inc`); no hay un rate limiter adicional del
  lado de Spring. fail2ban bloquea temporalmente las IPs que abusan (límite de tasa, fuerza bruta
  en el login o escaneo) — ver [`RUNBOOK.md`](../operacion/RUNBOOK.md).
- Escaneo continuo: Trivy, OWASP Dependency-Check, Snyk (opcional), CodeQL, Gitleaks — ver
  `security.yml` en [`CI-CD-Infra.md`](../operacion/CI-CD-Infra.md).

## Trazabilidad (Audit Logs)

Cada operación crítica se persiste en `audit.audit_logs` (schema separado del resto de la app, ver
[`diagramas/normalizacion-bd.md`](diagramas/normalizacion-bd.md)) vía `AuditLogService.record(...)`,
con:
- `user_id`, `tenant_id`, `action`, `resource`, `payload` (JSON), `ip_address`, `user_agent`, `created_at`.
- Escritura **síncrona**, dentro de la misma transacción que la operación que audita (no hay cola
  de eventos ni proceso async) — si la escritura del audit log falla, la transacción completa hace
  rollback. Un efecto colateral real de esto: al auditar un `DELETE` sobre el propio usuario
  autenticado, `AuditLogService` intenta resolver "quién hizo esto" *después* de que la fila ya se
  borró en esa misma transacción, y la resuelve vacía (ver el caso real documentado en
  [`RUNBOOK.md`](../operacion/RUNBOOK.md)).
- **Login/logout/login fallido:** Keycloak maneja el login directamente (Authorization Code +
  PKCE) — `backend-core` nunca ve ese request, así que estas tres acciones no siguen el camino
  normal de arriba. `LOGIN`/`LOGOUT` los reporta el frontend explícitamente
  (`POST /account/session-event`, una vez por sesión de pestaña) justo después de autenticarse y
  justo antes de desloguear; `SESSION_TIMEOUT` cumple el lugar de `LOGOUT` cuando la web cierra la
  sesión por inactividad (ver
  [`SECURITY.md`](../SECURITY.md#cierre-de-sesión-por-inactividad-rf-auth-06)). `LOGIN_FAILED` lo trae un job programado
  (`LoginFailureAuditSyncService`, cada 15s) desde los eventos que Keycloak ya audita solo — ver
  [`SECURITY.md`](../SECURITY.md#registro-de-intentos-de-login-fallidos).
- **Consultable desde la UI:** "Actividad del Sistema" (`GET /api/audit-logs`,
  `ActivityLogView.vue`), acotado por tenant como el resto de la app (`PRISMA_ADMIN` ve todos,
  `ORG_RESPONSIBLE` sólo el propio). `AuditLogService.list()` resuelve en batch el nombre real de
  la entidad detrás de cada `resource` para que la columna diga, por ejemplo, "Usuario: Jane Doe"
  en vez de un UUID crudo.
