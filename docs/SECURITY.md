# 🔒 Modelo de seguridad de PRISMA

## Amenazas cubiertas

| Amenaza | Mitigación |
|---|---|
| **SQL Injection** | JPA/JPQL con parámetros nombrados (`@Param`), sin SQL nativo concatenado en ningún repositorio; Bean Validation en los DTOs de entrada. |
| **XSS** | Vue escapa interpolaciones por default (no se usa `v-html` con datos de usuario); CSP restrictiva servida por nginx (`default-src 'self'`, ver `apps/frontend/nginx.conf`). |
| **CSRF** | No aplica en el sentido clásico: la API es 100% stateless (JWT en header `Authorization: Bearer`, sin cookies de sesión que un request cross-site pueda reenviar solo). |
| **BOLA / IDOR** | **No es un middleware global** — cada `Service` llama explícitamente a `CurrentUserService.assertOrganizationAccess(organizationId)` (o filtra por tenant en la query) antes de devolver/mutar un recurso. Es responsabilidad de quien escribe un `Service` nuevo acordarse de llamarlo; nada a nivel de framework lo fuerza. **Esto no siempre se cumplió**: `OrganizationService`/`UserService` no tuvieron ningún chequeo de este tipo hasta que se detectó en una pasada de QA exhaustiva y se corrigió (cualquier usuario autenticado podía enumerar todas las organizaciones y usuarios de la plataforma, sin importar su propio tenant) — ver "Endurecimientos recientes" más abajo. Al agregar un `Service` nuevo que exponga datos por organización, agregar el chequeo explícitamente y no asumir que "ya está cubierto en otro lado". |
| **Broken auth** | Keycloak (SSO, JWT firmado RS256, **MFA TOTP obligatoria para `PRISMA_ADMIN` y `ORG_RESPONSIBLE`** — ver "MFA (TOTP) obligatoria por rol" abajo, brute-force protection — `failureFactor: 10` intentos en una ventana de 15 min y bloqueo fijo de 15 min, configurable en vivo desde la consola de Keycloak sin redeploy (ver [`RUNBOOK.md`](operacion/RUNBOOK.md#bloqueo-de-cuenta-por-intentos-fallidos-rf-auth-08)); además NGINX limita los intentos de login por IP y responde 429 al excederlo, y fail2ban bloquea temporalmente las IPs que insisten) + Argon2id para contraseñas locales. Los intentos fallidos además quedan en la bitácora propia (`LOGIN_FAILED`, ver "Registro de intentos de login fallidos" abajo) para verlos sin entrar a Keycloak. La MFA se activa en cada ambiente con `make mfa-enable`: mientras no se ejecute, no se exige. |
| **Sensitive Data Exposure** | HTTPS forzado desde el navegador vía nginx (certificado propio, ver [`Certificados-TLS.md`](operacion/Certificados-TLS.md)); evidencias en un bucket privado de RustFS: la descarga la sirve `backend-core` validando JWT, organización y rol, y las URLs firmadas de corta duración (900 s) se usan solo dentro de la red de contenedores, para que `backend-ai` lea el archivo. **Cifrado en tránsito hacia Keycloak (BUG-12 / PRI-369, MCU SC.14-2):** los tramos internos nginx → Keycloak y backend-core → Keycloak (JWKS y Admin API) van por TLS (`keycloak:8443`) con verificación del certificado contra una CA interna (`scripts/generate-internal-ca.sh`); en producción el puerto HTTP de Keycloak está deshabilitado. En producción (`docker-compose.prod.yml`) los demás tramos internos (backend-core, backend-ai, frontend, Postgres, Elasticsearch, RustFS) también van por TLS verificado contra esa CA; en desarrollo siguen en HTTP dentro de `prisma-net` — ver [`Certificados-TLS.md`](operacion/Certificados-TLS.md). |
| **Components with known vulnerabilities** | Trivy (FS + imágenes) + OWASP Dependency-Check + Gitleaks + CodeQL, semanal y en cada push a `main`/`dev` (`security.yml`). |
| **Insufficient Logging** | Bitácora de auditoría de acciones sensibles (`audit.audit_logs`, escritura síncrona — ver [`Arquitectura.md`](arquitectura/Arquitectura.md)), consultable desde la app ("Actividad del Sistema", `GET /api/audit-logs`) e incluye **login/logout y login fallido** (ver "Registro de intentos de login fallidos" abajo); logs de todos los contenedores centralizados en Loki/Grafana y, opcionalmente, Elasticsearch/Kibana (perfil `elastic`). |
| **Broken access control (nivel de negocio)** | Ver "Endurecimientos recientes" — el ciclo de vida de una evaluación y la evidencia asociada ahora se bloquean explícitamente por estado, no sólo por rol. |

## Endurecimientos recientes (para que no se repitan)

Encontrados y corregidos en una pasada de QA exhaustiva contra el stack real (no sólo revisión de
código) — se documentan con su causa para que un patrón similar se evite en código nuevo:

1. **Fuga de datos entre organizaciones** — `GET /api/organizations` y `GET /api/users` no
   filtraban por tenant: cualquier usuario autenticado veía la plataforma completa. Corregido
   aplicando el mismo patrón que ya usaba `EvaluationService` (`CurrentUserService`). Lección: un
   `Service` nuevo que lista/expone entidades ligadas a una organización necesita el chequeo
   explícito — no hay nada que lo haga por default.
2. **Sin máquina de estados en el ciclo de vida de una evaluación** — el endpoint de cambio de
   estado aceptaba cualquier transición del enum sin validar el estado actual ni el rol que
   correspondía a cada paso (se podía revertir una evaluación `ARCHIVED` a `DRAFT` con un solo
   PATCH). Corregido con una tabla de transiciones válidas + rol autorizado por transición
   (`EvaluationService.assertRoleCanTransitionTo`).
3. **Evidencia editable durante auditoría** — se podía subir/borrar/reindexar evidencia mientras un
   auditor estaba revisando esa misma evaluación (`IN_AUDIT`), o incluso después de aprobada/
   archivada. Corregido: `Evaluation.isSelfAssessmentEditable()` es ahora la única fuente de verdad
   de "en qué estados se puede seguir tocando la autoevaluación", usada tanto por
   `EvaluationSaveService` como por todo `EvidenceService`.
   El Responsable de Organización, además, no escribe respuestas ni comentarios del evaluador
   (`EvaluationSaveController` admite solo `PRISMA_ADMIN` e `INTERNAL_EVALUATOR`), solo modifica sus
   propios comentarios y no puede eliminar una evaluación con comentarios ajenos. Esta separación es
   por rol de la cuenta: quien administra los usuarios de la organización no puede darse a sí mismo
   el rol de evaluador (ver «Evaluador interno sobre la cuenta propia», más abajo), pero sí darlo a
   otras cuentas de su organización.
4. **Sin protección contra auto-eliminación ni contra borrar al administrador global** —
   `UserService.delete` no impedía que un `PRISMA_ADMIN` se borrara a sí mismo, ni que borrara al
   usuario semilla (`admin@prisma.local`). Este bug se manifestó de verdad durante las propias
   pruebas (ver el incidente documentado en [`RUNBOOK.md`](operacion/RUNBOOK.md)). Corregido con dos
   chequeos explícitos al inicio de `delete()`.
5. **Secreto de Keycloak desincronizado por defecto** — `.env.example` traía un
   `KEYCLOAK_ADMIN_CLIENT_SECRET` que nunca coincidía con el hardcodeado en
   `infra/keycloak/realm-prisma.json` (Keycloak no soporta variables de entorno en ese JSON), así
   que siguiendo el Quickstart tal cual, ningún usuario nuevo creado desde la app podía loguearse.
   Corregido sincronizando el valor de ejemplo.
6. **Restablecer la clave de un usuario desde el panel no la dejaba operativa** —
   `UserService.update()` usaba `KeycloakAdminClient.resetPassword()` (`temporary=true`) para el
   reseteo que hace un admin sobre OTRO usuario ya activo. Keycloak descarta esa clave en el
   siguiente login y fuerza al usuario a elegir otra en una pantalla propia de Keycloak antes de
   dejarlo entrar — para quien prueba el restablecimiento (loguearse con la clave que el admin
   acaba de fijar) esto se veía exactamente como "no funciona". Corregido usando
   `setPermanentPassword()` (`temporary=false`) para este caso — igual que ya hacía el cambio de
   clave autoservicio — dejando `resetPassword()` sólo para el alta inicial de una cuenta nueva.
7. **`ORG_RESPONSIBLE` no podía gestionar los usuarios de su propia organización** —
   `POST/PUT/DELETE /api/users` estaban restringidos a `PRISMA_ADMIN` únicamente, así que el
   "administrador" de una organización no podía dar de alta a sus propios evaluadores/auditores/
   visualizadores sin pedirle a un PRISMA_ADMIN que lo hiciera por él. Se relajó el
   `@PreAuthorize` a `PRISMA_ADMIN`/`ORG_RESPONSIBLE`, pero **cada operación queda acotada en
   `UserService`** (no sólo en la UI): un `ORG_RESPONSIBLE` nunca puede tocar un usuario fuera de
   su propia organización, se rechaza (403) cualquier otra organización que mande en el body, no puede
   otorgarle a nadie el rol global `PRISMA_ADMIN`. `PRISMA_ADMIN` sigue siendo el único rol sin
   esa restricción.
   Además, un `ORG_RESPONSIBLE` **no puede modificar a ningún usuario que tenga `PRISMA_ADMIN`**,
   aunque esté asignado solo a su organización: editarlo, cambiarle correo, contraseña, roles o
   estado, eliminarlo o reenviarle la invitación responde 403 (`UserService.assertNotPlatformAdmin`,
   que decide por los roles guardados en `prisma.users` y no por los del pedido). Antes solo se
   comparaban las organizaciones y los roles pedidos, así que un `PUT` sin `PRISMA_ADMIN` se
   aceptaba.
   **Independencia del auditor:** solo `PRISMA_ADMIN` crea auditores y da o quita el rol
   `AUDITOR`; un `ORG_RESPONSIBLE` tampoco puede dárselo ni quitárselo a sí mismo, ni cambiar el
   correo o la contraseña de un usuario que lo tenga (403; también se decide por los roles
   guardados, y un `PUT` que omita `roles` sobre un auditor cuenta como quitárselo). Tampoco puede
   habilitarlo, deshabilitarlo (ni por el `enabled` del `PUT`) ni eliminarlo. Sí puede editar sus
   otros datos, con los límites de organización de siempre. Antes podía darse `AUDITOR` y auditar
   su propia organización, o apropiarse de la cuenta de un auditor. Las asignaciones que ya
   existían no se modifican.
   **Evaluador interno sobre la cuenta propia:** quien no es `PRISMA_ADMIN` no puede agregarse
   `INTERNAL_EVALUATOR` (403, `UserService.assertEvaluatorRoleNotSelfGranted`); con ese rol un
   responsable esquivaría los límites del suyo sobre la autoevaluación. La cuenta propia es la ficha
   en la que se resuelve el token ([identidad de la sesión](#identidad-de-la-sesión-a-quién-corresponde-un-token)).
   Quien ya tiene el rol lo conserva, edita sus datos con normalidad y puede quitárselo (volver a
   dárselo ya es de `PRISMA_ADMIN`). `PUT /api/users/{id}` es el único camino que cambia los roles
   de una cuenta existente: el alta y la invitación con el correo propio responden 409, y
   `/api/account` no recibe roles. **Riesgo aceptado:** un `ORG_RESPONSIBLE` sigue pudiendo crear o
   invitar evaluadores, dar ese rol a otros usuarios de su organización y restablecerles la
   contraseña, por lo que puede actuar a través de otra cuenta.
   **Responsable y auditor no se combinan:** nadie puede asignar ambos roles a un usuario, ni al
   darlo de alta ni al editarlo, tampoco junto con `PRISMA_ADMIN` (409,
   `UserService.assertResponsibleAuditorNotIntroduced`; la invitación solo crea evaluadores). Las
   cuentas que ya los tienen no se modifican solas y se pueden seguir editando:
   [consulta para listarlas](operacion/RUNBOOK.md#cuentas-con-responsable-de-organización-y-auditor-conflicto-de-interés).
   **Conflicto de interés:** quien tiene `ORG_RESPONSIBLE` y `AUDITOR` no puede ejercer ninguna
   acción propia del auditor sobre una organización de la que es responsable, aunque además tenga
   `PRISMA_ADMIN` (403, `CurrentUserService.assertNoAuditConflict`; endpoints en
   [`API.md`](arquitectura/API.md#conflicto-de-interés-del-auditor)). La interfaz lo explica a
   partir de `EvaluationDto.auditConflict`. Las auditorías ya hechas no se revisan.
   **Baja de usuarios:** `DELETE /api/users/{id}` cuenta todas las claves foráneas que apuntan al
   usuario (responde 409) y borra la cuenta de Keycloak recién después de confirmar la
   transacción. Antes la borraba primero, y un rechazo de la base dejaba la ficha sin cuenta de
   acceso. Si lo que falla es el borrado en Keycloak, queda una cuenta sin ficha (se registra en
   el log).
   **Rol guardado en la gestión de usuarios:** además del
   [control central](#permisos-de-la-sesión-roles-y-estado-de-la-cuenta), `UserService` exige, antes
   de leer o modificar nada, que la ficha de quien pide exista, esté habilitada y tenga guardado
   `PRISMA_ADMIN`, o `ORG_RESPONSIBLE` **con una organización** (alta, invitación, reenvío, edición y
   baja; el desbloqueo exige `PRISMA_ADMIN` guardado). Si no, responde 403 sin tocar la base ni
   Keycloak. Antes un responsable degradado podía devolverse el rol, y un administrador degradado o
   deshabilitado seguía gestionando usuarios.
8. **IP spoofeable en la bitácora** — nginx (el reverse-proxy principal y el del contenedor
   frontend) usaba `$proxy_add_x_forwarded_for`, que **hereda y antepone** cualquier
   `X-Forwarded-For` que mande el propio cliente en vez de reemplazarlo — un cliente que mandara
   su propio header quedaba registrado en `audit.audit_logs.ip_address` como si ese fuera su IP
   real. Corregido fijando el header con `$remote_addr` (lo que nginx observó de verdad, sin
   heredar nada del cliente) en los tres bloques `location` afectados. `AuditLogService.currentIp()`
   además se simplificó para leer `getRemoteAddr()` (ya resuelto por
   `server.forward-headers-strategy: framework`) en vez de releer el header a mano.
9. **`CreateUserDto.enabled` sin protección propia** — al agregar la opción de deshabilitar un
   usuario sin borrarlo (ver [`HistoriasDeUsuario.md`](proyecto/HistoriasDeUsuario.md#hu-usr-06--deshabilitar-un-usuario-sin-borrarlo)),
   se replicaron desde el vamos las mismas dos protecciones que ya tenía `delete()` (ítem 4): no
   se puede deshabilitar la propia cuenta ni al administrador global sembrado — deshabilitarse a
   uno mismo es un lockout tan definitivo como borrarse.
10. **Login roto en cualquier servidor con una IP/dominio distinto al de `localhost`/`prisma.local`
    — relajación deliberada, no un descuido.** `infra/keycloak/realm-prisma.json` traía
    `redirectUris`/`webOrigins` del client `prisma-frontend` como una lista fija de hosts
    conocidos (`localhost`, `prisma.local`, etc.). Como Keycloak sólo importa el realm **una vez**
    (`--import-realm` no reimporta si el realm ya existe), cada servidor/cluster nuevo con un
    host distinto necesitaba el mismo paso manual — entrar al Admin Console y agregar ese host a
    mano — antes de poder loguearse ahí, algo fácil de saltear al copiar el `.env` de un lado a
    otro (en el servidor real donde se detectó esto, además, el JSON había quedado con una coma
    faltante al intentar agregar el host a mano directo en el archivo, lo que rompía el
    `--import-realm` por completo — ver el incidente en [`RUNBOOK.md`](operacion/RUNBOOK.md)). Se cambió a
    `redirectUris: ["*"]` / `webOrigins: ["*"]` — un valor especial que Keycloak reconoce como
    "cualquier URI/origen" — para que el mismo realm funcione sin edición manual sin importar la
    IP o el dominio del servidor. **Trade-off aceptado conscientemente, no ideal para un ambiente
    multi-tenant público real:** el riesgo que esto habilita es que un atacante registre SU
    PROPIA página en cualquier otro dominio y arme un link de login legítimo de PRISMA que
    redirija el `code` de autorización hacia esa página en vez de volver a la SPA real. Se
    considera aceptable acá porque (a) `prisma-frontend` es un client público sin secreto — nunca
    tuvo un secreto que proteger — y (b) usa PKCE (`S256`): sin el `code_verifier` original, que
    nunca sale del navegador que inició el login, ese `code` interceptado no alcanza para
    completar el intercambio por un token. Para un despliegue con un dominio fijo conocido de
    antemano (el caso real de producción, no de un ambiente de pruebas con IP variable), lo
    correcto es volver a una lista explícita de hosts en vez de `"*"`.

## Identidad de la sesión (a quién corresponde un token)

**Hallazgo (corregido).** `backend-core` buscaba la ficha de `prisma.users` por el correo del token,
y el realm dejaba que cada persona cambiara su correo y su nombre de usuario desde la consola de
cuenta de Keycloak, la API de cuenta o la pantalla «actualizar perfil», sin verificar el correo
nuevo. Quien pusiera en su cuenta el correo de una ficha que ninguna cuenta de Keycloak tuviera
(sin cuenta, o con otro correo en Keycloak) pasaba a ser esa ficha: un `ORG_RESPONSIBLE` que tomara
así la de un administrador podía darse `PRISMA_ADMIN`, y al ingresar la ficha quedaba vinculada a su
cuenta.

**Regla actual** (`CurrentUserService.userFor`, el único lugar donde se decide):

1. Manda la cuenta de Keycloak: si hay una ficha con ese `keycloak_id` (claim `sub`), es esa, diga
   lo que diga el correo del token. Si hubiera más de una, no se resuelve ninguna y queda en el log.
2. El correo solo sirve para llegar a una ficha **sin vincular** (la semilla antes de su primer
   ingreso, o altas anteriores al vínculo), y únicamente si el token trae `email_verified: true` y la
   ficha está habilitada. El vínculo se guarda en el primer ingreso (`LINK_KEYCLOAK_ACCOUNT` en la
   bitácora) y desde ahí no se reemplaza.
3. Una ficha vinculada a otra cuenta no se alcanza nunca por el correo.

**En Keycloak,** el correo y el nombre de usuario solo los edita un administrador: en el perfil de
usuario del realm, los permisos de edición de `email` y `username` son `["admin"]`. Está en
`infra/keycloak/realm-prisma.json` (entornos nuevos) y en los existentes se aplica con
`make auth-policy`. `editUsernameAllowed` sigue en `true` a propósito: con `false` Keycloak rechaza
también el cambio de correo que hace PRISMA cuando lo pide un administrador (verificado en 26.7).
Nombre y apellido siguen siendo editables.

**Sin Keycloak** (decodificador con `JWT_SECRET`, desarrollo y pruebas) rige la misma regla: el
token tiene que traer en `sub` el `keycloak_id` de la ficha, o corresponder a una ficha sin vincular
con `email` y `email_verified: true`.

**Al desplegar** conviene [revisar los vínculos](operacion/RUNBOOK.md#vínculo-entre-fichas-y-cuentas-de-keycloak):
quien tenga una ficha vinculada a una cuenta que ya no es la suya deja de poder usar la aplicación.

## Permisos de la sesión (roles y estado de la cuenta)

**Hallazgo (corregido).** Los permisos salían solo del token, que `backend-core` valida por firma y
sigue sirviendo hasta que vence (900 s en `realm-prisma.json`; revocar la sesión en Keycloak no lo
invalida). Con un token anterior al cambio: una cuenta deshabilitada o eliminada seguía usando la
API; un exadministrador podía cambiar el servidor de correo o dar de baja organizaciones; un auditor
reasignado como responsable podía dictaminar y observar su propia organización; y un usuario pasado a
visualizador seguía escribiendo.

**Regla actual.** El token se convierte en permisos en un solo lugar
(`config/StoredAccountAuthorities`, para los tokens de Keycloak y los del decodificador local), que
resuelve la ficha como indica [identidad de la sesión](#identidad-de-la-sesión-a-quién-corresponde-un-token)
y consulta la base en cada petición, sin caché entre peticiones:

| Ficha de quien pide | Permisos | Respuesta en lo que no es público |
|---|---|---|
| Habilitada | solo los roles que están **a la vez** en el token y en `prisma.user_roles` | la de siempre según rol y organización |
| Deshabilitada (vinculada a la cuenta) | ninguno | **401** `ACCOUNT_DISABLED` |
| No existe: eliminada, cuenta de Keycloak que PRISMA no conoce, vínculo que no corresponde o duplicado, o ficha sin vincular que no cumple las condiciones del correo (incluida la deshabilitada) | ninguno | **403** `ACCESS_DENIED` |

Todo endpoint que no sea público exige una ficha habilitada, también los que no piden ningún rol, y
un endpoint nuevo queda cubierto sin tocar nada. Son públicos `/actuator/**`, `/api/version` y la
documentación de la API, que responden igual cualquiera sea la cuenta.

- **Quitar** un rol, deshabilitar o eliminar vale desde la petición siguiente. **Sumar** un rol vale
  cuando el token se renueva con él.
- Un rol asignado solo en la consola de Keycloak **no concede nada**: los roles se administran desde
  PRISMA. Antes de desplegar en un entorno existente,
  [listar las diferencias](operacion/RUNBOOK.md#roles-de-keycloak-y-roles-guardados-en-prisma).
- Los controles propios de cada servicio (organización, conflicto de interés, gestión de usuarios)
  se mantienen y siguen decidiendo por lo guardado.
- **Alcance:** el control es de `backend-core`; no revoca la sesión en Keycloak. La interfaz arma
  menús y botones con los roles del token, así que hasta la renovación puede ofrecer una acción que
  la API ya rechaza.

## MFA (TOTP) obligatoria por rol

Los usuarios con rol `PRISMA_ADMIN` u `ORG_RESPONSIBLE` deben usar un segundo factor (TOTP: Google
Authenticator, Microsoft Authenticator, FreeOTP, etc.). Respalda el Marco de Ciberseguridad MCU 5.0
(controles de acceso con MFA, ver `docs/mcu-5.0/`).

**Cómo funciona** (todo en Keycloak, sin cambios en frontend ni backend):
- Flujo de login `browser-mfa-por-rol` (copia de `browser`) con un sub-flujo condicional por rol:
  si el usuario tiene el rol y **todavía no** tiene OTP, Keycloak le exige registrarlo con un QR en
  ese mismo login; si ya lo tiene, le pide el código de 6 dígitos (una sola vez, aunque tenga
  ambos roles). Los demás roles (`INTERNAL_EVALUATOR`, `AUDITOR`, `VIEWER`) siguen sin MFA
  obligatoria, aunque cualquiera puede activarla desde su cuenta de Keycloak.
- Excepción deliberada: `backend-core` valida la contraseña actual con *direct grant*
  (`KeycloakAdminClient.verifyPassword`, para el cambio de contraseña) y no puede enviar un
  código OTP, así que el cliente `prisma-backend` (confidencial, solo servidor) usa el flujo
  `direct-grant-sin-otp`. El resto del realm conserva el direct grant con OTP condicional.

**Estado:** la MFA está funcional y sus flujos de funcionamiento están validados: el registro del
TOTP con QR en el primer ingreso, el pedido del código en los ingresos siguientes y la
verificación de la contraseña actual por parte de `backend-core` (flujo `direct-grant-sin-otp`,
sin OTP). La MFA **no viene incluida en `realm-prisma.json`**: se activa ejecutando el script
`scripts/keycloak/enable-mfa.sh` (`make mfa-enable`) en cada ambiente, como se explica a
continuación. Mientras no se ejecute, el ambiente usa el flujo de login original de Keycloak y la
MFA no es exigida.

**Activar / consultar / desactivar** (idempotente; se corre en cada ambiente después del primer
arranque de Keycloak, porque `--import-realm` solo importa `realm-prisma.json` cuando el realm no
existe todavía):

```bash
make mfa-enable    # scripts/keycloak/enable-mfa.sh
make mfa-status    # flujo activo y qué usuarios con rol obligado ya registraron OTP
make mfa-disable   # vuelve al flujo "browser" original (los OTP ya registrados se conservan)
```

Por defecto cubre `PRISMA_ADMIN` y `ORG_RESPONSIBLE`; otros roles: `MFA_ROLES="PRISMA_ADMIN AUDITOR" make mfa-enable`.
Se pone `otpPolicyLookAheadWindow=1` (tolera ±30 s de desfase del reloj del teléfono). Se mantienen
SHA1 y 6 dígitos porque las apps autenticadoras más usadas no soportan otros parámetros.

**Recuperación** (el usuario perdió o cambió el teléfono): ver
[`RUNBOOK.md`](operacion/RUNBOOK.md#un-usuario-con-mfa-perdió-el-dispositivo-del-otp).

## Cierre de sesión por inactividad (RF-AUTH-06)

Control SF.4-6 del MCU 5.0. La web cierra la sesión cuando pasa el tiempo configurado sin actividad
en pantalla (30 minutos por defecto) y lo avisa antes (60 segundos), con la opción «Seguir
conectado». Lo configura `PRISMA_ADMIN` en «Configuración → Sesión» (`PUT /api/settings/session`).

- La actividad (puntero, teclado, rueda, tacto) se comparte entre las pestañas del mismo navegador.
  Durante el aviso final solo «Seguir conectado» extiende la sesión.
- Antes de cerrar se envía el autoguardado pendiente, se registra `SESSION_TIMEOUT` en la bitácora y
  se cierra la sesión en Keycloak. Sin conexión, la pantalla queda tapada hasta que vuelva. Lo que el
  servidor no confirme queda en el respaldo local del navegador.
- **Es un control del lado del cliente:** la API valida el JWT y no conoce la inactividad. Los
  límites que hace cumplir el servidor son los de Keycloak (`infra/keycloak/realm-prisma.json`).

| Ajuste del realm | Valor | Efecto sobre la web |
|---|---|---|
| `accessTokenLifespan` | 900 s | la web renueva el token mientras está abierta |
| `ssoSessionIdleTimeout` | 1800 s | con la página cerrada o el equipo suspendido, la sesión termina a los 30 minutos sin renovarse, aunque la inactividad configurada sea mayor |
| `ssoSessionMaxLifespan` | 36000 s | máximo de 10 horas desde el ingreso, que la actividad no extiende; la web avisa 15 minutos antes |

Una inactividad configurada por encima de 30 minutos solo se cumple con la página abierta y el equipo
encendido (el panel lo advierte). Si se cambian esos dos ajustes en Keycloak hay que actualizar sus
copias en `apps/frontend/src/utils/sessionPolicy.ts`, que la web no puede consultar; una prueba
verifica que coincidan con el JSON del realm.

Cuando Keycloak ya terminó la sesión (equipo suspendido o página cerrada más de 30 minutos, máximo de
10 horas) no queda `SESSION_TIMEOUT` ni `LOGOUT`: no hay un token válido con el que registrarlo. Si
la página seguía abierta, al volver a ingresar en la misma pestaña la web explica por qué se cerró.

## Registro de intentos de login fallidos

El login lo maneja Keycloak directamente (Authorization Code + PKCE) — `backend-core` nunca ve el
POST del formulario, así que no hay forma de enterarse de un intento fallido más que yendo a
buscarlo del lado de Keycloak. `LoginFailureAuditSyncService` sondea cada 15s (configurable,
`LOGIN_FAILURE_SYNC_INTERVAL_MS`) los eventos `LOGIN_ERROR` que Keycloak ya audita solo
(`eventsEnabled: true` en `infra/keycloak/realm-prisma.json`, más el rol `view-events` de
`realm-management` para el client `prisma-backend`) y los refleja en `audit.audit_logs` como
`LOGIN_FAILED` — visibles desde "Actividad del Sistema" sin entrar a la consola de Keycloak.

- Si el email intentado coincide con un usuario real, el intento queda vinculado a su
  organización (para que `ORG_RESPONSIBLE` lo vea, mismo aislamiento multi-tenant de siempre); si
  no coincide con nadie, sólo lo ve `PRISMA_ADMIN`.
- El watermark de sondeo es en memoria (no persistido): un reinicio de `backend-core` no reproduce
  el historial completo de fallos viejos, sólo los que ocurran de ahí en adelante — es una vista
  de actividad reciente, no el registro forense definitivo (que sigue íntegro del lado de Keycloak
  mientras dure `eventsExpiration`, 30 días por defecto).
- El **bloqueo** de la cuenta lo sigue haciendo Keycloak solo (`failureFactor`, ver la tabla de
  arriba) — este mecanismo sólo agrega visibilidad, no reemplaza ni reimplementa el lockout.

## Política de contraseñas (RF-AUTH-02)

| Regla | Regla del realm (`passwordPolicy`) |
|---|---|
| 12 caracteres como mínimo | `length(12)` |
| Con mayúscula, minúscula, número y símbolo | `upperCase(1)`, `lowerCase(1)`, `digits(1)`, `specialChars(1)` |
| Distinta del usuario y del email | `notUsername`, `notEmail` |
| Sin repetir las últimas 5, incluida la actual | `passwordHistory(5)` |
| Sin vencimiento periódico | no se usa `forceExpiredPasswordChange` |

- **Quién la hace cumplir:** el realm, en todos los caminos (alta con contraseña temporal, cambio en
  el primer ingreso, invitación, «¿Olvidaste tu contraseña?», restablecimiento por un administrador,
  «Mi cuenta» y la consola de Keycloak). `backend-core` (`PasswordPolicy`) y el frontend
  (`utils/password.ts`) repiten complejidad e igualdad con el email para avisar antes; el historial
  solo lo conoce Keycloak. «Mi cuenta» además rechaza que la nueva sea igual a la actual.
- **Las contraseñas existentes siguen valiendo** hasta el próximo cambio: no se bloquea el ingreso,
  no se pide cambiarlas y editar el resto de la ficha no las revisa. El historial se guarda desde que
  la política está aplicada (la contraseña vigente en ese momento ya cuenta).
- **Aplicación:** los ambientes nuevos la importan de `infra/keycloak/realm-prisma.json`; en los que
  ya existen hay que correr `make auth-policy`. `make auth-policy-status` muestra la diferencia.
- **Cuenta semilla:** la contraseña inicial es propia de cada instalación, ver abajo.

### Clave inicial de la cuenta semilla

Ningún archivo versionado contiene la contraseña de `admin@prisma.local`. `realm-prisma.json` trae el
marcador `${KEYCLOAK_SEED_ADMIN_PASSWORD}`, que Keycloak reemplaza **solo al importar el realm por
primera vez**, y la acción obligatoria `UPDATE_PASSWORD`.

- **Generación:** `scripts/ensure-seed-password.sh` (`make seed-password`) la genera al azar si la
  variable está vacía y la guarda en el `.env`, sin mostrarla. Lo corren solos `make up`, `up-core`,
  `mvp-up`, `prod-secrets`, `prod-up`, `deploy-cloudflare`, `swarm-deploy`, el workflow de despliegue
  y el job de E2E del CI. Antes de un `docker compose up` directo en una instalación nueva hay que
  correr `bash scripts/ensure-seed-password.sh`.
- **Dónde se lee:** `KEYCLOAK_SEED_ADMIN_PASSWORD` en el `.env` del equipo o servidor. Sirve para el
  primer ingreso, que obliga a elegir otra. Hasta entonces, los accesos por API con esa cuenta
  (`grant_type=password`) fallan con `Account is not fully set up`.
- **Si falta:** compose pasa un valor que no cumple la política, la importación falla y Keycloak no
  arranca (`invalidPasswordMin...Message` en su log). No queda una cuenta con contraseña conocida ni
  vacía. Se genera la clave y se vuelve a levantar. Lo mismo pasa con un valor puesto a mano que no
  cumpla la política.
- **Entornos existentes:** el realm no se reimporta, así que la cuenta conserva su contraseña y la
  variable no se usa (aunque los scripts la agreguen al `.env`).
- **Después del primer ingreso** el valor ya no sirve y se puede vaciar. Mientras esté definido
  también lo ve quien pueda inspeccionar el contenedor de Keycloak.
- **Historial:** la contraseña inicial anterior sigue en el historial del repositorio, que no se
  reescribe. Un entorno importado antes de este cambio cuya cuenta semilla todavía la tenga hay que
  asegurarlo a mano: ingresar y cambiarla.

## Enmascarado de datos sensibles en logs (RNF-10)

`backend-core` trae un `logback-spring.xml` propio cuyo appender de consola usa
`MaskingPatternLayout` (`uy.edu.prisma.config.MaskingPatternLayout`) en vez del `PatternLayout` de
Logback por defecto: antes de escribir cada línea, reemplaza por `***REDACTED***` cualquier valor
de `password`, `token`/`accessToken`/`refreshToken`/`secret`/`clientSecret` en formato JSON o
`clave=valor`, y cualquier credencial `Bearer <token>`. Es una red de contención a nivel de
logging, no un reemplazo de evitar loguear datos sensibles a propósito — sigue sin estar permitido
loguear explícitamente un objeto `User`/credenciales completas en el código.

## Aceptación de términos de uso y privacidad (RNF-PRV-02 y 03)

- **Qué se exige.** Todas las cuentas, incluida la del administrador inicial, aceptan en su siguiente
  ingreso y otra vez con cada versión nueva del texto. Sin aceptar solo se puede leer el texto o cerrar
  la sesión.
- **Dónde se controla.** En el backend (`AgreementGateFilter`, ver
  [`API.md`](arquitectura/API.md#términos-de-uso-y-privacidad--apiagreement)); la pantalla de la web es
  solo la forma de cumplirlo.
- **Qué queda registrado.** Una fila en `prisma.agreement_acceptances` por usuario y versión (id del
  usuario, versión, SHA-256 del texto y fecha) y una entrada `ACCEPT_AGREEMENT` en la bitácora, con la IP
  y el agente como cualquier otra acción.
- **Si se elimina el usuario**, la constancia se conserva: la tabla no tiene clave foránea, igual que la
  bitácora, y no cambia qué usuarios se pueden eliminar. No guarda nombre ni correo. Un usuario creado de
  nuevo con el mismo correo tiene otro id y vuelve a aceptar.
- **El texto** está versionado en el repositorio y se sirve sin sesión en `/terminos`, enlazado desde el
  ingreso (tema `prisma` de Keycloak) y desde todas las pantallas. Se muestra con un intérprete propio de
  Markdown que no genera HTML a partir del contenido (sin `v-html`) y solo admite enlaces `http`, `https`,
  `mailto` o rutas del sitio.

## Pentesting de caja negra (hallazgos y estado)

Batería de pruebas manuales contra el stack local corriendo (puertos expuestos, credenciales por
defecto, cabeceras, JWT, CORS, actuator). Reportado con fecha para que quede claro qué se probó
contra qué versión del código — un hallazgo "abierto" acá puede haberse corregido después si no
está tachado.

**Corregido a partir de este pentest:**
- Spoofing de IP en la bitácora (ítem 8 arriba).

**Abiertos — requieren una decisión explícita del equipo, no se tocaron automáticamente porque
implican rotar secretos/credenciales compartidas o tocar la topología de red del `docker-compose`:**
- Postgres, RustFS, Grafana, SonarQube y Keycloak (realm `master`) aceptan las credenciales de
  ejemplo que trae `.env.example` (las mismas en todos los ambientes que no son producción) —
  acceso total en cada caso. **No exponer esos ambientes más allá de una red de confianza.** En
  producción se generan al azar con `make prod-up` (ver [`Ambientes-Despliegue.md`](operacion/Ambientes-Despliegue.md#contraseñas-de-producción)).
- La mayoría de los servicios de `docker-compose.yml` publican en `0.0.0.0` (toda la red), no en
  `127.0.0.1` — amplifica el alcance de cada credencial débil a cualquiera en la misma LAN, no sólo
  la propia máquina. Ya publican solo en `127.0.0.1` backend-core y el puerto HTTP de Keycloak, y
  `docker-compose.cloudflare.yml` restringe el resto a la IP de la VPN (ver
  [`PUBLICACION-CLOUDFLARE.md`](operacion/PUBLICACION-CLOUDFLARE.md)).
- Métricas sin autenticar: Prometheus, cAdvisor, node/postgres/redis-exporter, y
  `/actuator/prometheus` de `backend-core` — exponen topología interna y patrones de tráfico.
- Ollama (puerto 11434) sin auth — cualquiera en red puede listar/descargar modelos o consumir
  cómputo.

**Verificado seguro (sin acción necesaria):** Elasticsearch y Redis exigen autenticación; JWT con
`alg=none` es rechazado (400) por el decodificador de Spring; `/actuator/env` y `/actuator/beans`
no están expuestos (sólo `health`/`info`/`metrics`/`prometheus`); `.env`/`.git` no los sirve
nginx; headers de seguridad presentes en el frontend (CSP, `X-Frame-Options`,
`X-Content-Type-Options`); los errores de `backend-core` no filtran stack traces; CORS no refleja
orígenes arbitrarios.

## Cifrado en reposo (RNF-08)

**Qué cifra la aplicación hoy:** las contraseñas de usuario no se guardan en texto plano ni
cifradas de forma reversible -- se guardan como hash Argon2id (`PasswordHasher`,
`users.password_hash`), que es la práctica correcta para contraseñas (un hash de un solo sentido
es preferible a un cifrado reversible, incluso si la clave de cifrado se filtrara). Revisamos el
resto de las entidades de `backend-core` y no encontramos ninguna otra columna con datos sensibles
en texto plano: la configuración SMTP (incluida su contraseña) no se persiste en la base de PRISMA,
se guarda directamente en Keycloak (`EmailSettingsService` delega en `KeycloakAdminClient`); la
contraseña SMTP de las alertas tampoco va a la base (`alert_settings` solo guarda `password_set`):
queda en un archivo de permisos restringidos dentro del volumen de configuración de Alertmanager; las
credenciales reales de los usuarios tampoco viven en esta base, Keycloak es el único *identity
provider*. Por eso no se agregó cifrado de columnas vía `pgcrypto` u otro mecanismo: no hay ningún
dato en texto plano en Postgres que lo necesite hoy. Si en el futuro se agrega una columna
genuinamente sensible (un token de API de terceros, por ejemplo), ese es el momento de evaluar
`pgcrypto` para esa columna puntual.

**Qué queda fuera del alcance del código de la app -- responsabilidad del operador del host:**
el cifrado "en reposo" en el sentido de at-rest encryption de disco (que protege los datos si
alguien roba el disco físico o una copia del volumen) no se puede activar desde dentro de un
contenedor Docker: Postgres y RustFS escriben a los volúmenes `prisma-postgres-data` y
`prisma-rustfs-data`, que son carpetas del sistema de archivos del host. Cifrarlos es una decisión
de infraestructura, no de la aplicación. Para el target de producción real de este proyecto
(servidor Linux con Docker Engine, ver [`Ambientes-Despliegue.md`](operacion/Ambientes-Despliegue.md)), la
recomendación es:

1. Cifrar la partición/disco donde vive el `docker volume` de Postgres y RustFS con LUKS
   (`dm-crypt`), *antes* de desplegar: `cryptsetup luksFormat /dev/sdX && cryptsetup luksOpen
   /dev/sdX prisma_data && mkfs.ext4 /dev/mapper/prisma_data`, montarlo en el punto donde Docker
   guarda sus volúmenes (o usar `docker volume create --opt device=/dev/mapper/prisma_data`), y
   agregar la entrada correspondiente a `/etc/crypttab` con la clave en un dispositivo o gestor de
   secretos aparte del propio disco (si la clave vive en el mismo disco sin cifrar, el cifrado no
   protege contra el robo físico del equipo completo).
2. Si el servidor es una VM de un proveedor cloud en lugar de hardware propio, usar en su lugar el
   cifrado de disco nativo del proveedor (todos los principales lo ofrecen por defecto o con un
   flag al crear el volumen) en vez de LUKS manual -- es equivalente en protección y evita
   gestionar la clave vos mismo.

**RustFS y cifrado server-side (SSE):** RustFS expone una API compatible con S3, protocolo que sí
define SSE-S3/SSE-C, pero no encontramos en este repo (ni en la imagen `rustfs/rustfs:1.0.3` que
ya se usa) evidencia de que la implementación de RustFS soporte SSE -- no hay variables de entorno
ni documentación propia al respecto. No se agregó ninguna configuración de SSE para no declarar
algo que no está verificado: si RustFS lo soporta en una versión más nueva, es preferible
confirmarlo contra la documentación oficial del proyecto antes de activarlo, en vez de asumirlo. La
mitigación real disponible hoy es el cifrado de volumen del punto anterior, que cubre tanto a
Postgres como a RustFS por igual.

## Vulnerabilidades conocidas en dependencias (excepciones aceptadas)

Trivy (jobs `trivy-fs` y `trivy-images` de `security.yml`, `CRITICAL,HIGH` con `ignore-unfixed`)
detecta tres CVEs con fix disponible que **no se corrigen todavía** porque el fix es un salto de
versión mayor. Están aceptados y justificados en [`.trivyignore`](../.trivyignore), que es la
fuente de verdad (la justificación completa y el seguimiento están ahí); el CI los respeta y los
jobs de Trivy pasan.

| Imagen | Dependencia | CVE | Severidad | Instalada | Corregida en | Por qué no se corrige ya |
|---|---|---|---|---|---|---|
| backend-core | `spring-webmvc` | CVE-2026-47884 (RCE por limitación de ruta en `XsltView`) | CRÍTICA | 6.2.19 | 7.0.9 | El fix existe solo en Spring Framework 7 (exige Spring Boot 4); no se usa `XsltView` |
| backend-core | `spring-webmvc` | CVE-2026-47890 (corrupción de stream en SSE con vistas) | CRÍTICA | 6.2.19 | 7.0.9 | Ídem; no se usan vistas con SSE (API REST con JSON) |
| backend-ai | `langchain-core` | CVE-2026-34070 (path traversal en `load_prompt`) | ALTA | 0.3.86 | 1.2.22 | Pasar a LangChain 1.x es un cambio de API mayor que puede romper el pipeline RAG; no se usa `load_prompt` |

**Seguimiento:** migrar a Spring Boot 4 y a LangChain 1.x en tareas aparte. La excepción de Spring se
revisa cada mes (próxima revisión: 2026-11-30) o antes si aparece un 6.2.x con el fix. Cada fila se
borra de acá y de `.trivyignore` cuando su versión corregida esté desplegada.

**Al escanear en local**, usar el mismo archivo (`--ignorefile .trivyignore`); sin él, Trivy
informa estos tres como fallos aunque el CI los dé por aceptados.

## Cumplimiento MCU 5.0

PRISMA implementa los controles necesarios para ser AUDITADA por sí misma:
- Registro de accesos y acciones sensibles (`audit.audit_logs`).
- Segregación de entornos (local / dev / staging / prod, ver `README.md` → Ambientes).
- Backup y restore documentados (`make backup` / `make restore`, ver [`RUNBOOK.md`](operacion/RUNBOOK.md)).
- Análisis periódico de vulnerabilidades (`security.yml`, semanal).

## Reportar una vulnerabilidad

Este es un proyecto académico (ver `docs/proyecto/Proyecto.md`), sin un programa de bug bounty ni un canal
de disclosure formal. Si encontrás algo, abrí un issue privado o contactá directamente a los
integrantes listados en el `README.md` — evitá publicar detalles de una vulnerabilidad explotable
en un issue público del repo.
