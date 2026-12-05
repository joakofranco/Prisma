# 📘 Referencia de API

Cada backend expone su propia especificación **OpenAPI 3.1** en runtime — para el schema completo,
tipado y probar requests interactivamente, usá eso, no este documento:

| Servicio | Swagger UI | Esquema JSON |
| :--- | :--- | :--- |
| **Backend Core** | http://localhost:8081/swagger-ui | http://localhost:8081/v3/api-docs |
| **Backend AI** | http://localhost:8000/docs | http://localhost:8000/openapi.json |

Este documento es el mapa rápido — qué endpoint existe, qué rol lo puede llamar y con qué
restricción de negocio — para no tener que levantar el stack ni bucear el código sólo para saber
si algo existe. Los DTOs completos (todos los campos, cuáles son opcionales) están en
`apps/backend-core/src/main/java/uy/edu/prisma/web/dto/Dto.java` — un único archivo con todos los
`record`s, ver [`Codigo.md`](Codigo.md#web--capa-rest) sobre por qué está así.

## Autenticación

Todos los endpoints de `backend-core` (salvo `/actuator/**`, `/swagger-ui/**`, `/api/version` y `GET /api/agreement`) requieren un JWT de
Keycloak: `Authorization: Bearer <token>`. El token se obtiene vía el flujo normal de Keycloak
(la SPA usa `keycloak-js` con PKCE); para probar por API directo, ver el flujo ROPC documentado en
[`Testing.md`](../desarrollo/Testing.md#obtener-un-token-para-probar-la-api-a-mano).

La ficha de usuario de la sesión es la vinculada a la cuenta de Keycloak del token (`sub`); el correo
solo vale, si viene verificado, para una ficha todavía sin vincular
([detalle](../SECURITY.md#identidad-de-la-sesión-a-quién-corresponde-un-token)).

Además del token, hace falta una ficha **habilitada**, incluso en los endpoints que dicen «cualquiera
autenticado». Los roles de las tablas se conceden solo si están **a la vez** en el token y guardados
en `prisma.users`: quitar un rol vale desde la petición siguiente y sumarlo, al renovarse el token.
Un token válido de una cuenta deshabilitada recibe **401** (`ACCOUNT_DISABLED`) y uno que no
corresponde a ninguna ficha, **403** (`ACCESS_DENIED`)
([detalle](../SECURITY.md#permisos-de-la-sesión-roles-y-estado-de-la-cuenta)).

Por último, la cuenta tiene que haber **aceptado la versión vigente de los términos de uso y la
política de privacidad**; si no, la API responde `403` con `code: AGREEMENT_REQUIRED` (ver
[Términos de uso y privacidad](#términos-de-uso-y-privacidad--apiagreement)). Vale también para quien
prueba la API a mano.

Los endpoints de `backend-ai` (`/api/v1/rag/*`, `/api/v1/evidence/*`) no los llama la SPA — sólo
`backend-core`, autenticado con el header interno `X-Internal-Api-Key` (`AI_INTERNAL_API_KEY`).
Llamarlos sin ese header da `401`.

`backend-core` no espera para siempre a `backend-ai` (RF-EVI-13): conexión 3 s (`AI_CONNECT_TIMEOUT`),
lectura 60 s para la ingesta y las citas (`AI_READ_TIMEOUT`) y 300 s para la guía de mejora, que
genera con el LLM y con documentos largos en CPU puede tardar minutos (`AI_GUIDE_READ_TIMEOUT`).
La guía corre como **trabajo asíncrono** (ver [`/api/ai/jobs`](#trabajos-de-ia--apiaijobs)), así que
ese timeout no depende del frontend, de nginx ni de Cloudflare. Si se agotan o `backend-ai` está
caído, la evidencia se guarda igual con `aiIndexed = false` y se puede reintentar con
`POST /api/evidence/{id}/index` («Analizar con IA»), sin volver a subirla.

## Convención de errores

Todos los errores de `backend-core` devuelven el mismo shape (`GlobalExceptionHandler`):

```json
{ "message": "Descripción en español", "code": "CODIGO_MAQUINA", "details": {} }
```

| HTTP | `code` | Cuándo |
|---|---|---|
| 400 | `INVALID_REQUEST` | Regla de negocio violada (ej. transición de estado inválida, evaluación no editable) |
| 400 | `VALIDATION_ERROR` | Bean Validation falló — `details` trae el mapa campo → mensajes |
| 401 | `ACCOUNT_DISABLED` | Token válido de una cuenta deshabilitada (un token inválido o vencido recibe `401` sin cuerpo) |
| 403 | `ACCESS_DENIED` | Rol sin permiso (en el token o en la ficha), token sin ficha de usuario, o `CurrentUserService.assertOrganizationAccess` rechazó por tenant |
| 403 | `AGREEMENT_REQUIRED` | La cuenta no aceptó la versión vigente de los términos |
| 404 | `NOT_FOUND` | El recurso no existe |
| 409 | `CONFLICT` | Ej. email duplicado al crear un usuario |

> **Nota de orden de evaluación:** en un endpoint con `@PreAuthorize` + `@Valid` (p.ej.
> `POST /api/catalog/import`), Spring resuelve la validación del body **antes** de evaluar el rol
> — un llamado sin permiso con un body inválido recibe `400` con el detalle de validación en vez
> del `403` esperado. No es un bypass de autorización (con un body válido, el mismo rol sin
> permiso sí recibe `403`), pero es una particularidad conocida y sin corregir — ver
> [`CONTRIBUTING.md`](../CONTRIBUTING.md) si te encontrás con esto.

## Organizaciones — `/api/organizations`

| Método | Path | Rol | Notas |
|---|---|---|---|
| GET | `/` | cualquiera autenticado | `PRISMA_ADMIN` ve todas; `AUDITOR` sólo las que audita; el resto sólo la propia (paginado, `page` 1-indexed). `?search=` busca en el nombre y en el identificador, sin distinguir mayúsculas, tildes ni puntos; en el identificador además ignora guiones y espacios (`1.234.567-8`, `1234567-8` y `12345678` son lo mismo) |
| GET | `/{id}` | cualquiera autenticado | 403 si la organización no es la propia (ni auditada, salvo `PRISMA_ADMIN`) |
| POST | `/` | `PRISMA_ADMIN` | `{name, identifier?, identifierIsRut?, sector?, size?, responsibleId?}` — `sector` admite `Público`, `Privado`, `Mixto`, `Tecnología`, `Financiero`, `Salud`, `Educación` u `Otro`, y `size` `Micro`, `Pequeña`, `Mediana` o `Grande`; omitidos o en blanco quedan en `NULL`. Las variantes sin tildes o ñ, con otras mayúsculas o espacios en los extremos se guardan con el valor de la lista; cualquier otro valor se rechaza (400, en `details.sector` o `details.size`), salvo que en un `PUT` sea exactamente el que la organización ya tenía guardado. `identifier` es **opcional** (RUT u otro identificador); en blanco se normaliza a `NULL`. Con `identifierIsRut: true` el backend valida el RUT uruguayo (12 dígitos `AA-BBBBBB-001-D`, dígito verificador módulo 11) y lo guarda normalizado; sin la marca exige al menos 8 caracteres (máximo 20). Siempre se rechaza (409) un identificador ya usado por otra organización, comparando sin puntos, guiones ni espacios, sea o no un RUT. Los errores vienen en `details.identifier` (400 inválido, 409 duplicado). La respuesta trae `identifier` e `identifierIsRut` |
| PUT | `/{id}` | `PRISMA_ADMIN` | mismo shape que POST |
| DELETE | `/{id}` | `PRISMA_ADMIN` | **Baja lógica** (`enabled=false`), no borra la fila — preserva histórico de evaluaciones/usuarios |
| PUT | `/{id}/enable` | `PRISMA_ADMIN` | reactiva una organización dada de baja. No rehabilita a sus usuarios: la respuesta trae `disabledUsers`, la cantidad que sigue deshabilitada |

> **El perfil comunitario no es un atributo de la organización.** Estos endpoints no reciben ni
> devuelven un perfil: se elige **por evaluación**, al crearla (`communityProfileId` en
> `POST /api/evaluations`) y se puede cambiar después con `PATCH /api/evaluations/{id}/profile`
> (sujeto a las reglas de `EvaluationService.changeProfile`).

## Usuarios — `/api/users`

Las operaciones que modifican usuarios exigen además, en el propio servicio, que la ficha de quien
pide tenga guardado `PRISMA_ADMIN`, o `ORG_RESPONSIBLE` **con una organización**
(`POST /{id}/unlock`: solo `PRISMA_ADMIN`). Si no, responden **403** (`ACCESS_DENIED`) sin hacer
cambios. Un rol quitado o una cuenta deshabilitada ya los rechaza el
[control central](#autenticación).

| Método | Path | Rol | Notas |
|---|---|---|---|
| GET | `/` | cualquiera autenticado | mismo criterio de scoping que Organizaciones (por tenant/auditadas/todas). `?search=` busca en el email, en «Nombre Apellido» y en el nombre de cualquiera de sus organizaciones, sin distinguir mayúsculas, tildes ni puntos (`ana.perez` y `anaperez` coinciden). Cada usuario trae `locked` (`true` = su cuenta está bloqueada por intentos fallidos ahora; `false` = no; `null` = sin cuenta en Keycloak o Keycloak no respondió) y `lockedUntil` (hasta cuándo, solo si `locked`). También `systemAccount` (es la cuenta semilla `admin@prisma.local`) y `ownAccount` (es la cuenta de quien consulta; el `id` de la ficha no es el `sub` del token) |
| GET | `/{id}` | cualquiera autenticado | un usuario siempre puede ver su propia ficha aunque esté fuera de su tenant |
| POST | `/` | `PRISMA_ADMIN`, `ORG_RESPONSIBLE` | `{email, firstName, lastName, organizationIds?, roles[], password, enabled?}` — provisiona la cuenta en Keycloak (sin `password` no puede loguearse nunca). `organizationIds` es la membresía M:N usuario↔organización y su cantidad depende del rol: `ORG_RESPONSIBLE`/`VIEWER` exactamente **1**, `AUDITOR` **≥1**, `INTERNAL_EVALUATOR` cualquier cantidad (con **0** es un evaluador *general* que accede a todas las organizaciones), `PRISMA_ADMIN` ninguna (global; si lo tiene, no se validan los demás roles). Incumplirlo → **400**. `ORG_RESPONSIBLE` y `AUDITOR` no se combinan: pedir ambos → **409**, lo pida quien lo pida y aunque incluya `PRISMA_ADMIN`. `ORG_RESPONSIBLE`: solo puede asignar su propia organización (**403** si pide otra u otorga `PRISMA_ADMIN` o `AUDITOR`: auditores solo los crea `PRISMA_ADMIN`) y nunca crea evaluadores generales. En `PUT`, `organizationIds` omitido = sin cambios y `[]` = quitarle todas (solo `PRISMA_ADMIN` las cambia). `enabled` es opcional, `true` si se omite |
| PUT | `/{id}` | `PRISMA_ADMIN`, `ORG_RESPONSIBLE` | mismo shape; si trae `password`, la resetea (permanente) también en Keycloak. `enabled: false` **deshabilita** al usuario (sincronizado a Keycloak: no puede autenticarse) sin borrarlo — conserva historial, a diferencia de `DELETE`; `enabled` ausente/`null` deja el estado como estaba. **400** si se intenta deshabilitar la propia cuenta o al administrador global sembrado. **409** si la edición deja con `ORG_RESPONSIBLE` y `AUDITOR` a quien no tenía ambos; quien ya los tiene se edita con normalidad (repitiéndolos en `roles`). Los datos del administrador global sembrado solo los edita su propia cuenta (**400** para cualquier otra), y ni ella puede cambiar su correo ni quitarse el rol `PRISMA_ADMIN` (**400**). `ORG_RESPONSIBLE`: **403** si el usuario destino no es de su organización, si intenta reubicarlo en otra, si intenta otorgar `PRISMA_ADMIN`, o si el usuario destino tiene `PRISMA_ADMIN` (no puede modificar nada de esa cuenta, sea cual sea el body). **403** si agrega `INTERNAL_EVALUATOR` a su propia cuenta (conservarlo o quitárselo se acepta; a otros usuarios se lo puede dar). También **403** si agrega o quita el rol `AUDITOR` (a cualquiera, incluido él mismo; `roles` omitido o `[]` sobre un auditor cuenta como quitarlo), o si cambia el correo o la contraseña de un usuario que lo tiene; los demás datos de un auditor se editan como siempre (el body debe repetir `AUDITOR` en `roles`), salvo su estado: **403** si cambia `enabled` de un usuario que tiene `AUDITOR` (habilitar o deshabilitar auditores es solo de `PRISMA_ADMIN`; mandar el mismo valor u omitirlo se acepta) |
| DELETE | `/{id}` | `PRISMA_ADMIN`, `ORG_RESPONSIBLE` | **rechaza con 400** si el `id` es el del usuario autenticado actual, o el del administrador global sembrado (`b0000000-0000-0000-0000-000000000001`); `ORG_RESPONSIBLE` además recibe **403** si el usuario destino no es de su organización o tiene `PRISMA_ADMIN` o `AUDITOR` (a un auditor solo lo elimina `PRISMA_ADMIN`). **409** si alguna fila lo referencia (evaluaciones creadas o aprobadas, respuestas, comentarios de subcategoría, comentarios propios del Responsable, evidencias, observaciones, dictámenes, marcas «para revisar», decisiones sobre citas o sobre sugerencias de control, organización a su cargo): corresponde deshabilitarlo. La cuenta de Keycloak se borra recién después de confirmada la baja en la base, así que un borrado fallido no deja la ficha sin cuenta de acceso — ver [`SECURITY.md`](../SECURITY.md) |
| POST | `/invitations` | `PRISMA_ADMIN`, `ORG_RESPONSIBLE` | alta por invitación: crea la cuenta sin contraseña y Keycloak envía un correo para verificar el email y definirla. El rol es siempre `INTERNAL_EVALUATOR` (no se puede invitar a un auditor ni a un responsable, así que tampoco la combinación de ambos); mismas reglas de organizaciones que `POST /` |
| GET | `/invitations/availability` | `PRISMA_ADMIN`, `ORG_RESPONSIBLE` | indica si se pueden enviar invitaciones (requiere el correo de Keycloak configurado) |
| POST | `/{id}/invitation/resend` | `PRISMA_ADMIN`, `ORG_RESPONSIBLE` | reenvía el correo de invitación a un usuario que todavía no la completó. `ORG_RESPONSIBLE`: **403** si el usuario destino no es de su organización o tiene `PRISMA_ADMIN` |
| POST | `/{id}/unlock` | `PRISMA_ADMIN` | desbloquea una cuenta bloqueada por intentos fallidos de inicio de sesión |

## Cuenta propia — `/api/account`

| Método | Path | Rol | Notas |
|---|---|---|---|
| PUT | `/profile` | cualquier rol autenticado | `{firstName, lastName}` — corrige el nombre de la cuenta propia (local + Keycloak); no incluye email |
| PUT | `/password` | cualquier rol autenticado | `{currentPassword, newPassword}` — valida la actual contra Keycloak antes de aceptar la nueva. **400** si `newPassword` no cumple la [política de contraseñas](../SECURITY.md#política-de-contraseñas-rf-auth-02) (12 caracteres con mayúscula, minúscula, número y símbolo), es igual a la actual o al email, o repite una de las últimas 5. La misma política (salvo «igual a la actual») rige para `password` en `POST` y `PUT /api/users` |
| POST | `/session-event` | cualquier rol autenticado | `{event}`, `event` ∈ `LOGIN`/`LOGOUT`/`SESSION_TIMEOUT` — el login/logout en sí lo maneja Keycloak directamente (`backend-core` nunca ve ese POST); esto es lo que el frontend llama justo después de autenticarse (una vez por pestaña), justo antes de desloguear y, con `SESSION_TIMEOUT`, antes de cerrar la sesión por inactividad, para que quede una entrada en la bitácora (`GET /api/audit-logs`) |

## Términos de uso y privacidad — `/api/agreement`

| Método | Path | Rol | Notas |
|---|---|---|---|
| GET | `/` | **público** (se lee antes de ingresar) | `{version, status, preliminary, content}`; `content` es Markdown. `status` es `preliminar` o `aprobado` |
| GET | `/status` | cualquier sesión autenticada | `{version, status, accepted, acceptedAt}` del usuario actual frente a la versión vigente |
| POST | `/acceptance` | cualquier sesión autenticada | `{version}`: la versión que la persona leyó. **409** si ya no es la vigente; **400** si falta (un token sin ficha de usuario recibe **403** `ACCESS_DENIED`). Repetirla no cambia la fecha ni vuelve a escribir en la bitácora. Registra `ACCEPT_AGREEMENT` |

**Bloqueo sin aceptación (RNF-PRV-03).** Un filtro de seguridad (`AgreementGateFilter`) rechaza con
`403 AGREEMENT_REQUIRED` toda petición autenticada de una cuenta que no aceptó la versión vigente,
cualquiera sea su rol. La ficha es la misma que decide los permisos (por `sub`; ver
[Autenticación](#autenticación)). Una cuenta deshabilitada o un token sin ficha no llegan a este
control: reciben `401 ACCOUNT_DISABLED` o `403 ACCESS_DENIED`. Deniega por defecto: un endpoint nuevo
queda cubierto sin hacer nada. Las únicas excepciones son:

- `GET /api/agreement`, `GET /api/agreement/status` y `POST /api/agreement/acceptance`;
- `GET /api/version`;
- `GET /api/settings/session` y `POST /api/account/session-event` (sesión: inactividad, ingreso y cierre);
- lo que ya es público sin token: `/actuator/**`, `/swagger-ui/**` y `/api/v1/docs/**`.

`backend-ai` no llama a `backend-core`, y las tareas programadas y la cola de IA no pasan por HTTP, así
que no les afecta. Sí les afecta a los scripts que usan la API con el token de un usuario (por ejemplo,
los de [performance](../desarrollo/PERFORMANCE.md)): esa cuenta tiene que haber aceptado.

## Catálogo MCU 5.0 — `/api/catalog`

| Método | Path | Rol | Notas |
|---|---|---|---|
| GET | `/versions` | cualquiera autenticado | lista de versiones cargadas (ej. `["5.0"]`) |
| GET | `/{version}` | cualquiera autenticado | árbol completo función→categoría→subcategoría→requisito→control; `?profileId=` acota a un perfil comunitario |
| POST | `/import` | `PRISMA_ADMIN` | da de alta una versión nueva completa (JSON con el árbol armado); afecta a toda la plataforma |
| DELETE | `/{version}` | `PRISMA_ADMIN` | — |
| GET | `/{version}/controls` | cualquiera autenticado | lista plana de los controles de la versión (`id`, `code`, `description`, `targetLevel`, requisito y dominio) |
| GET | `/{version}/guide` | `PRISMA_ADMIN` | resumen de la guía de interpretación de controles de la versión |
| GET | `/{version}/guide/items` | `PRISMA_ADMIN` | guía de interpretación, control por control |
| GET | `/{version}/guide/export` | `PRISMA_ADMIN` | exporta la guía en CSV |
| POST | `/{version}/guide` (multipart) | `PRISMA_ADMIN` | importa la guía desde un CSV (`file`) |
| PUT | `/controls/{controlId}/guide` | `PRISMA_ADMIN` | guarda la guía de un control |
| POST | `/guide/delete` | `PRISMA_ADMIN` | borra las guías de los controles indicados |

## Perfiles comunitarios — `/api/community-profiles`

| Método | Path | Rol | Notas |
|---|---|---|---|
| GET | `/` | cualquiera autenticado | catálogo de referencia compartido, no por tenant. Cada perfil trae `locked` e `inUse` |
| GET | `/{id}` | cualquiera autenticado | incluye `controlIds` (el resumen de la lista no), `locked` e `inUse` |
| POST | `/` | `PRISMA_ADMIN` | `controlIds` no puede ser vacío |
| PUT | `/{id}` | `PRISMA_ADMIN` | si lo usa alguna evaluación (`inUse`), `catalogVersion` debe venir igual; con el perfil bloqueado solo admite cambiar `description`: `name`, `catalogVersion` y `controlIds` deben venir iguales (409 si no) |
| DELETE | `/{id}` | `PRISMA_ADMIN` | 409 si está bloqueado; 400 si lo usa cualquier otra evaluación |

**Versión de catálogo de un perfil en uso (`inUse`).** Con cualquier evaluación que lo use, en el estado que sea,
cambiar `catalogVersion` se rechaza (409, en `details.catalogVersion`): la evaluación conserva su versión y quedaría con
un perfil de otra. Para otra versión se crea un perfil nuevo. Crear una evaluación con el perfil o asignárselo se
serializa con la edición. Los desajustes que ya existieran en la base no se corrigen solos.

**Perfil bloqueado (`locked`).** Lo está el perfil que usa al menos una evaluación `APPROVED`, o `ARCHIVED` después de
haber sido aprobada (el mismo criterio que habilita el reporte final). El objetivo y la brecha se calculan al leer (ver
«Nivel objetivo y brecha»), así que cambiar sus controles o su nombre cambiaría los reportes de esa evaluación. Una
evaluación aprobada solo puede pasar a `ARCHIVED` y no admite cambio de perfil, por lo que el bloqueo no se levanta
desde la aplicación. Para modificarlo se crea otro perfil (en la pantalla, «Nuevo Perfil» y «Partir de un perfil
existente»). El bloqueo alcanza también a las evaluaciones sin aprobar que usan ese perfil: siguen igual, pero ya no se
les puede cambiar su definición. La aprobación y la edición o el borrado del perfil se serializan con un bloqueo de
fila. La regla es de la aplicación: no la imponen restricciones de la base ante SQL ejecutado a mano o migraciones.

## Evaluaciones — `/api/evaluations`

| Método | Path | Rol | Notas |
|---|---|---|---|
| GET | `/` | cualquiera autenticado | filtros `?status=` / `?organizationId=`, scoping por tenant/auditadas/todas. Cada evaluación trae `auditConflict` (`true` si el usuario que consulta no puede auditarla por [conflicto de interés](#conflicto-de-interés-del-auditor)); `assignedAuditorNames` no incluye a quien tiene conflicto con esa organización |
| GET | `/{id}` | cualquiera autenticado | 403 fuera de tenant/organizaciones auditadas |
| POST | `/` | `PRISMA_ADMIN`, `ORG_RESPONSIBLE`, `INTERNAL_EVALUATOR` | `{name, organizationId, catalogVersion, communityProfileId?}` — nace en `DRAFT`. Solo en una organización a la que el usuario accede (403 en otra; el evaluador general, sin organizaciones asignadas, accede a todas) |
| PATCH | `/{id}/status` | `PRISMA_ADMIN`, `ORG_RESPONSIBLE`, `INTERNAL_EVALUATOR`, `AUDITOR` | `{status}` — **valida la transición** (tabla de estados válidos) y **qué rol puede dispararla**, no sólo que el rol pueda llamar al endpoint. Ver el ciclo de vida completo en el `README.md` y el detalle de reglas en [`Codigo.md`](Codigo.md) |
| DELETE | `/{id}` | `PRISMA_ADMIN`, `ORG_RESPONSIBLE` | solo evaluaciones sin datos (`409` si tiene). Quien no es administrador ni evaluador interno tampoco puede eliminar una con comentarios que no escribió (del evaluador o de otro responsable); `/deletable` aplica la misma regla |
| GET | `/{id}/responses` | cualquiera autenticado (con acceso a la organización) | — |
| POST | `/{id}/save` | `PRISMA_ADMIN`, `INTERNAL_EVALUATOR` | guardado por lote de respuestas y comentarios (RF-EVA-07); ver «Guardado de la autoevaluación» abajo. **Rechaza con 400** si la evaluación no está en `DRAFT`/`IN_PROGRESS`/`RETURNED` |
| POST | `/{id}/responses` | `PRISMA_ADMIN`, `INTERNAL_EVALUATOR` | `{controlId, compliant, observations?}` — equivale a un guardado manual de una sola respuesta; **rechaza con 400** si la evaluación no está en `DRAFT`/`IN_PROGRESS`/`RETURNED` (`Evaluation.isSelfAssessmentEditable()`) |
| GET | `/{id}/results` | cualquiera autenticado | resultados de madurez ya calculados (vacío si nunca se calculó). Cada fila trae además `nextLevel` (próximo nivel con controles del perfil pendientes, `null` si no hay brecha accionable) y `missingControls` (controles del perfil de nivel ≤ `nextLevel` sin respuesta «cumple», con `status` `NON_COMPLIANT` o `UNANSWERED`), calculados al vuelo con las respuestas actuales (RF-CALC-07). `targetLevel` y `gap` dependen del perfil de la evaluación (ver «Nivel objetivo y brecha», debajo de esta tabla): `null` en ambos significa «No exigido». `nextLevel` nunca supera el objetivo |
| GET | `/{id}/overview` | cualquiera autenticado (con acceso a la organización) | RF-EVA-04: estructura de la evaluación (función > categoría > subcategoría) podada al perfil comunitario de la evaluación, con descripción, requisitos MCU, controles por nivel (1-4) y `priority` (`ALTA`/`MEDIA`/`BAJA`, o `null`) de cada subcategoría. La prioridad se deriva de los perfiles oficiales del catálogo: `ALTA` si la subcategoría está en el perfil Básico, `MEDIA` si solo llega al Estándar, `BAJA` si solo llega al Avanzado; `null` si esos perfiles no existen. Sin perfil en la evaluación muestra el catálogo completo |
| POST | `/{id}/calculate` | `PRISMA_ADMIN`, `INTERNAL_EVALUATOR` | recalcula madurez/brechas — idempotente, pisa el cálculo anterior |
| PATCH | `/{id}/profile` | `PRISMA_ADMIN`, `ORG_RESPONSIBLE`, `INTERNAL_EVALUATOR` | `{communityProfileId}` — cambia el perfil comunitario mientras la evaluación no comenzó; `null` vuelve al catálogo completo. Mismo límite por organización que `POST /` |
| GET | `/deletable` | `PRISMA_ADMIN`, `ORG_RESPONSIBLE` | `?ids=` — de los ids pedidos, los de las evaluaciones que se pueden eliminar ahora (accesibles y sin datos asociados) |
| GET | `/{id}/subcategory-comments` | cualquiera autenticado (con acceso a la organización) | comentarios por subcategoría de la evaluación: `[{subcategoryId, comment, updatedBy, updatedByName, updatedAt}]` (`updatedByName`: nombre y apellido del autor, `null` si no se conoce) |
| GET | `/{id}/response-observations` | cualquiera autenticado (con acceso a la organización) | observaciones por control cargadas al responder: `[{controlId, observations, authorName, writtenAt}]`, solo controles con texto; ver «Anotaciones del evaluador» abajo |
| PUT | `/{id}/subcategory-comments/{subcategoryId}` | `PRISMA_ADMIN`, `INTERNAL_EVALUATOR` | `{comment}` (hasta 5000 caracteres); vacío lo elimina. Equivale a un guardado manual de un solo comentario |
| GET | `/{id}/org-comments` | cualquiera autenticado (con acceso a la organización) | comentarios propios del Responsable de Organización: `[{id, controlId, subcategoryId, comment, authorName, createdAt, updatedAt, mine}]`; ver «Comentarios del responsable» abajo |
| POST | `/{id}/org-comments` | `ORG_RESPONSIBLE` | `{controlId | subcategoryId, comment}` (exactamente un destino; texto de 1 a 5000 caracteres). Responde `201` |
| PUT, DELETE | `/{id}/org-comments/{commentId}` | `ORG_RESPONSIBLE`, solo el autor | `{comment}` en el `PUT`. `403` si el comentario es de otra persona; `404` si no es de esa evaluación |
| GET | `/{id}/audit-trail` | cualquiera autenticado (con acceso a la organización) | historial de ciclos de auditoría de la evaluación (RF-AUD-10) |
| GET | `/{evaluationId}/flags` | cualquiera autenticado (con acceso a la organización) | controles marcados para revisar |
| PUT, DELETE | `/{evaluationId}/flags/{controlId}` | `PRISMA_ADMIN`, `INTERNAL_EVALUATOR`, `ORG_RESPONSIBLE`, `AUDITOR` | marca o desmarca un control |

**Nivel objetivo y brecha.** Sin perfil comunitario, el objetivo de cada subcategoría es el máximo del marco. Con perfil,
es el nivel más alto alcanzable cumpliendo **solo** los controles del perfil (los niveles son acumulativos; un perfil con
todo el catálogo da el mismo objetivo que sin perfil). Una subcategoría sin ningún control del perfil es «No exigido»:
`targetLevel` y `gap` van en `null`, no cuenta en las brechas ni en sus promedios y en los reportes se escribe así. El
indicador «Funciones con brecha n de X» de los reportes cuenta en X solo las funciones con alguna subcategoría exigida. Si el
perfil pide controles de la subcategoría pero no completa su primer nivel, el objetivo es `0`. El nivel actual y la
madurez global no cambian. En los radares y en el objetivo promedio por función se promedia sobre las mismas
subcategorías que el nivel actual (una no exigida suma 0). La regla se resuelve al leer
(`maturity_results.target_level` y `gap` guardan los del marco completo), así que alcanza a las evaluaciones ya
calculadas o aprobadas y a los reportes que se generen desde ahora; los PDF ya descargados no cambian. Se aplica en
estos resultados, la comparación (objetivo del perfil de la evaluación B) y los reportes final, ejecutivo, técnico y
preliminar.

### Guardado de la autoevaluación

`POST /api/evaluations/{id}/save`

```json
{
  "mode": "AUTO | MANUAL",
  "responses": [
    { "controlId": "uuid", "compliant": true, "observations": "",
      "expected": [{ "answered": false, "compliant": false, "observations": null }],
      "noteOnly": false }
  ],
  "subcategoryComments": [{ "subcategoryId": "uuid", "comment": "texto", "expected": [""] }]
}
```

Respuesta: `{ "changed": 1, "auditEntryRecorded": true, "conflicts": [], "synced": [] }`.

- Admite hasta 2000 respuestas y 500 comentarios, en una sola transacción.
- Lo que llega igual a lo guardado no se escribe: no cambia autor ni fecha.
- `expected` son los valores del servidor sobre los que el cliente puede escribir. Si el actual no es
  ninguno de ellos ni el nuevo, el ítem no se guarda y vuelve en `conflicts` (con el valor actual,
  quién lo cambió y cuándo); el resto del lote se guarda. Sin `expected` no se controla.
- Cada cambio queda en la tabla `prisma.evaluation_change_history` (V49), que alimenta la gráfica de
  avance junto con las entradas `SAVE_RESPONSE` anteriores.
- `AUTO` (autoguardado) no deja entrada en la bitácora. `MANUAL` deja **una** entrada
  `SAVE_PROGRESS` con el cambio neto de todo lo que todavía no figuraba en ninguna (incluido lo
  autoguardado, de cualquier usuario); sin cambios netos no hay entrada. Los cambios pendientes
  también se registran al cambiar el estado o eliminar la evaluación. El detalle no incluye el texto
  de observaciones ni comentarios.
- **Marca automática (RF-EVA-05):** en cada Requisito alcanzado por el lote, los controles de nivel
  superior al primero con «No cumple» quedan en «No cumple» (`automatic: true`) en la misma
  transacción; cuando la regla deja de alcanzarlos recuperan la respuesta que había dado una persona,
  con su autor y fecha, o vuelven a quedar sin respuesta. El cliente envía solo respuestas propias:
  `expected` se compara contra ellas, no contra la marca. `noteOnly: true` guarda la observación de
  un control marcado que no tiene respuesta propia. La regla no se aplica si nada cambió, ni en
  `POST /{id}/responses`, que guarda exactamente lo recibido.
- `synced` lista los controles que quedaron (o dejaron de estar) marcados:
  `{controlId, response | null, replacedAnswerOf}`; `replacedAnswerOf` nombra a otra persona cuyo
  «Cumple» quedó reemplazado.
- `GET /{id}/responses` agrega `automatic` y `ownCompliant` (`null` = sin respuesta propia);
  `compliant` sigue siendo el valor que usa el cálculo.

### Anotaciones del evaluador

`GET /api/evaluations/{id}/response-observations` y `GET /api/evaluations/{id}/subcategory-comments`
son lo que la pantalla de Auditoría muestra, en solo lectura y rotulado «Evaluador». Del autor se
informa solo el nombre y apellido (aunque la cuenta esté deshabilitada), nunca el correo.

- En `response-observations`, `authorName` y `writtenAt` salen del historial de cambios
  (`prisma.evaluation_change_history`): quién dejó el texto vigente y cuándo, aunque después otra
  persona haya cambiado solo el «Cumple».
- Si el historial no lo registra (datos anteriores a él) se usa el autor de la respuesta, que en esos
  datos puede ser el de la última vez que se guardó. En un control con marca automática y sin
  respuesta propia ni historial, ambos van en `null`; también `authorName` si el usuario ya no existe.
- Limitación con datos anteriores: lo que un Responsable de Organización haya escrito en esos campos
  cuando todavía podía responder el cuestionario se muestra también bajo el rótulo «Evaluador».
- Se leen en cualquier estado de la evaluación y con el mismo alcance por organización que las
  respuestas.

### Comentarios del responsable

El Responsable de Organización no responde controles ni escribe observaciones o comentarios del
evaluador (`/save`, `/responses` y `/subcategory-comments` le responden `403`). Sus comentarios son
propios, por control o por subcategoría, y se guardan aparte (`prisma.evaluation_org_comments`, V51),
con el nombre del autor y la fecha.

- Se crean, editan y eliminan solo en `DRAFT`/`IN_PROGRESS`/`RETURNED` (en otro estado, `400`). Se
  leen en cualquier estado.
- Los lee quien tiene la organización de la evaluación entre las suyas, además de `PRISMA_ADMIN` y el
  evaluador sin organización; fuera de eso, `403`. El `AUDITOR` los ve en la pantalla de Auditoría en
  solo lectura (por subcategoría y por control, y junto a cada control del dictamen) y no puede
  crearlos, editarlos ni eliminarlos (`403`). No aparecen en los reportes.
- El control tiene que ser del catálogo y del perfil de la evaluación; la subcategoría, del catálogo.
- Quien tiene comentarios no se puede eliminar (`409` en `DELETE /api/users/{id}`): se deshabilita.
- Cada alta, edición o baja deja una entrada en la bitácora (`ORG_COMMENT_ADDED`,
  `ORG_COMMENT_UPDATED`, `ORG_COMMENT_DELETED`), sin el texto.
- No cuentan como respuestas: no entran en `evaluation_change_history`, en la gráfica de avance ni en
  el cálculo de madurez. Las marcas «para revisar» tampoco.

### Ciclo de vida — transiciones válidas

```
DRAFT ──► IN_PROGRESS ──► READY_FOR_AUDIT ──► IN_AUDIT ──┬─► APPROVED ──► ARCHIVED
             ▲                                            └─► RETURNED ──┘
             └────────────────────────────────────────────────┘
```

| Transición | Quién la dispara |
|---|---|
| `DRAFT`/`RETURNED` → `IN_PROGRESS` | `ORG_RESPONSIBLE` o `INTERNAL_EVALUATOR` |
| `IN_PROGRESS` → `READY_FOR_AUDIT` | `ORG_RESPONSIBLE` o `INTERNAL_EVALUATOR` |
| `READY_FOR_AUDIT` → `IN_AUDIT` | `AUDITOR` |
| `IN_AUDIT` → `APPROVED` / `RETURNED` | `AUDITOR` |
| `DRAFT` / `IN_PROGRESS` / `RETURNED` / `APPROVED` → `ARCHIVED` | `ORG_RESPONSIBLE` |

Archivar no está permitido desde `READY_FOR_AUDIT` ni `IN_AUDIT` (hay una auditoría en marcha).

Cualquier otra combinación (saltear estados, retroceder desde uno que no sea `IN_AUDIT`, etc.)
devuelve `400 INVALID_REQUEST`. `PRISMA_ADMIN` puede disparar cualquier transición válida sin
importar el rol que normalmente le correspondería. La excepción es el
[conflicto de interés del auditor](#conflicto-de-interés-del-auditor): las transiciones a
`IN_AUDIT`, `APPROVED` y `RETURNED` responden `403` a quien lo tenga.

### Conflicto de interés del auditor

La combinación `ORG_RESPONSIBLE` + `AUDITOR` ya no se puede asignar, pero hay cuentas que pueden
tenerla ([cómo listarlas](../operacion/RUNBOOK.md#cuentas-con-responsable-de-organización-y-auditor-conflicto-de-interés)).
Quien tiene a la vez ambos roles no puede auditar una organización de la que es
responsable (la que tiene asignada, o aquella que lo registra como responsable). Se decide por los
roles guardados y vale aunque además tenga `PRISMA_ADMIN`. Responden `403` (`ACCESS_DENIED`):

- `PATCH /api/evaluations/{id}/status` hacia `IN_AUDIT`, `APPROVED` o `RETURNED`.
- Dictámenes (`/api/audit/verdicts`): listar, fijar y deshacer el que salió de una cita.
- Observaciones (`/api/audit/observations`): crear y modificar. La lectura sigue la regla de la
  organización (solo desde que la evaluación vuelve).
- Citas de la IA: obtenerlas, listar las guardadas, volver a buscarlas y aceptarlas o rechazarlas.
- Sugerencias de control de la evidencia global: listarlas y decidirlas.
- Informe preliminar (PDF y Excel).

Lo que esos endpoints comparten con el responsable (marcas «para revisar», descarga de evidencia,
comparación, bitácora, plan de mejora) no cambia.

## Evidencia — `/api/evidence`

La subida responde recién después del antivirus (hasta 60 s de espera con el archivo ya recibido), así que un
cliente tiene que esperar más que la transferencia más esa respuesta. Si corta después de haber enviado el
archivo, la evidencia puede quedar guardada igual: consultar el listado antes de repetir. Ver
[«Tiempos de una subida»](Arquitectura.md#6c-tiempos-de-una-subida).

| Método | Path | Rol | Notas |
|---|---|---|---|
| GET | `/allowed-formats` | cualquiera autenticado | reglas de carga vigentes: `{ allowedExtensions: ["pdf", "zip", ...], maxSizeBytes }`, con las extensiones sin punto. Salen de `prisma.evidence.allowed-extensions` y `prisma.evidence.max-size` (variables `EVIDENCE_ALLOWED_EXTENSIONS` y `EVIDENCE_MAX_SIZE`); la pantalla la usa para el selector y para avisar antes de enviar |
| GET | `/evaluation/{evaluationId}` | cualquiera autenticado | lista las evidencias; no entrega enlaces de descarga. Cada una trae `controls: [{id, code, description}]` (los controles que respalda, ordenados por código; vacío = sin control asignado). Cada una trae `canDelete`: si quien consulta puede eliminarla según RF-EVI-08 (no considera el estado de la evaluación) |
| POST | `/` (multipart) | `PRISMA_ADMIN`, `INTERNAL_EVALUATOR`, `ORG_RESPONSIBLE` | form-data `evaluationId`, `controlId?` (primer vínculo; tiene que ser del catálogo de la evaluación y de su perfil comunitario, si lo tiene, y tener la respuesta «Cumple» guardada: si no, `400`; si el archivo queda en cuarentena, el vínculo se guarda como pendiente), `description?`, `file`; **antes de guardar, el archivo se analiza con ClamAV** (RNF-09): si tiene malware responde **422** con `code=MALWARE_DETECTED` y la firma en `details.signature`, y no se guarda. **Si el antivirus no responde, el archivo se guarda en cuarentena** (`scanStatus=QUARANTINED` en la respuesta y en el listado): no se puede descargar (409) ni reindexar (409) y no se indexa en el asistente de IA hasta que una tarea programada lo reanalice y lo libere (`CLEAN`) o lo rechace y borre (`INFECTED`). **Si el antivirus no puede revisarlo entero** no es una detección: también queda en cuarentena, con `notAnalyzable=true` y `notAnalyzableCause` en la respuesta y en el listado y el motivo (con qué hacer) en `indexError`; nunca pasa a `CLEAN` ni se borra mientras no cambie la configuración, y los `409` de descarga, vínculo y reindexado devuelven ese motivo. Causas: `LIMITS` (supera los límites, `Heuristics.Limits.Exceeded.*`), `ENCRYPTED` (contenido cifrado o protegido: `Heuristics.Encrypted.*`, por ejemplo un PDF con contraseña o un ZIP cifrado dentro de otro; también un documento de Office con contraseña dentro de un ZIP) y `UNREADABLE` (un ZIP anidado dañado, o una entrada con un método de compresión que clamd no abre, como LZMA). Un `.zip` o `.docx` que ya en el primer nivel tiene contraseña, usa un método que no se admite o está dañado se rechaza con `400` y no se guarda, igual que un `.docx` con contraseña. Cada resultado queda en la bitácora (`EVIDENCE_SCAN_CLEAN`, `EVIDENCE_SCAN_INFECTED`, `EVIDENCE_QUARANTINED`, `EVIDENCE_QUARANTINE_RELEASED`, `EVIDENCE_QUARANTINE_INFECTED`); **rechaza con 400 si la evaluación no es editable** (mismo criterio que las respuestas) y si la extensión no está en la lista permitida (por defecto `pdf`, `zip`, `docx`, `txt`, `md`, `markdown`, `png`, `jpg`, `jpeg`) o la firma real del archivo no coincide con ella. El mensaje lista las extensiones vigentes. No se admite SVG. **Tamaño máximo por archivo: 100 MB (configurable); si lo supera responde 413 con `El archivo supera el tamaño máximo permitido de 100 MB`** (también cuando lo corta el límite multipart de Spring, antes de llegar al controlador; los Nginx dejan pasar hasta 105 MB para que el rechazo lo dé la aplicación). Los ZIP se revisan solo por los nombres de sus entradas (se rechazan rutas que salen del directorio). **ZIP e imágenes se guardan pero no se mandan a `backend-ai`** (`aiIndexed=false`) |
| PUT | `/{id}/controls/{controlId}` | `PRISMA_ADMIN`, `INTERNAL_EVALUATOR`, `ORG_RESPONSIBLE` | vincula una evidencia ya subida a un control (ver «Una evidencia en varios controles»). Sin cuerpo; responde la evidencia (`200`). Idempotente. Mismo bloqueo por estado y control de organización; `400` si el control no es del catálogo o del perfil de la evaluación, o si no tiene la respuesta «Cumple» guardada (no aplica al repetir un vínculo existente; si la respuesta cambia después, el vínculo se conserva); `404` si no existe la evidencia o el control; `409` si la evidencia está en cuarentena o fue rechazada por el antivirus |
| DELETE | `/{id}/controls/{controlId}` | `PRISMA_ADMIN`, `INTERNAL_EVALUATOR`, `ORG_RESPONSIBLE` | quita **solo el vínculo**: no borra el archivo ni los otros vínculos. Responde la evidencia (`200`). Idempotente. Mismo bloqueo por estado |
| DELETE | `/{id}` | `PRISMA_ADMIN`, `INTERNAL_EVALUATOR`, `ORG_RESPONSIBLE` | borra el archivo (uno solo), todos sus vínculos y sus fragmentos del índice; mismo bloqueo por estado. Además (RF-EVI-08) solo puede quien la subió, el responsable de la organización, `PRISMA_ADMIN` o el evaluador general (403 al resto) |
| GET | `/{id}/download` | `PRISMA_ADMIN`, `ORG_RESPONSIBLE`, `AUDITOR` | sirve el archivo por streaming con el JWT, la organización y el rol validados en cada descarga |
| POST | `/{id}/index` | `PRISMA_ADMIN`, `INTERNAL_EVALUATOR`, `ORG_RESPONSIBLE` | reintenta la indexación RAG; mismo bloqueo por estado; no hace nada con ZIP e imágenes |
| GET | `/evaluation/{evaluationId}/control/{controlId}/citations` | `PRISMA_ADMIN`, `AUDITOR` | fragmentos relevantes de la evidencia YA cargada para ese control, vía `backend-ai` (RF-EVI-14). **Solo con la evaluación `IN_AUDIT`**: en otro estado responde `409` con el estado actual. Si `backend-ai` no responde (caído, colgado o con error) responde `503` con `code: AI_UNAVAILABLE`; una lista vacía significa «sin resultados» |
| POST | `/citations/feedback` | `PRISMA_ADMIN`, `AUDITOR` | el auditor acepta o rechaza citas de la IA: `{evaluationId, items:[{controlId, fileName?, location?, snippet, score?, decision, evidenceId?, citationId?}], confirmVerdictOverride?}` (hasta 100). `decision` ∈ `ACCEPTED`/`REJECTED`. **Aceptar una cita significa que el fragmento es relevante y respalda el control** (D5): en la **misma transacción** el control pasa a `VALIDATED` con origen `CITATION` y la cita como respaldo (`evidenceId`, archivo, ubicación, puntaje y el fragmento recortado). Reglas: sin dictamen → `VALIDATED`; ya `VALIDATED` → sin cambios (la cita es un respaldo adicional y se conserva el origen); `NOT_VALIDATED` o `NEEDS_MORE_EVIDENCE` puesto a mano → **`409` `VERDICT_OVERRIDE_REQUIRED`** (con `details.currentVerdict`, `controlCode` y `controlId`) salvo que se repita el pedido con `confirmVerdictOverride=true`; no se escribe nada si falta la confirmación. **Rechazar una cita (una o todas) nunca cambia el dictamen** (D1). Pasar de aceptada a rechazada no revierte el dictamen: eso llega con la persistencia de citas (hito 3). Cada cambio de dictamen queda en la bitácora como `SET_CONTROL_VERDICT` con `source` y la cita. Responde `200` `{verdicts:[{controlId, verdict, source, changed}]}` (vacío si solo hubo rechazos); `404` si un control no existe; `409` fuera de `IN_AUDIT`. La evaluación solo valida acceso y estado y **no se guarda** en el dataset (`ai_citation_feedback` sigue siendo anónimo): se registra el control y el fragmento, para medir la búsqueda y un futuro fine-tuning |

## Auditoría — `/api/audit/observations`

| Método | Path | Rol | Notas |
|---|---|---|---|
| GET | `/{evaluationId}` | `PRISMA_ADMIN`, `AUDITOR`, `ORG_RESPONSIBLE`, `INTERNAL_EVALUATOR` | el administrador y el auditor las ven siempre; la **organización** (responsable o evaluador interno, de esa organización) solo desde que la evaluación vuelve (`RETURNED`, `APPROVED` o `ARCHIVED`) — antes responde `200` con lista vacía, no un error. El `VIEWER` recibe `403`. Cada una trae `controlCode` y `subcategoryCode` (`null` si no está atada a ninguno) |
| POST | `/` | `PRISMA_ADMIN`, `AUDITOR` | `{evaluationId, controlId?, type, description, status?, evidenceId?, citation?}` — `type` ∈ `OBSERVATION`/`NON_CONFORMITY`/`RECOMMENDATION`, `status` ∈ `OPEN`/`IN_PROGRESS`/`RESOLVED`/`CLOSED` (default `OPEN`). `citation` (`{fileName?, location?, snippet, score?, prefillText}`) se manda al guardar desde **«Registrar como observación»** de una cita: se registra el feedback de la diferencia (C4b) en `ai_citation_validation_feedback`, anónimo (control, archivo, ubicación, fragmento, puntaje, `prefill_text`, `final_text`, `final_type` y resultado `UNEDITED`/`EDITED`, sin organización, evaluación ni usuario). Se escribe solo al guardar; `400` si trae `citation` sin `controlId`. **No dictamina el control** (el tipo puede ser una no conformidad) |
| PUT | `/{id}` | `PRISMA_ADMIN`, `AUDITOR` | actualización parcial (sólo los campos presentes); una `description` vacía responde `400` |

### Dictamen por control — `/api/audit/verdicts`

| Método | Path | Rol | Notas |
|---|---|---|---|
| GET | `/{evaluationId}` | `PRISMA_ADMIN`, `AUDITOR` | dictámenes del auditor por control (`controlId`, `verdict`, quién lo fijó y cuándo, `source` `MANUAL`/`CITATION` y, si vino de una cita, `sourceRef`) |
| PUT | `/{evaluationId}/controls/{controlId}` | `PRISMA_ADMIN`, `AUDITOR` | `{verdict}` — fija el dictamen de un control **a mano** (origen `MANUAL`: borra el origen `CITATION` si lo tenía). Solo con la evaluación `IN_AUDIT` |

**Evidencia citada (RF-EVI-15):** `POST` y `PUT` aceptan un `evidenceId` opcional, la evidencia de la que sale la observación (se manda al registrarla desde una cita de la IA). Tiene que ser de **la misma evaluación**: si es de otra responde `400`, y `404` si no existe. En `PUT`, si no se manda se conserva el vínculo. Las observaciones devuelven `evidenceId` y `evidenceFileName` (la organización ve de qué documento habla; son `null` si no viene de una cita o si la evidencia se borró). La ubicación y el fragmento citados siguen viajando en la descripción.

Regla de estado: crear (`POST`) y modificar (`PUT`, incluido el cambio de `status`) solo se puede **mientras la evaluación está en `IN_AUDIT`**; en cualquier otro estado responde `409` con el estado actual en el mensaje (igual que el dictamen por control). Escribir es solo del administrador y el auditor: la organización las lee, nunca las edita.

## Plan de mejora — `/api/improvement`

| Método | Path | Rol | Notas |
|---|---|---|---|
| GET | `/{evaluationId}` | cualquiera autenticado | acciones ya creadas |
| GET | `/{evaluationId}/baseline` | cualquiera autenticado con acceso a la organización (incluye `AUDITOR`) | **comparativa con la línea base** (RF-PLN-07): `{summary, items[]}`. Cada acción conserva sus valores originales (fecha límite, prioridad, responsable) desde que se creó. Por acción: fechas original y actual, `dueDateShiftDays` (corrimiento en días, negativo si se adelantó), `replanned`, `priorityChanged`, `responsibleChanged`, `completedAt` y `compliance` ∈ `ON_TIME` (cerrada hasta la fecha original), `LATE` (cerrada después, con `delayDays`), `DELAYED` (abierta y con la fecha original vencida, con `delayDays`), `IN_TERM`, `NO_CLOSE_DATE` (cerrada sin fecha de cierre registrada) y `NO_DATE`. El cumplimiento se mide siempre contra la fecha **original**: correr la fecha no lo oculta. `summary`: totales, replanificadas, corrimiento promedio, cambios de prioridad y responsable, en plazo / tarde / atrasadas, `plannedPercent` (acciones con fecha original ya cumplida sobre el total), `actualPercent` (realizadas sobre el total) y `deviationPoints` (real − planificado, en puntos). Sin acciones, los porcentajes y el desvío son `null`. También se incluye en el PDF del plan de mejora |
| GET | `/{evaluationId}/suggestions` | cualquiera autenticado | sugerencias generadas por reglas a partir de las brechas — no persistidas hasta que se confirman con POST. **Precondición (RF-PLN-01):** la madurez tiene que estar calculada (`globalMaturity` no nulo) y la evaluación no puede estar en `DRAFT`; si no, `409` «Calculá la madurez de la evaluación antes de generar sugerencias de mejora». Devuelve **una sugerencia por control** (no una por subcategoría): `subcategoryId`/`subcategoryName` son la subcategoría principal (la primera por nombre) y `subcategoryNames` lista todas las subcategorías donde el control cuenta. `currentLevel` es el nivel actual de la subcategoría principal según el último cálculo de madurez (si no hay resultado guardado para ella, se calcula con las respuestas vigentes) y es el que se le informa a la IA al pedir la guía; `targetLevel` es el nivel del control |
| POST | `/suggestions/tips` | `PRISMA_ADMIN`, `ORG_RESPONSIBLE` | guía práctica con IA para una brecha: `{controlCode, description, functionName?, categoryName?, subcategoryName?, currentLevel, targetLevel}` → `{summary, tips[], generated}`. Con la IA caída responde `200` con un texto de reemplazo y `generated=false` (la pantalla no lo ofrece para usar ni lo registra). Con Ollama local puede tardar ~1 min |
| POST | `/suggestions/tips/async` | `PRISMA_ADMIN`, `ORG_RESPONSIBLE` | versión asíncrona de la guía: `{controlId, evaluationId?, functionName?, categoryName?, subcategoryName?, currentLevel, targetLevel}` → **`202`** `{jobId, status}` en menos de 1 s. El código y la descripción del control los resuelve el servidor. El resultado se consulta en `GET /api/ai/jobs/{jobId}`. Pedir lo mismo mientras hay un trabajo activo (misma organización, control y niveles) devuelve ese trabajo, no crea otro. `404` control o evaluación inexistente; `403` si la evaluación es de otra organización; `429` si la organización ya tiene demasiados trabajos activos (`AI_JOBS_MAX_PENDING_PER_ORG`, 20). Convive con el endpoint síncrono |
| POST | `/suggestions/feedback` | `PRISMA_ADMIN`, `ORG_RESPONSIBLE` | registra qué se hizo con las guías de IA, para un futuro fine-tuning: `{items:[{controlId, currentLevel, targetLevel, originalSummary, originalTips[], outcome, editedText?}]}` (hasta 200). `outcome` ∈ `ACCEPTED_UNEDITED` (usada y creada sin cambios), `ACCEPTED_EDITED` (usada, creada y modificada; `editedText` obligatorio con el texto final) y `REJECTED` (generada pero no usada, deseleccionada, regenerada o con el modal cerrado). Responde `204`; `404` si un control no existe. Se guarda el **control** del catálogo, sin evaluación, organización ni usuario. Lo que la IA no llegó a generar no se registra |
| POST | `/` | `PRISMA_ADMIN`, `ORG_RESPONSIBLE` | `{evaluationId, controlId?, action, responsible?, priority?, dueDate?, comments?, guideId?, guideEdited?}` — `guideId` es la guía de IA (trabajo asíncrono) con la que se armó la acción: en la **misma transacción** se la marca `USED` y se registra el feedback (`ACCEPTED_UNEDITED`, o `ACCEPTED_EDITED` con `action` como texto final si `guideEdited=true`); `400` si la guía ya se usó, venció o es de otro control; `403` si es de otra organización. `priority` ∈ `HIGH`/`MEDIUM`/`LOW` (inglés, no `ALTA`/`MEDIA`/`BAJA`); `comments` hasta 2000 caracteres (400 si lo supera) |
| PUT | `/{id}` | `PRISMA_ADMIN`, `ORG_RESPONSIBLE` | también actualiza `status` (`PENDING`/`IN_PROGRESS`/`COMPLETED`/`OVERDUE`). `comments`: ausente (`null`) = sin cambios; cadena vacía = borra el comentario |

## Trabajos de IA — `/api/ai/jobs`

Cola de trabajos de IA (hoy solo `GUIDE`). Mismos roles que la función de origen: `PRISMA_ADMIN`,
`ORG_RESPONSIBLE`. La organización del trabajo se **reverifica en cada consulta** (conocer el id no
alcanza: otra organización recibe `403`).

| Método | Path | Notas |
|---|---|---|
| GET | `/{id}` | estado del trabajo: `{id, type, status, queuePosition, attempts, maxAttempts, errorCode, errorMessage, createdAt, startedAt, finishedAt, guide}`. `status` ∈ `QUEUED`, `RUNNING`, `SUCCEEDED`, `FAILED`, `CANCELLED`, `EXPIRED`. `queuePosition` solo en cola (1 = el próximo). `guide` (`{id, controlId, summary, tips[], model}`) solo con `SUCCEEDED`; la primera vez que quien la pidió la consulta, la guía pasa de `GENERATED` a `SHOWN` |
| GET | `/?mine=true` | los últimos 50 trabajos de quien consulta (sin el cuerpo de la guía): alimenta el indicador «Tareas de IA» |
| DELETE | `/{id}` | cancela un trabajo **en cola**. `409` si ya se está ejecutando o ya terminó. Cancelar uno ya cancelado es idempotente |

Códigos de error de un trabajo fallido (`errorCode`): `AI_UNAVAILABLE` (no se pudo conectar con
backend-ai, o respondió 502/503/504) y `AI_ERROR` (5xx) se reintentan hasta `AI_JOBS_MAX_ATTEMPTS` (2)
con espera creciente (`AI_JOBS_RETRY_BACKOFF_SECONDS`, 30 s, el doble en cada reintento);
`AI_TIMEOUT` (backend-ai aceptó el pedido pero no contestó dentro de `AI_GUIDE_READ_TIMEOUT`),
`PROMPT_TOO_LARGE` (el prompt no entra en el contexto del modelo), `AI_REJECTED` (4xx) e
`INTERNAL_ERROR` no se reintentan; `WORKER_LOST` (la réplica murió a mitad de camino) se reencola.

Cómo funciona: cada réplica de `backend-core` mira la cola cada `AI_JOBS_POLL_INTERVAL_MS` (2 s). El
reclamo corre bajo ShedLock y usa `SELECT … FOR UPDATE SKIP LOCKED`: un trabajo nunca se ejecuta dos
veces aunque haya varias réplicas, y el tope **global** de trabajos corriendo contra Ollama es
`AI_JOBS_CONCURRENCY` (2). Los resultados se conservan `AI_JOBS_RESULT_TTL_DAYS` (30) días. Una
limpieza diaria (03:15) vence los resultados viejos y cierra las guías: una guía **mostrada y no
usada** a los 30 días (`AI_GUIDE_FEEDBACK_DAYS`) pasa a `EXPIRED` y se registra como `REJECTED`; una
nunca mostrada solo vence. El feedback sigue sin organización ni usuario (V32).

Métricas (Prometheus, `/actuator/prometheus`): `prisma_ai_job_queue_wait_seconds`,
`prisma_ai_job_run_seconds`, `prisma_ai_jobs_finished_total{type,outcome,error}`,
`prisma_ai_job_retries_total`, `prisma_ai_jobs{status="queued|running"}`,
`prisma_ai_ollama_tokens_total{kind="prompt|completion"}` y
`prisma_ai_ollama_seconds_total{phase="prompt_eval|generation|load"}`.

### Modo investigación y trazas de la IA (hito 5)

**Modo por organización.** `PUT /api/organizations/{id}/research-mode` `{enabled}` (solo `PRISMA_ADMIN`)
enciende o apaga el modo y devuelve la organización; `OrganizationDto` suma `researchMode`. Cada cambio queda
en la auditoría (`RESEARCH_MODE_ON` / `RESEARCH_MODE_OFF`). **Apagado (el valor por defecto) no se registra
nada (D2)**; apagarlo no borra las trazas ya guardadas. Mientras está encendido, quienes usan la
organización ven un aviso en pantalla.

**Qué se registra** (`ai_trace`, sin organización ni usuario; `ai_trace_link` dice a qué recurso pertenece):

- *Guía de mejora:* semilla aleatoria por pedido (se envía a Ollama y se guarda), configuración efectiva
  (modelo y `digest`, versión de Ollama, `num_ctx`, `keep_alive`, `NUM_PARALLEL`, temperatura, `top_p`,
  `top_k`, `think`), consulta enviada, respuesta cruda, razonamiento (si el modelo lo devolvió), fragmentos
  del marco recuperados (ids y puntajes) y las métricas de Ollama. Al crear la acción con la guía, la traza
  se enlaza al plan.
- *Citas y preclasificación (D15):* **solo ids y puntajes** de los fragmentos o controles, más la
  configuración del modelo de embedding; nunca texto de archivos ni la consulta. Cada cita guardada queda
  enlazada a su traza y una observación creada desde una cita (`CitationSourceDto.citationId`) la hereda.

**Consulta** (todo `PRISMA_ADMIN`; se verifica el acceso a la organización del recurso enlazado; `404` si
no hay traza porque el modo estaba apagado):

| Método y ruta | Devuelve |
|---|---|
| `GET /api/ai/traces/{traceId}` | La traza (`AiTraceDto`) |
| `GET /api/improvement-plans/{planId}/ai-trace` | La traza de la guía con que se creó la acción |
| `GET /api/evidence/evaluation/{evaluationId}/control/{controlId}/citations/{citationId}/ai-trace` | La de la búsqueda que produjo la cita |
| `GET /api/audit/observations/{id}/ai-trace` | La de la cita de la que sale la observación |
| `GET /api/ai/traces/export` | **JSONL** (una traza por línea) leído solo de `ai_trace`: sin organización, usuario ni recurso |

`backend-ai`: `POST /api/v1/rag/remediation-tips` acepta `trace` y `seed` (sin `trace` no arma ni envía
nada; con `trace` devuelve `trace`) y `GET /api/v1/runtime/trace-config` informa la configuración efectiva
(cacheada 5 minutos). `AI_TRACE_RETENTION_DAYS` (0 = no se borra nunca) define la retención: **`[POR
VERIFICAR]` el plazo**, el documento no lo fija y no se inventó uno.

### Lote de guías y evidencia global (hito 4)

**Lote de guías (F3).** `POST /api/improvement/suggestions/tips/batch` (`PRISMA_ADMIN`, `ORG_RESPONSIBLE`):
`{items:[{controlId, evaluationId?, functionName?, categoryName?, subcategoryName?, currentLevel, targetLevel}]}`
(1 a 100 ítems; el tope efectivo es `AI_JOBS_MAX_BATCH_SIZE`, 20) → **`202`** `{batchId, jobs:[{controlId, jobId, status}]}`.
Crea **un trabajo `GUIDE` por control** con **prioridad de lote** (0): un pedido interactivo suelto pasa
siempre antes. Un control que ya tiene un trabajo activo (misma organización, control y niveles) **reutiliza
ese trabajo** y no se duplica (incluido el mismo control repetido en el lote). Topes: `400` si el lote supera
`AI_JOBS_MAX_BATCH_SIZE`; `429` si sumaría más de `AI_JOBS_MAX_PENDING_BATCH_PER_ORG` (60) trabajos de lote
activos en la organización. Los trabajos de lote **no cuentan** contra el tope de pedidos sueltos
(`AI_JOBS_MAX_PENDING_PER_ORG`), que ahora cuenta solo guías sueltas (los trabajos del sistema —indexar,
precalcular, clasificar— tampoco lo agotan).

Avance: `GET /api/ai/jobs?ids=<id>,<id>,…` (hasta 100) devuelve el estado de varios trabajos de una vez,
con la guía de los que terminaron (el mismo `AiJobDto`, que ahora trae `controlId` y `batchId`); los ids que ya
no existen se omiten y la organización de cada trabajo se verifica. `DELETE /api/ai/jobs/batches/{batchId}` →
`{cancelled}`: cancela de un lote lo que **sigue en cola** (lo que ya corre termina). No hay pregeneración
de guías (D12): el lote se pide a mano.

**Evidencia global (F4).** Es la evidencia **sin ningún control vinculado** (subida así, o a la que se le
quitó el último vínculo).
1. *Citas:* la búsqueda de citas de un control incluye ahora también los fragmentos de la evidencia global de
   la misma evaluación (D7); cada cita trae `unassigned` (`true` = «sin control asignado») y se guarda con esa
   marca. Aceptarla valida el control como cualquier cita.
2. *Preclasificación:* cuando una evidencia global termina de indexarse se encola un trabajo
   `EVIDENCE_CLASSIFY` (lote, del sistema) que compara cada control de la evaluación (acotados a su perfil
   comunitario, si lo tiene) con los fragmentos de esa evidencia y guarda los **3 más probables** como
   sugerencias con su puntaje. `GET /api/evidence/evaluation/{evaluationId}/suggestions` (`PRISMA_ADMIN`,
   `AUDITOR`, evaluación `IN_AUDIT`, `409` si no) las lista: `{id, evidenceId, fileName, controlId,
   controlCode, controlDescription, score, rank, status}`. `POST /api/evidence/suggestions/{id}/decision`
   `{decision: ACCEPTED|REJECTED}` las decide. **Son solo sugerencias (D7): aceptar una NO asigna la
   evidencia a ese control** (una política típica respalda varios); el control pasa a la lista de la
   auditoría y los fragmentos de la evidencia global ya entran en sus citas. Cada decisión deja una fila
   anónima y mínima en `ai_evidence_classification_feedback` (control, puntaje, posición, decisión: sin
   organización, evaluación, usuario, archivo ni texto, D15). Al volver a clasificar se conservan las
   decididas (y no se vuelven a sugerir) y se rehacen las pendientes. `backend-ai`: `POST
   /api/v1/evidence/classify` (`{organization_id, evaluation_id, evidence_id, candidates:[{control_id, query}],
   top_n}` → `{suggestions:[{control_id, score, fragment_id}]}`); `AI_CLASSIFY_MIN_SCORE` (sin definir = los 3
   mejores) filtra por puntaje.

**Correcciones tras las pruebas en el servidor (3.3, 3.4, 3.6).**
- *Espera propia:* backend-core llama a `/evidence/classify` con `AI_CLASSIFY_READ_TIMEOUT` (300 s por
  defecto), aparte de `AI_READ_TIMEOUT` (60 s). Si backend-core corta, backend-ai **cancela** el cálculo
  (como `/rag/remediation-tips`). Los vectores de los controles se calculan una vez y se guardan en
  memoria; la similitud se calcula en memoria con la misma escala que las citas.
- *Errores:* un fallo del índice o del embedding responde `503 {code, detail, retryable:true}`
  (`INDEX_UNAVAILABLE` / `INDEX_INCONSISTENT`) en vez de una lista vacía; el trabajo reintenta.
- *Sin confianza calibrada:* la respuesta de `/evidence/classify` y `EvidenceSuggestionDto` traen
  `calibrated` (`false` mientras `AI_CLASSIFY_MIN_SCORE` no esté definido); la pantalla lo marca.
- *Reintento:* `POST /api/evidence/{evidenceId}/classification/retry` (`PRISMA_ADMIN`): `202 {queued}`;
  `409` si la evaluación no está en auditoría, la evidencia ya tiene control o no está indexada.

### Una evidencia en varios controles

La relación entre evidencias y controles es de muchos a muchos (tabla `prisma.evidence_controls`, migración
`V50`, que convierte cada `evidence.control_id` existente en un vínculo y elimina la columna). El archivo se
guarda y se indexa **una sola vez**.

- **Vínculos:** se agregan al subir (`controlId`) o después (`PUT /api/evidence/{id}/controls/{controlId}`) y se
  quitan con `DELETE` sobre la misma ruta. Solo mientras la evaluación es editable (`DRAFT`, `IN_PROGRESS`,
  `RETURNED`). El control tiene que ser del catálogo de la evaluación y de su perfil comunitario. Quedan en la
  bitácora como `EVIDENCE_LINKED` y `EVIDENCE_UNLINKED`.
- **Desde un control se quita el vínculo; el archivo solo se borra desde «Evidencias»**, y la pantalla avisa en
  cuántos controles se usa.
- **Antivirus:** solo un archivo `CLEAN` se puede vincular. En cuarentena o rechazado, `PUT` responde `409`
  (quitar un vínculo sí se puede). Si se sube con `controlId` y queda en cuarentena, el vínculo se guarda
  **pendiente**, igual que los que ya existían sobre archivos en cuarentena o rechazados (incluidos los que
  copia `V50`): siguen en `controls` del listado (la pantalla los marca según `scanStatus`), pero no respaldan
  el control en citas, en la lista de la auditoría ni en los reportes. Si el antivirus libera el archivo toman
  efecto solos; si lo rechaza quedan sin efecto. No se borra ningún dato.
- **Sin vínculos** la evidencia pasa a ser global: entra en las citas de cualquier control (D7).
- **Citas:** `backend-ai` no guarda los vínculos. `backend-core` le manda en cada búsqueda la lista
  `evidence_ids` (las vinculadas al control más las globales) y marca `unassigned` según la base. Por eso
  vincular o desvincular **no reindexa**, y lo ya indexado antes de `V50` sigue sirviendo sin reindexar.
- **Citas guardadas:** un cambio de vínculo invalida las del control afectado; si la evidencia pasa de global a
  asignada o al revés, las de todos los controles de la evaluación.

### Citas guardadas e indexación con estado (hito 3)

**Citas guardadas (C2).** `GET /api/evidence/evaluation/{e}/control/{c}/citations` devuelve **primero lo guardado**
(tabla `evidence_citation_result`, ligada a la evaluación) y solo busca en `backend-ai` si no hay nada guardado o
si la evidencia del control cambió. Cada cita trae `citationId`, `fragmentId` (id estable de `backend-ai`:
evidencia + posición del fragmento), `status` (`PENDING`, `ACCEPTED`, `REJECTED`; `VALIDATED` está reservado),
`position`, `controlId` y `stale`. Con `backend-ai` caído y citas guardadas (viejas), devuelve las guardadas en
vez de `503`. Se guardan los fragmentos que `backend-ai` devuelve; el puntaje mínimo (`AI_CITATION_MIN_SCORE`) se
aplica antes.

Ciclo de vida: la decisión de una cita (`POST /api/evidence/citations/feedback` con `citationId`) queda guardada
(estado, quién y cuándo) en la misma transacción que el dictamen. Cuando **cambia la evidencia de un control**
(una indexación termina) las citas sin decidir se descartan y las decididas se marcan `stale`: la próxima consulta
busca de nuevo y conserva las decisiones de los fragmentos que siguen. Al **salir de auditoría** (devuelta o
aprobada) se descartan todas las citas guardadas; el dictamen ya fijado **no se toca** (conserva su cita en
`source_ref`). Al entrar a auditoría se encola `CITATIONS_PRECOMPUTE` (lote, prioridad 0): busca y guarda las
citas de los controles con evidencia ya indexada, para que el auditor las encuentre listas.

Completan C4a: **pasar una cita de aceptada a rechazada** revierte el dictamen a «Sin dictamen» si vino de la cita
(`source = CITATION`) y no queda otra cita aceptada del control (si quedan, el dictamen se mantiene y el respaldo
pasa a otra; uno fijado a mano no se toca). `DELETE /api/audit/verdicts/{evaluationId}/controls/{controlId}/citation-verdict`
(`PRISMA_ADMIN`, `AUDITOR`, evaluación `IN_AUDIT`) es el **«Deshacer»**: quita un dictamen que salió de aceptar una
cita y deja esas citas `PENDING` (`204`; `409` si el dictamen lo fijó el auditor a mano; `404` si no hay dictamen).
La respuesta de `POST /citations/feedback` informa una reversión con `verdict = null` y `changed = true`. La
bitácora recoge cada cambio como `SET_CONTROL_VERDICT` con `reverted`, `reason` (`CITATION_REJECTED` o `UNDO`) y la
cita.

**Indexación con estado (C7).** Cada `EvidenceDto` trae `indexStatus` y `indexError`: `QUEUED`, `INDEXING`,
`INDEXED`, `ERROR` (se puede reintentar con `POST /api/evidence/{id}/index`) y `NOT_INDEXABLE` (ZIP, imágenes, en
cuarentena —con el motivo; si el antivirus no puede revisarla entera además `notAnalyzable=true`— o infectada). La subida **ya no espera a `backend-ai`**: la evidencia indexable queda
`QUEUED` y un trabajo `EVIDENCE_INDEX` de la misma cola que las guías la indexa (prioridad 5, trabajo del sistema:
no aparece en «Tareas de IA»), con los reintentos y la espera creciente de la cola; si se agotan, queda `ERROR` con
el motivo. `aiIndexed` es `true` solo con `INDEXED`. Al liberarse de cuarentena se encola sola.

## Reportes — `/api/reports`

| Método | Path | Rol | Notas |
|---|---|---|---|
| GET | `/{id}/pdf` | `PRISMA_ADMIN`, `ORG_RESPONSIBLE` | reporte final; `Content-Type: application/pdf`. **Solo con la evaluación `APPROVED`** (o `ARCHIVED` después de haber sido aprobada): en cualquier otro estado responde 409 |
| GET | `/{id}/excel` | `PRISMA_ADMIN`, `ORG_RESPONSIBLE` | reporte final; `Content-Type: application/vnd.openxmlformats-officedocument.spreadsheetml.sheet`. Solo con la evaluación `APPROVED` (409 si no) |
| GET | `/{id}/executive/pdf` | `PRISMA_ADMIN`, `ORG_RESPONSIBLE` | **reporte ejecutivo gerencial** (RF-REP-01), aparte del reporte final: 1 a 2 páginas con organización y evaluación, perfil comunitario, madurez global, radar por función, las 5 mayores brechas y las 5 acciones principales del plan de mejora (por prioridad y fecha límite; «Sin acciones registradas» si no hay). Solo con la evaluación `APPROVED` (409 si no). El auditor no lo descarga |
| GET | `/{id}/technical/pdf` | `PRISMA_ADMIN`, `ORG_RESPONSIBLE` | reporte técnico detallado. Mismo criterio de estado que el reporte final |
| GET | `/{id}/preliminary/pdf`, `/{id}/preliminary/excel` | `PRISMA_ADMIN`, `AUDITOR` | informe preliminar de auditoría. Solo con la evaluación `IN_AUDIT` (409 si no). `403` con [conflicto de interés](#conflicto-de-interés-del-auditor) |
| GET | `/{id}/improvement-plan/pdf`, `/{id}/improvement-plan/excel` | `PRISMA_ADMIN`, `ORG_RESPONSIBLE`, `AUDITOR` | **exportación del plan de mejora** (RF-PLN-05): acción, control, prioridad, estado, responsable, vencimiento y comentarios, ordenado por prioridad y fecha límite. El PDF es A4 horizontal con un resumen de avance por estado y prioridad; el Excel es una hoja «Plan de mejora» con filtros y primera fila fija. Una acción abierta con fecha vencida figura como «Vencida». No depende del estado de la evaluación. **400 si el plan no tiene acciones** |
| POST | `/verify` | `PRISMA_ADMIN`, `ORG_RESPONSIBLE`, `AUDITOR` | **verificación de un PDF sellado** (RF-REP-06). `multipart/form-data` con el campo `file` (PDF, máximo 50 MB; 400 si está vacío, no es un PDF o no se pueden leer sus firmas). Devuelve `valid` (verdadero solo si se cumple todo lo siguiente), `sealedByPrisma`, `signedByUser`, `intact` (ninguna firma falla y la última cubre todo el documento), `registered` y `userMatchesRegistry` (PRISMA registró la emisión de ese PDF, por su SHA-256, y el usuario coincide con el de la firma), `registeredAt`, `registeredUserId`, `sha256`, un `message` en español y la lista `signatures` (`role` `PRISMA`/`USER`/`UNKNOWN`, `signerName`, `signerEmail`, `signerUserId`, `signedAt`, `integrityValid`, `trusted`, `coversWholeDocument`). Con el sellado deshabilitado responde `sealingAvailable: false` |

Regla de estado: el informe **preliminar** vale solo en `IN_AUDIT`; el reporte **final** y el **ejecutivo**, solo en `APPROVED`. La exportación del plan de mejora no tiene restricción de estado.

**Sellado de los PDF (RF-REP-06, PRI-314).** Con `PDF_SIGNING_ENABLED=true`, cada PDF que descarga un usuario (los de este controlador: final, ejecutivo, técnico, preliminar y plan de mejora, y además el comparativo entre dos evaluaciones, `GET /api/evaluations/compare/pdf`) sale con **dos firmas digitales** CMS/PKCS#7 separadas (SHA-256 con RSA), como actualizaciones incrementales que no alteran el contenido ni la conformidad PDF/A-1b: la primera la pone PRISMA con su certificado de sellado, y la segunda el usuario que descarga, con un certificado de un día emitido en ese momento a su nombre (nombre, correo e id) y cuya clave se descarta al terminar. Los Excel no se firman. Al firmar se registra en la bitácora `SEAL_REPORT` con recurso `report_pdf:<SHA-256 del PDF final>`, que es lo que `POST /api/reports/verify` cruza para confirmar quién y cuándo lo generó. Cadena de confianza: CA raíz interna, certificado «PRISMA – Sellado de reportes» (intermedio) y certificado del usuario. Ver [`Certificados-TLS.md`](../operacion/Certificados-TLS.md) y el [RUNBOOK](../operacion/RUNBOOK.md).

## Versión y entorno — `/api/version`

| Método | Path | Rol | Notas |
|---|---|---|---|
| GET | `/` | **público** (lo muestra la pantalla de login) | `{application, version, environment, development, commit?, buildTime?}`. Sin sesión trae solo `version` (la del `pom.xml`) y `environment` (`development`, `staging` o `production`, de `APP_ENV`; `development` también si no está definida, para que un olvido en producción se note); con sesión suma `commit` y `buildTime` si el CI los pasó al construir la imagen. `development: true` cuando el entorno es de desarrollo. También está en `/actuator/info` (red interna). |

`backend-ai` informa lo mismo (solo `version` y `environment`) en `GET /health`. La versión es una sola
para todos los servicios y se cambia con `scripts/version.sh bump X.Y.Z`
(ver [`Ambientes-Despliegue.md`](../operacion/Ambientes-Despliegue.md#versión-y-entorno)).

## Dashboard — `/api/dashboard`

| Método | Path | Rol | Notas |
|---|---|---|---|
| GET | `/stats` | cualquiera autenticado | agregados (`totalEvaluations`, `activeOrganizations`, `avgMaturityLevel`, `pendingImprovements`, `evaluationsByStatus`) — acotados a las organizaciones del usuario salvo `PRISMA_ADMIN` y el evaluador general (`INTERNAL_EVALUATOR` sin organización) |
| GET | `/maturity-by-function?organizationId=&evaluationId=` | cualquiera autenticado | tarjeta «Madurez por Función»: `{organizationId, organizationName, evaluationId, evaluationName, organizations[{id, name}], evaluations[{id, name, status, createdAt}], functions[{functionId, code, name, level}]}`. Solo cuentan las evaluaciones con resultados calculados (`maturity_results` y madurez global); de las archivadas, solo las aprobadas antes de archivarse (mismo criterio que los reportes). Sin parámetros, la más reciente por fecha de creación dentro del alcance; con `organizationId`, la más reciente de esa organización; con `evaluationId`, esa. `level` (0 a 4, un decimal) es el promedio directo de los niveles de las subcategorías de la función, como en la planilla de AGESIC, el detalle, los reportes y el comparativo (no el promedio de sus categorías, como enuncia RF-CALC-03). Mismo alcance que `/stats`: fuera de él, `403`. `404` si la evaluación no existe; `400` si no tiene resultados para mostrar o no es de la organización indicada. Sin datos, listas vacías y selección en `null` |

## Administración — `/api/admin/email-settings`

| Método | Path | Rol | Notas |
|---|---|---|---|
| GET | `/` | `PRISMA_ADMIN` | la contraseña SMTP nunca se devuelve (Keycloak la enmascara) |
| PUT | `/` | `PRISMA_ADMIN` | reemplaza la config SMTP del realm de Keycloak entera — ver [`Notificaciones-Email.md`](../operacion/Notificaciones-Email.md) |
| POST | `/test` | `PRISMA_ADMIN` | `{recipientEmail}` — envía un correo de prueba con la configuración SMTP guardada |

## Alertas del sistema — `/api/admin/alert-settings`

| Método | Path | Rol | Notas |
|---|---|---|---|
| GET | `/` | `PRISMA_ADMIN` | configuración del correo de alertas de Alertmanager. La contraseña SMTP nunca se devuelve; `passwordSet` indica si hay una guardada y `configured` si alguna vez se guardó desde la plataforma |
| PUT | `/` | `PRISMA_ADMIN` | `{recipients, smtpHost, smtpPort, from, authEnabled, username?, password?, requireTls}` — hasta 10 destinatarios separados por coma. Con autenticación, la contraseña es obligatoria la primera vez; después, vacía conserva la guardada. Reescribe la configuración de Alertmanager y le pide recargarla |
| POST | `/test` | `PRISMA_ADMIN` | comprueba la conexión con el servidor SMTP guardado y envía una alerta de prueba |

## Lanzador de servicios — `/api/admin/services`

El listado se sirve a cualquier `PRISMA_ADMIN`, desde cualquier red: los enlaces apuntan a direcciones de la VPN y solo abren conectado a ella. Las operaciones que modifican las URL exigen además llegar desde una red permitida (`SERVICES_ALLOWED_CIDRS`); si no, responden `403` con `code: VPN_REQUIRED`.

| Método | Path | Rol | Notas |
|---|---|---|---|
| GET | `/` | `PRISMA_ADMIN` | servicios de la infraestructura (Grafana, Kibana, Portainer, etc.) con su URL. Sin restricción de red |
| PUT | `/{id}` | `PRISMA_ADMIN` | `{url}` — cambia la URL de un servicio. Solo desde una red permitida |
| POST | `/{id}/reset` | `PRISMA_ADMIN` | restablece la URL por defecto. Solo desde una red permitida |
| POST | `/replace-host` | `PRISMA_ADMIN` | `{host}` — reemplaza el host en las URL de todos los servicios (nombre o IP, sin esquema, puerto ni ruta). Solo desde una red permitida |

## Parámetros de la plataforma — `/api/settings`

| Método | Path | Rol | Notas |
|---|---|---|---|
| GET | `/session` | cualquiera autenticado | `{idleTimeoutMinutes, warningSeconds}` — cierre de sesión por inactividad |
| PUT | `/session` | `PRISMA_ADMIN` | mismo shape; `idleTimeoutMinutes` 5–120, `warningSeconds` 15–300 y menor que la inactividad. A cada usuario le llega al recargar o volver a ingresar. Ver [`SECURITY.md`](../SECURITY.md#cierre-de-sesión-por-inactividad-rf-auth-06) sobre los tiempos de Keycloak |
| GET | `/plan-deadlines` | cualquiera autenticado | `{highMonths, mediumMonths, lowMonths}` — plazos por defecto de las acciones del plan de mejora según su prioridad |
| PUT | `/plan-deadlines` | `PRISMA_ADMIN` | mismo shape |

## Bitácora de actividad — `/api/audit-logs`

Distinta de "Auditoría" (`/api/audit/observations`, arriba): esa es la auditoría de cumplimiento
MCU sobre una evaluación puntual; esto es la bitácora técnica de acciones del sistema (quién hizo
qué, cuándo, desde qué IP) — ver [`Arquitectura.md`](Arquitectura.md#trazabilidad-audit-logs).

| Método | Path | Rol | Notas |
|---|---|---|---|
| GET | `/` | `PRISMA_ADMIN`, `ORG_RESPONSIBLE` | `?search=` (texto libre, sin distinguir mayúsculas ni tildes; ver «Qué busca `?search=`» abajo), `?action=` (exacto, ej. `LOGIN_FAILED`), paginado (`page` 1-indexed). `PRISMA_ADMIN` ve todos los tenants; `ORG_RESPONSIBLE` sólo el propio (mismo criterio de aislamiento que el resto de la API) — **no** acepta filtrar por `tenantId` en el body/query, lo decide el rol del token |
| GET | `/export` | `PRISMA_ADMIN`, `ORG_RESPONSIBLE`, `AUDITOR` | exporta la bitácora en CSV con los mismos filtros (`?search=`, `?action=`); ver «Export CSV» abajo |

Cada fila incluye `resource` (crudo, `"tipo:id"`, ej. `"user:38dab301-..."`) y `resourceName`
(nombre real resuelto de la entidad — `null` si el tipo no tiene entidad propia o ya no existe).
Las acciones registradas hoy: `CREATE`/`UPDATE`/`DELETE`/`UPDATE_STATUS` (por cada agregado),
`UPDATE_PROFILE`/`CHANGE_PASSWORD` (cuenta propia), `SAVE_PROGRESS` (autoevaluación, una por
guardado manual; `SAVE_RESPONSE` y `SAVE_SUBCATEGORY_COMMENT` solo en registros anteriores), `LOGIN`/
`LOGOUT`/`SESSION_TIMEOUT` (ver `POST /account/session-event` arriba) y `LOGIN_FAILED` (traído desde Keycloak por
`LoginFailureAuditSyncService`, no por un request HTTP — ver [`SECURITY.md`](../SECURITY.md)).

**Export CSV:** columnas `Fecha,Usuario,Email,Organización,Acción,Recurso,IP,Detalle`. `Detalle`
se completa en las entradas `SAVE_PROGRESS`, en una línea (`Guardado manual | Control X: sin respuesta
-> Cumple | …`), hasta 32.000 caracteres por celda (se corta en un cambio entero e indica cuántos
faltan) y 20 millones por archivo (después se reemplaza por un aviso). Los valores que empiezan con
`=`, `+`, `-`, `@`, tabulador o retorno llevan un apóstrofo delante para que la planilla no los
ejecute como fórmula.

**Qué busca `?search=`** (PRI-368) — lo que muestra la pantalla **y** los códigos internos, así quien
administra puede escribir lo que ve o pegar un identificador:

- Usuario que hizo la acción: email o «Nombre Apellido».
- Organización: nombre.
- Acción: código (`LOGIN`) o etiqueta en español (`Inicio de Sesión`). Es búsqueda por contenido:
  «Inicio de Sesión» también incluye «Inicio de Sesión Fallido»; para una acción exacta usar `?action=`.
- Recurso afectado: el texto crudo (`user:<uuid>`, o el email intentado en un `LOGIN_FAILED`), el
  tipo en español (`Usuario`, `Evaluación`, …) y el nombre de la entidad referenciada (usuario,
  organización, evaluación, versión de catálogo).
- IP y los `uuid` del usuario y de la organización de la fila. Como se comparan contra la propia
  bitácora, un `uuid` sigue encontrando filas **aunque el usuario o el recurso ya se hayan eliminado**
  (la bitácora es append-only).

El mismo filtro vale para el export CSV. Las etiquetas en español están duplicadas en
`AuditLogService` (backend) y `apps/frontend/src/utils/constants.ts`: si se agrega una acción o un
tipo nuevo, sumarlo en los dos lados.

## backend-ai — `/api/v1/*` (sólo llamado por backend-core, requiere `X-Internal-Api-Key`)

| Método | Path | Notas |
|---|---|---|
| GET | `/ping` | health check simple, sin auth |
| GET | `/health` (fuera de `/api/v1`) | estado del servicio, más `version` y `environment` |
| GET | `/rag/status` | estado del índice del catálogo MCU 5.0 (`ready`, `collection`, `documents`) |
| POST | `/rag/query` | `{question, k?}` — pregunta libre sobre el catálogo (Llama 3 vía Ollama) |
| POST | `/rag/ingest` | agrega texto a la colección del catálogo |
| POST | `/rag/remediation-tips` | guía de remediación: `{control_code, control_description, function_name?, category_name?, subcategory_name?, current_level, target_level}` → `{summary, tips[], generated, model, metrics}`. `generated=false` = el LLM no respondió y `tips` es un texto de reemplazo (la cola de backend-core lo trata como falla reintentable). `metrics` trae los tiempos (ns) y tokens que informa Ollama. Si el cliente corta la conexión mientras el LLM genera, se **aborta** la generación (log «Cliente desconectado…»). Con un prompt que no entra en el contexto **efectivo** del modelo (`min(AI_NUM_CTX, contexto de /api/ps)`) responde **`413`** `{code: "PROMPT_TOO_LARGE", detail, estimated_tokens, limit_tokens}` sin llamar a Ollama (Ollama lo recortaría en silencio) |
| GET | `/runtime` | modelo (con `digest`), versión de Ollama, opciones realmente enviadas (`num_ctx`, `keep_alive`, `num_predict`, `temperature`, `seed`, `num_thread`, límite del prompt), estado de carga de LLM y embedding (`/api/ps`), estado del precalentamiento y `context`: contexto **pedido** vs **efectivo** de cada modelo (`requested_num_ctx`, `llm.effective`, `embedding.effective`, `prompt_max_tokens`, `mismatch`). Nunca falla: con Ollama caído informa `ollama.reachable=false` y no trae `models` |
| POST | `/evaluate/evidence` | `{control_id?, control_description, evidence_text}` — juicio automático sobre si una evidencia satisface un control |
| POST | `/evidence/ingest` | indexa una evidencia (trabajo `EVIDENCE_INDEX` de `backend-core`): `{organization_id, evaluation_id, evidence_id, file_name, file_url}`; no recibe controles |
| POST | `/evidence/citations` | fragmentos relevantes de evidencia ya indexada: `{organization_id, evaluation_id, evidence_ids, query, top_k?}`; busca solo en esas evidencias (lista vacía = sin resultados) |
| DELETE | `/evidence/{organization_id}/{evidence_id}` | borra los chunks de una evidencia del índice |

## Referencias

- Catálogo de módulos y clases: [`Codigo.md`](Codigo.md)
- Casos de uso con el endpoint exacto de cada uno: [`diagramas/casos-de-uso.md`](diagramas/casos-de-uso.md)
- Cómo probar todo esto (incluida la obtención de un token vía ROPC): [`Testing.md`](../desarrollo/Testing.md)
