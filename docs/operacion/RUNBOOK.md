# 📗 Runbook operacional

> Incidentes reales encontrados operando PRISMA (no hipotéticos) más los procedimientos de rutina.
> Cuando agregues uno nuevo: síntoma → causa raíz → cómo se resolvió, en ese orden — es lo que
> alguien busca a las 2am, no una explicación teórica.

## Despliegue de la alerta de límites del antivirus

Sin la alerta, clamd contestaba `OK` aunque hubiera dejado de mirar parte del archivo, y PRISMA lo marcaba
`CLEAN`. `docker-compose.yml` y `docker-stack.yml` activan `AlertExceedsMax` y suben `MaxFileSize` a `220M`
(por encima de `MaxScanSize`, `210M`). No hay migración.

- **`backend-core` primero, o junto con `clamav`; nunca `clamav` solo.** Un `backend-core` anterior toma
  `Heuristics.Limits.Exceeded.*` como malware: rechaza la subida y, en el reanálisis, **borra el archivo**.
  Antes de desplegar, confirmar que la imagen de `backend-core` incluye este cambio (en producción se
  descarga la de `TAG`).
- **Vuelta atrás:** si `backend-core` vuelve a la versión anterior (también por la vuelta atrás automática de
  Swarm), volver atrás `clamav` en el momento (quitar `CLAMD_CONF_AlertExceedsMax` y recrearlo).
- **Hay que recrear el contenedor `clamav`.** `docker compose up -d` y `make swarm-deploy` lo recrean al ver
  el entorno cambiado; actualizar solo `backend-core` (o reiniciar `clamav` sin recrearlo) no alcanza. Si no
  se recrea, la aplicación arranca igual y el problema sigue: `backend-core` lo avisa (ver
  [«ClamAV sin la alerta de límites»](#clamav-sin-la-alerta-de-límites)), pero no bloquea las subidas.
- Con un clamd externo, poner en su `clamd.conf` `AlertExceedsMax yes` y `MaxFileSize` mayor que `MaxScanSize`.

Comprobarlo después de cada despliegue (en Swarm, reemplazar `prisma-clamav` por el contenedor del servicio):

```bash
# Tiene que mostrar AlertExceedsMax yes, MaxScanSize 210M y MaxFileSize 220M
docker exec prisma-clamav grep -E '^(AlertExceedsMax|MaxScanSize|MaxFileSize) ' /etc/clamav/clamd.conf
# Prueba de punta a punta: 250 MB de ceros comprimidos. Tiene que responder
# «stream: Heuristics.Limits.Exceeded.MaxScanSize FOUND». Si responde OK, la configuración no está aplicada.
docker exec prisma-clamav sh -c 'dd if=/dev/zero bs=1M count=250 2>/dev/null | gzip | clamdscan --no-summary -'
```

### Evidencias ya marcadas como limpias

El despliegue **no cambia datos**: las evidencias `CLEAN` no se vuelven a analizar, y alguna pudo quedar
limpia sin haberse revisado entera (las anteriores al antivirus, además, nunca se analizaron). La base no
guarda si un archivo superó un límite; los candidatos son los formatos que se descomprimen:

```sql
SELECT id, evaluation_id, file_name, file_type, file_size, uploaded_at, storage_key
FROM prisma.evidence
WHERE scan_status = 'CLEAN'
  AND file_type IN ('application/zip', 'application/pdf',
                    'application/vnd.openxmlformats-officedocument.wordprocessingml.document')
ORDER BY uploaded_at;
```

Cada candidato se revisa sin tocar la base, con la configuración nueva ya aplicada: bajar el archivo (desde
Evidencias o desde el almacenamiento, por `storage_key`) y pasarlo por clamd:

```bash
docker exec -i prisma-clamav clamdscan --no-summary - < archivo
```

`OK`: nada que hacer. `Heuristics.Limits.Exceeded.*`: no se revisó entero; acordar con la organización
reemplazarlo por uno más chico. Cualquier otro `FOUND`: tratarlo como incidente. No cambiar `scan_status` a
mano.

## Despliegue de la alerta de contenido cifrado del antivirus

Sin la alerta, clamd contestaba `OK` ante un ZIP, 7z o PDF cifrado que no podía abrir, y PRISMA lo marcaba
`CLEAN`. `docker-compose.yml` y `docker-stack.yml` activan `AlertEncrypted`, y `backend-core` revisa además lo
que clamd no abre ni avisa (LZMA y otros métodos, Office con contraseña dentro de un ZIP). No hay migración.

- **El mismo orden que con la alerta de límites:** `backend-core` primero o junto con `clamav`; nunca `clamav`
  solo. Un `backend-core` anterior (incluido el que ya conoce la alerta de límites) toma
  `Heuristics.Encrypted.*` como malware: rechaza la subida y, en el reanálisis, **borra el archivo**.
- **Vuelta atrás:** si `backend-core` vuelve atrás, quitar `CLAMD_CONF_AlertEncrypted` y recrear `clamav` en el
  momento.
- **Hay que recrear `clamav`.** Si no se recrea, los PDF, 7z y RAR cifrados siguen figurando como limpios;
  `backend-core` lo detecta y avisa
  ([«ClamAV sin la alerta de contenido cifrado»](#clamav-sin-la-alerta-de-contenido-cifrado)), sin bloquear las
  subidas.
- Con un clamd externo, agregar `AlertEncrypted yes` a su `clamd.conf`.
- Un PDF protegido que antes entraba limpio ahora queda en cuarentena: avisar a los usuarios.

Comprobarlo después de cada despliegue (en Swarm, reemplazar `prisma-clamav` por el contenedor del servicio):

```bash
docker exec prisma-clamav grep -E '^AlertEncrypted' /etc/clamav/clamd.conf
# ZIP inofensivo marcado como cifrado. Tiene que responder «stream: Heuristics.Encrypted.Zip FOUND».
docker exec prisma-clamav sh -c 'echo UEsDBBQAAQAAALRchV1DHnFGBgAAAAYAAAAFAAAAYS50eHRwcnVlYmFQSwECFAAUAAEAAAC0XIVdQx5xRgYAAAAGAAAABQAAAAAAAAAAAAAAgAEAAAAAYS50eHRQSwUGAAAAAAEAAQAzAAAAKQAAAAAA | base64 -d | clamdscan --no-summary -'
```

**Evidencias ya marcadas como limpias:** el despliegue no las vuelve a analizar. Los candidatos son los de la
consulta de la sección anterior y se revisan igual, con `clamdscan` y la configuración nueva. `clamdscan` no
avisa por los métodos de compresión que no abre ni por un Office con contraseña dentro de un ZIP: en los `.zip`,
mirar además el listado (`7z l -slt archivo`: `Method` distinto de `Store`, `Deflate`, `Deflate64` o `BZip2`,
y los comprimidos o documentos que lleve adentro). No cambiar `scan_status` a mano ni poner en cuarentena en
bloque.

## Despliegue de «una evidencia en varios controles» (migración V50)

- `backend-core` y `backend-ai` se despliegan **juntos**: cambió el contrato de `/api/v1/evidence/citations`
  (ahora exige `evidence_ids`). Con versiones cruzadas las citas fallan.
- Los vínculos que `V50` copia sobre archivos en cuarentena o rechazados se conservan sin efecto hasta que
  el antivirus libere el archivo.
- **No hay que reindexar.** La migración convierte cada `evidence.control_id` en una fila de
  `prisma.evidence_controls` y el índice de Chroma no guarda vínculos.
- La migración **elimina** `evidence.control_id`: para volver a la versión anterior hay que restaurar el
  respaldo previo de la base. Hacer el respaldo antes de desplegar.
- Flyway no aplica versiones fuera de orden: `V48` y `V49` tienen que estar integradas antes de aplicar `V50`
  sobre una base que se vaya a conservar.

```sql
-- Antes de desplegar: cuántos vínculos tienen que quedar
SELECT count(*) FROM prisma.evidence WHERE control_id IS NOT NULL;
-- Después
SELECT count(*) FROM prisma.evidence_controls;
```

## Incidentes reales, con causa raíz

### El login funciona pero todas las llamadas a la API dan 401 (dashboard cargando infinito)

**Síntoma:** se completa el login contra Keycloak, se llega a `/dashboard`, pero los contadores
quedan en 0 y la consola del navegador muestra `GET /api/dashboard/stats` reintentando
indefinidamente, siempre con `401`.

**Causa raíz:** el `iss` (issuer) del JWT que emite Keycloak varía según el host/puerto exacto por
el que se entró a la app (hostname dinámico, ver [`Certificados-TLS.md`](Certificados-TLS.md)).
`backend-core` sólo acepta tokens cuyo `iss` esté en `KEYCLOAK_TRUSTED_ISSUERS`. Si accedés por un
origen que no está en esa lista (por ejemplo `http://localhost:8080` directo al contenedor
`frontend`, o cualquier puerto no estándar tras cambiar `FRONTEND_PORT`), el login en sí funciona
(Keycloak no valida nada de eso), pero cada llamada posterior a la API se rechaza con 401 aunque el
token sea perfectamente válido — el interceptor de axios lo reintenta tras refrescar el token, que
sigue teniendo el mismo `iss` inválido, y entra en loop.

**Cómo se resolvió:**
```bash
# Agregar el origen exacto (esquema+host+puerto) a la lista, en .env
KEYCLOAK_TRUSTED_ISSUERS=https://prisma.local/auth/realms/prisma,https://localhost/auth/realms/prisma,http://localhost:8080/auth/realms/prisma

docker compose up -d --force-recreate backend-core
```
Verificación rápida: decodificar el JWT (p.ej. en jwt.io) y comparar el claim `iss` contra la
lista — tienen que matchear carácter por carácter, incluido el puerto.

---

### Un ambiente ya desplegado no adopta un cambio de `.env`/`realm-prisma.json` — hay que empujarlo a mano

**Síntoma:** un fix ya mergeado (nueva variable en `.env.example`, `redirectUris`/roles
nuevos en `infra/keycloak/realm-prisma.json`, una password rotada en `.env`) se despliega
(`git pull` + rebuild) pero el síntoma que ese fix debía resolver sigue ahí -- login que redirige
mal, 400 al loguearse desde un host nuevo, 401/403 en llamadas que antes andaban, `backend-core`
en crash-loop por auth de base de datos.

**Causa raíz:** varios componentes de este stack sólo leen su config de arranque **una vez**, la
primera vez que se crean sus datos persistentes, y la ignoran en arranques siguientes aunque el
archivo/variable haya cambiado:
- **Keycloak + `--import-realm`**: sólo importa `realm-prisma.json` si el realm `prisma` **no
  existe todavía** en `keycloak-db` -- en un ambiente que ya tiene el realm creado (cualquier
  servidor que no sea la primerísima vez), cambiar ese JSON (`redirectUris`, `webOrigins`, roles
  del service account, el `secret` de un client) **no hace nada** hasta que se reimporta a mano.
- **Postgres/imagen oficial + `POSTGRES_PASSWORD`**: sólo fija esa password al hacer `initdb` en un
  volumen vacío -- rotar `POSTGRES_PASSWORD` en `.env` en un ambiente con el volumen ya creado dej
  a el rol de Postgres con la password VIEJA, mientras el resto de los servicios (que leen la misma
  variable) intentan conectarse con la nueva → `FATAL: password authentication failed`.

Casos reales encontrados en el mismo despliegue (todos el mismo patrón, distinto componente):
password de Postgres desincronizada (`backend-core` en crash-loop), `KEYCLOAK_ADMIN_CLIENT_SECRET`
desincronizado (401 al sincronizar intentos de login fallidos), roles `realm-management` faltantes
en `service-account-prisma-backend` (403 en lo mismo), y `redirectUris` del cliente
`prisma-frontend` sin el host público real (400 al loguearse desde un dominio nuevo).

**Cómo se resuelve** (sin perder datos -- nunca borrar el volumen para "forzar" el reimport en
producción):
```bash
# Postgres: alinear el rol a la password actual de .env
docker exec -u postgres prisma-postgres psql -U "$POSTGRES_USER" -d postgres \
  -c "ALTER USER \"$POSTGRES_USER\" WITH PASSWORD '$POSTGRES_PASSWORD';"

# Keycloak: autenticar kcadm.sh contra master con KEYCLOAK_ADMIN/KEYCLOAK_ADMIN_PASSWORD de .env,
# y desde ahí actualizar lo que haga falta en el realm "prisma":
docker exec prisma-keycloak /opt/keycloak/bin/kcadm.sh config credentials \
  --server http://localhost:8080/auth --realm master --user "$KEYCLOAK_ADMIN" --password "$KEYCLOAK_ADMIN_PASSWORD"

# ...secret del client "prisma-backend" (debe matchear KEYCLOAK_ADMIN_CLIENT_SECRET de .env):
docker exec prisma-keycloak /opt/keycloak/bin/kcadm.sh update clients/<id> -r prisma -s "secret=$KEYCLOAK_ADMIN_CLIENT_SECRET"

# ...roles del service account (ver la lista completa en realm-prisma.json > users > clientRoles):
docker exec prisma-keycloak /opt/keycloak/bin/kcadm.sh add-roles -r prisma \
  --uusername service-account-prisma-backend --cclientid realm-management \
  --rolename manage-users --rolename view-users --rolename view-realm --rolename manage-realm --rolename view-events

# ...redirectUris/webOrigins del cliente "prisma-frontend" (ya wildcardeados en el repo -- si el
# realm real no lo tiene, es ESTE el comando que lo aplica, no editar el JSON):
docker exec prisma-keycloak /opt/keycloak/bin/kcadm.sh update clients/<id> -r prisma \
  -s 'redirectUris=["*"]' -s 'webOrigins=["*"]'
```
Al agregar un host/dominio nuevo (p.ej. producción o un dominio público que apunte a este
servidor) el checklist completo es: (1) `KEYCLOAK_TRUSTED_ISSUERS` en `.env` -- las dos variantes
`http://`/`https://` del nuevo host (ver el incidente de arriba); (2) confirmar que
`redirectUris`/`webOrigins` del cliente real en Keycloak sean `["*"]` (con el comando de arriba, si
no lo son ya). Nada de esto requiere tocar código ni reiniciar contenedores salvo `backend-core`
(para releer `KEYCLOAK_TRUSTED_ISSUERS`) -- los cambios de Keycloak vía `kcadm.sh` aplican al toque.

---

### El link de "Descargar" de una evidencia no abre nada / da error de DNS

**Síntoma:** `GET /api/evidence/{id}/download` responde 200 con una URL, pero el navegador no
puede resolverla (`ERR_NAME_NOT_RESOLVED` / `No se puede acceder a este sitio web`).

**Causa raíz:** la URL prefirmada se estaba generando con el mismo cliente S3 que usa
`backend-core` para hablarle al bucket internamente (`S3_ENDPOINT=http://rustfs:9000`, el nombre
DNS interno de Docker) — ese host no significa nada fuera de la red `prisma-net`.

**Cómo se resolvió:** `EvidenceService` usa ahora un `S3Client` más dos `S3Presigner` distintos —
`internalPresigner` (`S3_ENDPOINT`, para que backend-ai baje el archivo a indexar) y
`publicPresigner` (`S3_PUBLIC_ENDPOINT`, `http://localhost:9001` en dev local) sólo para firmar la
URL que ve el navegador. Ver `ObjectStorageConfig`. **Hoy la descarga ya no usa una URL firmada:**
la sirve `backend-core` por streaming (`GET /api/evidence/{id}/download`), así que el navegador
nunca habla con RustFS; el `publicPresigner` quedó definido pero sin uso.

**Nota sobre la región:** el `S3Presigner` firma 100% offline, pero con el SDK anterior (MinIO) el
cliente público necesitaba *conectarse él mismo* al endpoint para resolver la región del bucket
(`GetBucketLocation`) y fallaba con `ConnectException` **dentro del contenedor de backend-core**
(ahí "localhost" es el propio contenedor, no el host). Por eso la región se fija explícitamente
(`us-east-1`) en `ObjectStorageConfig`: no hace falta conectividad real hacia el endpoint que sólo
va a usar el navegador.

---

### `mvn verify` falla con `column ... does not exist` o con un conteo de filas que no cierra

**Síntoma:** los tests de integración (`PrismaApplicationIT`, Testcontainers) fallan con errores de
columnas inexistentes, o con un `assertEquals` de conteo que no matchea, justo después de traer
cambios de otra rama/PR al catálogo.

**Dos causas raíz distintas, mismo síntoma superficial:**

1. **`target/classes` con migraciones Flyway obsoletas.** Un `mvn verify` sin `clean` primero
   reutiliza `target/classes/db/migration/*` de un build anterior — si en el medio cambiaste de
   rama y esa carpeta todavía tiene migraciones `V15`/`V16` (o las que sean) de una rama distinta a
   la que tenés armada ahora, Testcontainers arranca un Postgres nuevo y le aplica ESAS migraciones
   viejas, no las que realmente están en `src/main/resources` en este momento. Se ve como si el
   código no compilara bien. **Fix: `mvn clean verify`, siempre que hayas cambiado de rama.**
2. **El propio volumen de Postgres del `docker-compose` local tiene el esquema de otra rama.** Si
   antes levantaste el stack con una rama que traía una migración que la rama actual no tiene
   (nunca mergeada, o revertida), el volumen persistente (`prisma-postgres-data`) queda con ese
   esquema aplicado — y como Flyway no reversiona hacia atrás, el `backend-core` de la rama actual
   arranca contra un esquema que no reconoce. Se detecta comparando
   `SELECT version, description FROM prisma.flyway_schema_history ORDER BY installed_rank` contra
   los archivos `V*__*.sql` que realmente hay en el checkout actual. **Fix: no hay migración hacia
   atrás — hay que tirar el volumen y levantar de cero:**
   ```bash
   docker compose --profile app --profile security down --remove-orphans   # sin -v todavía
   docker volume rm prisma-postgres-data prisma-keycloak-db-data prisma-rustfs-data prisma-chroma-data prisma-evidences-data
   docker compose --profile app --profile security up -d
   ```
   Esto borra datos locales (organizaciones/evaluaciones/usuarios de prueba) — nunca hacerlo contra
   un volumen que no sea de desarrollo local.

---

### `docker compose up` falla con `failed to set up container networking: network ... not found`

**Síntoma:** al levantar varios servicios nuevos de golpe (por ejemplo, pasar de `up-core` a `up`
con el perfil `full`), uno o más contenedores fallan con ese mensaje, referenciando un ID de red
que `docker network ls` no muestra (la red real vigente tiene OTRO ID).

**Causa raíz:** Docker Desktop queda con una referencia interna obsoleta a la red `prisma-net`
después de varios ciclos de `up`/`down`/recreación de contenedores en la misma sesión (más
frecuente en Windows con el backend WSL2) — el contenedor nuevo intenta adjuntarse a un ID de red
que ya no existe.

**Cómo se resolvió:** no es un problema de configuración del proyecto, es el estado interno de
Docker. Bajar todo (sin `-v`, preserva los volúmenes/datos) y levantar de nuevo alcanza para que
Compose recree la red con un ID consistente:
```bash
docker compose --profile full down --remove-orphans
docker compose --profile full up -d --remove-orphans
```
Si persiste, reiniciar Docker Desktop antes de reintentar.

---

### Un usuario nuevo (`POST /api/users`) queda creado pero no puede loguearse: `Account is not fully set up`

**Síntoma:** el usuario aparece en `GET /api/users` con `canLogin: true`, pero al intentar loguearse
(o al pedir un token vía `grant_type=password` para probar por API) Keycloak devuelve
`invalid_grant: Account is not fully set up`.

**Causa raíz — dos posibles, en orden de probabilidad:**
1. **Es esperado, no un bug:** todo usuario creado desde la app recibe una contraseña marcada como
   **temporal** en Keycloak (el usuario semilla `admin@prisma.local` de un realm recién importado
   queda igual, con el cambio de contraseña pendiente) — Keycloak exige
   cambiarla en el primer login real por la UI (la SPA maneja esa pantalla). Si estás probando por
   API directo (ROPC/`grant_type=password`), ese flujo no puede completar el cambio de contraseña
   obligatorio y por eso falla. Para pruebas de API, resetear la contraseña como no-temporal vía la
   Admin REST API de Keycloak:
   ```bash
   # requiere un token de admin del realm master
   curl -X PUT ".../admin/realms/prisma/users/<id>/reset-password" \
     -H "Authorization: Bearer $ADMIN_TOKEN" -H "Content-Type: application/json" \
     -d '{"type":"password","value":"...","temporary":false}'
   ```
2. **`KEYCLOAK_ADMIN_CLIENT_SECRET` desincronizado** (ver «Secreto de Keycloak desincronizado por defecto» en
   [`SECURITY.md`](../SECURITY.md#endurecimientos-recientes-para-que-no-se-repitan)): en ese caso el usuario ni siquiera se creó de verdad en Keycloak
   (`canLogin` en la respuesta de la API igual puede mostrar `true` porque sólo refleja si hay un
   `keycloak_id` guardado, no si la creación remota tuvo éxito la última vez) — confirmar buscando
   el usuario directo en la consola de Keycloak.

---

### Un usuario borrado (incluido `admin@prisma.local`) queda con el actor de la bitácora en blanco

**Síntoma:** en `audit.audit_logs`, una fila `DELETE user:<id>` aparece con `user_id` vacío, en vez
del id de quien hizo el borrado.

**Causa raíz — no es un bug de la bitácora, es la firma de un self-delete:** `AuditLogService`
resuelve "quién hizo esto" buscando la ficha de la sesión
([por su cuenta de Keycloak](#vínculo-entre-fichas-y-cuentas-de-keycloak)) **después** de que la
operación ya corrió, dentro de la misma transacción (ver [`Arquitectura.md`](../arquitectura/Arquitectura.md)). Si la operación
fue un usuario borrándose **a sí mismo**, esa búsqueda ya no encuentra la fila (se acaba de borrar,
en la misma transacción) y el actor queda en blanco. Este patrón fue exactamente cómo se detectó
en la práctica el bug real de "un usuario podía borrarse a sí mismo o borrar al administrador
global" — hoy corregido (`UserService.delete` lo rechaza con 400 en ambos casos), pero si alguna
vez volvés a ver un `DELETE` con actor en blanco en la bitácora, sospechá primero de un
self-delete, no de un problema de logging.

**Recuperación si ya pasó** (el admin semilla quedó borrado antes del fix):
```sql
INSERT INTO prisma.users (id, email, first_name, last_name, enabled) VALUES
('b0000000-0000-0000-0000-000000000001', 'admin@prisma.local', 'Admin', 'PRISMA', true)
ON CONFLICT (id) DO NOTHING;
INSERT INTO prisma.user_roles (user_id, role) VALUES
('b0000000-0000-0000-0000-000000000001', 'PRISMA_ADMIN')
ON CONFLICT DO NOTHING;
```
(misma fila que siembra `V4__seed_admin_user.sql` — la cuenta de Keycloak no se ve afectada si
nunca tuvo `keycloak_id`, que es el caso del usuario semilla).

---

### Filebeat está "Up" y sano pero Elasticsearch no tiene ningún log nuevo

**Síntoma:** `docker compose ps` muestra `prisma-filebeat` corriendo sin reinicios, pero
`GET /_cat/indices/filebeat*` en Elasticsearch no devuelve nada (o dejó de crecer después de un
upgrade de la imagen).

**Causa raíz:** el input `container` de Filebeat (`filebeat.autodiscover` con
`config: [{type: container, ...}]`) está deprecado desde Beats 8.x y Filebeat 9.x directamente lo
rechaza: cada runner falla con `"Container input is deprecated. Use Filestream input with its
container parser instead"` **sin tumbar el contenedor ni loguear nada a stdout** — el error queda
en un archivo NDJSON dentro del propio contenedor
(`/usr/share/filebeat/logs/filebeat-*.ndjson`), no visible con `docker compose logs`. El
healthcheck (si lo hay) sigue en verde porque el proceso de Filebeat en sí sigue vivo, sólo que
ningún harvester llega a arrancar.

**Diagnóstico:**
```bash
docker exec prisma-filebeat sh -c "tail -c 3000 /usr/share/filebeat/logs/filebeat-*.ndjson"
```

**Fix:** migrar `infra/monitoring/filebeat/filebeat.yml` de `type: container` a `type: filestream`
con `parsers: [{container: ~}]` (mismo comportamiento, input soportado):
```yaml
config:
  - type: filestream
    id: "prisma-${data.docker.container.id}"
    paths:
      - "/var/lib/docker/containers/${data.docker.container.id}/*.log"
    parsers:
      - container: ~
```

---

### Todo el sitio da 502 después de recrear contenedores (frontend, backend-core)

**Síntoma:** después de un deploy o de `docker compose up -d` con imágenes nuevas, la web y la API
responden `502 Bad Gateway`; los contenedores están `healthy` y responden bien directo.

**Causa:** nginx resolvió los nombres de sus upstreams una sola vez, al arrancar, y los contenedores
recreados tienen otra IP.

**Solución:** `docker exec prisma-nginx nginx -t && docker exec prisma-nginx nginx -s reload`. Detalle en
[`Ambientes-Despliegue.md`](Ambientes-Despliegue.md#después-de-recrear-contenedores-nginx-y-watchtower),
junto con el aviso sobre Watchtower pisando imágenes compiladas en local.

---

### Keycloak nunca termina de arrancar / login da 502, con `ERROR: Failed to run import` en el log

**Síntoma:** `docker compose ps keycloak` muestra el contenedor reiniciando en loop (o "Up" por
pocos segundos antes de volver a caer); nginx devuelve `502 Bad Gateway` al llegar a
`/auth/realms/prisma/...`. El log de `keycloak` repite algo como:
```
ERROR: Failed to start server in (production) mode
ERROR: Failed to run import
ERROR: Unexpected character ('"' (code 34)): was expecting comma to separate Array entries
 at [...] (through reference chain: RealmRepresentation["clients"]->ArrayList[0]->ClientRepresentation["redirectUris"]->ArrayList[4])
```

**Causa raíz:** `infra/keycloak/realm-prisma.json` tiene JSON inválido — en este caso puntual,
faltaba una coma entre dos entradas de un array (`redirectUris`), introducida al editar el archivo
a mano para agregar la IP del servidor a la lista de hosts permitidos (antes de que
`redirectUris`/`webOrigins` pasaran a `"*"`, ver [`SECURITY.md`](../SECURITY.md#endurecimientos-recientes-para-que-no-se-repitan)
ítem 10 — ese cambio, además de evitar la edición manual, elimina esta clase entera de error).
`--import-realm` no valida el archivo antes de intentar aplicarlo: si el JSON no parsea, Keycloak
directamente no completa el arranque, en loop, en cada reintento del `restart: unless-stopped`.

**Diagnóstico:**
```bash
docker compose --profile full logs --tail=100 keycloak | grep -i error
```
El mensaje de Jackson (`Unexpected character... reference chain: ...`) apunta a la clave y el
índice del array exactos donde está el problema.

**Cómo se resolvió:** corregir la sintaxis del JSON (o, mejor, no editarlo a mano por host —
usar `redirectUris: ["*"]`/`webOrigins: ["*"]`, que ya cubre cualquier IP/dominio sin tocar el
archivo) y recrear el contenedor:
```bash
docker compose --profile full up -d --force-recreate keycloak
docker compose --profile full logs -f keycloak   # confirmar que ahora sí completa el import
```
Como el import había fallado siempre (nunca llegó a completarse), no queda nada a medio importar
en `keycloak-db` — no hace falta limpiar la base para reintentar.

---

### 502 en `/auth/*` justo después de levantar el stack (o de reiniciar `keycloak`), pero Keycloak arranca bien

**Síntoma:** mismo error que el incidente anterior (`nginx` devuelve `502 Bad Gateway` en
`/auth/realms/prisma/...`), pero acá `docker compose logs keycloak` no muestra ningún `ERROR` —
termina con `Keycloak ... started in Ns. Listening on: http://0.0.0.0:8080` sin reintentos. El 502
desaparece solo si se reintenta la misma URL un rato después.

**Causa raíz:** Keycloak tarda entre 30 y 60 segundos en terminar el arranque completo (augmentation
de Quarkus + import del realm), pero `nginx` no esperaba a que estuviera listo — su `depends_on`
sólo incluía `frontend`/`backend-core`/`backend-ai`, y `keycloak` no tenía `healthcheck` definido.
Como el nombre DNS interno `keycloak` ya existe apenas se crea el contenedor (aunque el proceso
adentro todavía no esté escuchando en el puerto 8080), `nginx` arranca sin error y reenvía tráfico a
un upstream que todavía no acepta conexiones — cualquier request a `/auth/*` en esa ventana da 502.

**Cómo se resolvió:** agregar un `healthcheck` a `keycloak` contra su endpoint de salud
(`/auth/health/ready` en el management interface, puerto 9000 — requiere `KC_HEALTH_ENABLED=true`;
**ojo:** a diferencia de lo que sugiere la [guía oficial](https://www.keycloak.org/observability/health),
el path SÍ hereda el prefijo de `KC_HTTP_RELATIVE_PATH` acá configurado, así que es
`/auth/health/ready` y no `/health/ready` a secas — confirmado a mano contra el contenedor real, no
solo por la doc) y cambiar el `depends_on` de `nginx` para exigir `condition: service_healthy` en
`keycloak` en vez del `service_started` implícito. Con eso, `nginx` no llega a arrancar hasta que
Keycloak realmente está escuchando, sin ventana de 502.

---

### El backend-core no arranca

1. `docker compose logs backend-core --tail 100`
2. Verificar conexión a Postgres: `make health`
3. Si error de migración: revisar `SELECT * FROM prisma.flyway_schema_history ORDER BY
   installed_rank DESC LIMIT 5` — comparar contra los archivos `V*.sql` del checkout actual (ver el
   incidente de arriba sobre volúmenes con esquema de otra rama).

### Ollama consume toda la RAM

1. Bajar el modelo: `OLLAMA_MODEL=llama3:8b-instruct-q4_0` en `.env`
2. Reiniciar: `make restart`

### Un usuario con MFA perdió el dispositivo del OTP

**Síntoma:** un usuario con rol `PRISMA_ADMIN` u `ORG_RESPONSIBLE` pone usuario y contraseña
correctos pero no puede pasar el pedido de código (perdió, cambió o reseteó el teléfono).

**Solución:** un administrador de Keycloak elimina su credencial OTP; en el siguiente login el
sistema le vuelve a exigir registrar el TOTP con un QR nuevo.

1. Keycloak Admin Console (`http://localhost:8180/auth`, realm `prisma`) → **Users** → buscar el
   usuario → pestaña **Credentials** → fila **OTP** → **Delete**.
2. El usuario entra de nuevo con su contraseña y registra la app autenticadora otra vez.

`make mfa-status` lista, por rol obligado, quién ya registró OTP y quién todavía no. Si el que
perdió el acceso es el **único** `PRISMA_ADMIN`, el mismo borrado se puede hacer con el usuario
`admin` del realm `master` (credenciales `KEYCLOAK_ADMIN` / `KEYCLOAK_ADMIN_PASSWORD` del `.env`),
que no está sujeto a esta política.

**Para apagar la MFA por rol** (p. ej. un ambiente de demo): `make mfa-disable`.

### ClamAV sin la alerta de límites

**Síntoma:** alerta `AntivirusLimitsAlertMissing` o `AntivirusLimitsAlertUnchecked`, o en
`docker logs prisma-backend-core` un mensaje que empieza con `Antivirus:`.

`backend-core` comprueba por comportamiento que clamd avise cuando no revisa algo entero, porque el
protocolo de clamd no permite leer su configuración. Le manda un correo de prueba inofensivo (unos 10 kB,
generado en memoria) con un encabezado MIME de 1.000 argumentos: el motor procesa 256 y ese tope no es
configurable. Con `AlertExceedsMax yes` contesta `Heuristics.Limits.Exceeded.EmailMIMEArguments` (u otro
límite); sin la alerta, `OK`.

- **Cuándo:** a los 30 s de arrancar y después, mientras la alerta está activa, cada 5 minutos o en cuanto
  clamd deja de contestar el `PING` (se revisa cada minuto; un reinicio más corto se detecta en la
  comprobación de los 5 minutos). Si falta o no se pudo comprobar, cada minuto. No demora ni impide el
  arranque y no bloquea subidas.
- **Métrica:** `prisma_evidence_antivirus_limits_alert{state}`, con `active`, `missing` y `unknown`; vale 1
  la del estado actual de cada réplica. Antes de la primera comprobación vale `unknown`.
- **En el log de clamd** cada comprobación con la alerta activa deja una línea
  `instream(...): Heuristics.Limits.Exceeded.EmailMIMEArguments FOUND` (unas 290 por día y por réplica de
  `backend-core`). **No es una detección** ni un archivo de un usuario.
- **Qué prueba y qué no:** prueba que el clamd que contesta tiene `AlertExceedsMax` activo y analiza
  correo. **No** prueba los valores de los límites ni que `MaxFileSize` esté por encima de `MaxScanSize`: esos
  valores se siguen comprobando en cada despliegue (ver
  [«Despliegue de la alerta de límites del antivirus»](#despliegue-de-la-alerta-de-límites-del-antivirus)). El
  contenido cifrado tiene su propia comprobación (sección siguiente).

| Estado | Mensaje en el log | Qué hacer |
|---|---|---|
| `missing` | `clamd dio por limpia una muestra que supera sus límites` | **recrear** `clamav` con la configuración vigente (`docker compose up -d clamav`; en Swarm, `make swarm-deploy`). Con un clamd externo, `AlertExceedsMax yes` en su `clamd.conf` y no desactivar `ScanMail`. Lo subido mientras faltaba la alerta se revisa como en [«Evidencias ya marcadas como limpias»](#evidencias-ya-marcadas-como-limpias), acotando por `uploaded_at` |
| `unknown` | `no se pudo comprobar la alerta de límites de clamd: …` | clamd caído, arrancando, sin firmas o muy ocupado: revisar el contenedor `clamav`. No indica que la alerta esté ni que falte. Si el mensaje dice `firma inesperada para la muestra`, clamd contestó algo que no es una alerta de límites |

Al actualizar la versión de ClamAV, confirmar que el estado vuelve a `active`: si el motor dejara de emitir
esa alerta, se informaría `missing`. Prueba contra un clamd real:
`CLAMAV_HOST=<host> mvn test -Dtest='ClamAvClientRealTest#theLimitsAlert*'` (con
`CLAMAV_LIMITS_ALERT=missing` si ese clamd no tiene la alerta).

### ClamAV sin la alerta de contenido cifrado

**Síntoma:** alerta `AntivirusEncryptedAlertMissing` o `AntivirusEncryptedAlertUnchecked`, o en
`docker logs prisma-backend-core` un mensaje que empieza con `Antivirus:` y habla de contenido cifrado.

Es la misma comprobación que la de límites, aparte y con su propia muestra: un ZIP inofensivo (menos de 1 kB,
generado en memoria) cuya única entrada de texto está marcada como cifrada. Con `AlertEncrypted yes` clamd
contesta `Heuristics.Encrypted.Zip`; sin la alerta, `OK`. Corre con la misma frecuencia y tampoco bloquea
subidas.

- **Métrica:** `prisma_evidence_antivirus_encrypted_alert{state}`, con `active`, `missing` y `unknown`.
- **En el log de clamd** cada comprobación con la alerta activa deja una línea
  `instream(...): Heuristics.Encrypted.Zip FOUND` (otras 290 por día y por réplica). **No es una detección** ni
  un archivo de un usuario.
- **Qué prueba y qué no:** prueba que el clamd que contesta tiene `AlertEncrypted` activo y abre archivos
  comprimidos, con un ZIP. **No** prueba los otros formatos (PDF, 7z, RAR).

| Estado | Mensaje en el log | Qué hacer |
|---|---|---|
| `missing` | `clamd dio por limpia una muestra con contenido cifrado` | **recrear** `clamav` con la configuración vigente, como en la sección anterior. Con un clamd externo, `AlertEncrypted yes` en su `clamd.conf` y no desactivar `ScanArchive`. Lo subido mientras faltaba la alerta se revisa como en [«Despliegue de la alerta de contenido cifrado»](#despliegue-de-la-alerta-de-contenido-cifrado-del-antivirus), acotando por `uploaded_at` |
| `unknown` | `no se pudo comprobar la alerta de contenido cifrado de clamd: …` | igual que con la de límites |

Prueba contra un clamd real: `CLAMAV_HOST=<host> mvn test -Dtest='ClamAvClientRealTest#theEncryptedAlert*'`
(con `CLAMAV_ENCRYPTED_ALERT=missing` si ese clamd no tiene la alerta).

### Evidencias que siguen en cuarentena

**Síntoma:** la pantalla Evidencias avisa que un archivo lleva más de una hora sin analizarse, o
`prisma_evidence_quarantine_oldest_age_seconds` crece.

1. `docker logs prisma-backend-core` y buscar `cuarentena`. El historial de intentos está en memoria:
   reiniciar `backend-core` reintenta todo de inmediato.
2. Según el mensaje:

| Mensaje | Causa | Qué hacer |
|---|---|---|
| `ClamAV no responde` | clamd caído, arrancando o sin firmas | revisar el contenedor `clamav`; al volver se reanaliza solo |
| `ClamAV no pudo analizar la evidencia …: Read timed out` | el análisis tarda más que `CLAMAV_TIMEOUT` (60 s) | subir `CLAMAV_TIMEOUT` (pocos minutos como máximo) y recrear `backend-core`; por encima de unos 90 s la subida se corta antes que el antivirus si no se suben también los plazos de [«Tiempos de una subida»](../arquitectura/Arquitectura.md#6c-tiempos-de-una-subida) |
| `ClamAV no pudo analizar la evidencia …` con `size limit exceeded`, o `Broken pipe` / `Connection reset` | el archivo supera `CLAMD_CONF_StreamMaxLength` (105M) | subir ese límite (y `EVIDENCE_MAX_SIZE` si corresponde), o eliminar la evidencia y subir un archivo más chico |
| `ClamAV no puede analizar entera la evidencia …: Heuristics.Limits.Exceeded.<límite>` | el archivo, descomprimido, supera un límite de clamd; no es una detección | lo normal: eliminar la evidencia y subir uno más chico o dividido. Si el archivo es legítimo y hay que admitirlo, subir ese límite (`CLAMD_CONF_<límite>`, con `MaxFileSize` siempre por encima de `MaxScanSize`) y recrear `clamav`; luego reiniciar `backend-core`, porque si no el próximo intento puede demorar hasta 1 día. `MaxScanTime` puede deberse a carga del servidor y se reintenta solo |
| `ClamAV no puede analizar entera la evidencia …: Heuristics.Encrypted.<formato>` o `PRISMA.Encrypted.*` | contenido cifrado o protegido; no es una detección | eliminar la evidencia y subir una copia sin contraseña ni protección. No se libera sola |
| `ClamAV no puede analizar entera la evidencia …: PRISMA.Unreadable.*` o `PRISMA.Limits.*` | un ZIP anidado dañado, un método de compresión no admitido (LZMA y otros), un ZIP en formato ZIP64 (`PRISMA.Unreadable.Zip64`: clamd no abre esas entradas), o demasiados niveles o entradas | eliminar la evidencia, volver a comprimir con Deflate (el método estándar), sin ZIP64, y subirla |
| `… no se puede reanalizar: No existe el objeto …` | el archivo falta en el almacenamiento | restaurarlo desde el respaldo; si no se puede, eliminar la evidencia y volver a subirla |

Listado (solo lectura):

```sql
SELECT id, evaluation_id, file_name, file_size, storage_key, uploaded_at
FROM prisma.evidence WHERE scan_status = 'QUARANTINED' ORDER BY uploaded_at;
```

Las no analizables (límites, cifrado o comprimido que no se abre) se reconocen por `index_error` (`En cuarentena: el antivirus no puede analizar el
archivo entero …`) y las cuenta `prisma_evidence_quarantine_not_analyzable`. Siguen contando en
`prisma_evidence_quarantine_oldest_age_seconds` hasta que se eliminen.

No cambiar `scan_status` a mano: una evidencia sale de la cuarentena solo con un análisis completo.

## Cuentas con responsable de organización y auditor (conflicto de interés)

La combinación `ORG_RESPONSIBLE` + `AUDITOR` ya no se puede asignar, pero las cuentas que la tenían
no se modifican solas: no pueden auditar las organizaciones de las que son responsables. Para
listarlas (consulta de **solo lectura**):

```sql
SELECT u.id,
       u.email,
       u.first_name,
       u.last_name,
       u.enabled,
       EXISTS (SELECT 1 FROM prisma.user_roles a
                WHERE a.user_id = u.id AND a.role = 'PRISMA_ADMIN') AS es_administrador,
       string_agg(o.name, ', ' ORDER BY o.name) AS organizaciones
  FROM prisma.users u
  JOIN prisma.user_roles resp ON resp.user_id = u.id AND resp.role = 'ORG_RESPONSIBLE'
  JOIN prisma.user_roles aud ON aud.user_id = u.id AND aud.role = 'AUDITOR'
  LEFT JOIN prisma.user_organizations uo ON uo.user_id = u.id
  LEFT JOIN prisma.organizations o ON o.id = uo.organization_id
 GROUP BY u.id
 ORDER BY u.email;
```

Se puede correr dentro del contenedor, con las variables que ya tiene definidas:
`docker exec -it prisma-postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB"'`.

**Para regularizar una cuenta,** un `PRISMA_ADMIN` le quita uno de los dos roles desde
**Usuarios**; después no se puede volver a sumar. Sus otros datos se pueden editar sin tocar los
roles. El control es de la aplicación: no asignar la combinación desde la consola de Keycloak.

## Vínculo entre fichas y cuentas de Keycloak

La ficha de quien usa la aplicación es la vinculada a su cuenta de Keycloak (`keycloak_id`). El
correo solo vale para una ficha sin vincular, habilitada y con el correo verificado en Keycloak (ver
[`SECURITY.md`](../SECURITY.md#identidad-de-la-sesión-a-quién-corresponde-un-token)).

**Al actualizar un entorno existente:** desplegar `backend-core` y correr `make auth-policy` (sin ese
paso las personas siguen pudiendo cambiar su correo en Keycloak). Antes del despliegue,
[comparar los roles](#roles-de-keycloak-y-roles-guardados-en-prisma). Conviene hacer estas revisiones,
todas de solo lectura, antes del despliegue.

**En la base** (`docker exec -it prisma-postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB"'`):

```sql
-- 1. Una cuenta de Keycloak vinculada a más de una ficha: no va a resolver ninguna.
SELECT keycloak_id, string_agg(email, ', ') AS fichas
  FROM prisma.users WHERE keycloak_id IS NOT NULL
 GROUP BY keycloak_id HAVING count(*) > 1;

-- 2. Fichas sin vincular: se van a vincular en el próximo ingreso con el correo verificado.
SELECT email, enabled, created_at FROM prisma.users WHERE keycloak_id IS NULL ORDER BY email;

-- 3. Vínculos actuales, para comparar con la lista de cuentas de Keycloak.
SELECT keycloak_id, email, enabled FROM prisma.users WHERE keycloak_id IS NOT NULL ORDER BY email;

-- 4. Vínculos que se crearon al ingresar (lo esperable es la semilla y altas antiguas).
SELECT created_at, resource, ip_address FROM audit.audit_logs
 WHERE action = 'LINK_KEYCLOAK_ACCOUNT' ORDER BY created_at;
```

**En Keycloak:**

```bash
KC="docker exec -it prisma-keycloak /opt/keycloak/bin/kcadm.sh"
# Pide la contraseña del administrador de Keycloak.
$KC config credentials --server http://localhost:8080/auth --realm master --user <administrador>
# Cuentas del realm: id, usuario, correo, verificado, habilitado.
$KC get users -r prisma -q max=1000 --fields id,username,email,emailVerified,enabled --format csv --noquotes
# Cambios de perfil hechos por las propias personas (Keycloak guarda los eventos 30 días): mirar los
# que traigan previous_email / updated_email.
$KC get events -r prisma -q type=UPDATE_PROFILE -q max=1000
$KC get events -r prisma -q type=UPDATE_EMAIL -q max=1000
```

**Qué corregir:**

| Caso | Qué pasa | Cómo se regulariza |
|---|---|---|
| El `keycloak_id` de una ficha no es el `id` de la cuenta que usa esa persona (p. ej. se recreó la base de Keycloak y no la de PRISMA, o la cuenta se rehízo en la consola) | No puede usar la aplicación | Confirmar de quién es la cuenta y poner `keycloak_id = NULL` en esa ficha: se vincula en el próximo ingreso |
| Ficha sin vincular cuya cuenta tiene el correo sin verificar | No puede usar la aplicación | Confirmar de quién es la cuenta y marcar «Email verified» en la consola de Keycloak |
| Una cuenta vinculada a varias fichas | No resuelve ninguna | Dejar el `keycloak_id` solo en la ficha de su dueño y `NULL` en las demás; revisar qué se hizo con ellas en la bitácora |
| El correo o el usuario de la cuenta no coinciden con los de su ficha | La persona entra a su ficha, pero con otro correo | Averiguar quién lo cambió; guardar la ficha desde **Usuarios** vuelve a copiar a Keycloak el correo de PRISMA |

El `UPDATE` de `keycloak_id` es manual y solo con la identidad confirmada:

```sql
UPDATE prisma.users SET keycloak_id = NULL WHERE email = '<correo de la ficha>';
```

## Roles de Keycloak y roles guardados en PRISMA

`backend-core` concede solo los roles que están a la vez en el token y en `prisma.user_roles`, y no
deja usar la API a una cuenta sin ficha o con la ficha deshabilitada (ver
[`SECURITY.md`](../SECURITY.md#permisos-de-la-sesión-roles-y-estado-de-la-cuenta)). Los roles se
administran desde **Usuarios**: asignarlos solo en la consola de Keycloak no concede nada.

**Antes de actualizar un entorno existente,** con Keycloak y PostgreSQL levantados:

```bash
make role-differences
```

Es de solo lectura: compara los roles efectivos de cada cuenta del realm (directos, compuestos y de
grupos) con las fichas, y no lee `.env` (usa las variables de administrador del contenedor de
Keycloak; si esa contraseña se cambió después de instalar, exportar `PRISMA_KC_USER` y
`PRISMA_KC_PASSWORD`). Sale con `0` si nadie pierde permisos, `1` si hay casos y `2` si no se pudo
comprobar. Revisar también la cuenta semilla: tiene que quedar sin diferencias.

| Aviso | Cómo se regulariza (con la identidad y el rol confirmados) |
|---|---|
| Rol en Keycloak y no en la ficha | Si corresponde, un `PRISMA_ADMIN` lo asigna desde **Usuarios** (guarda en la ficha y sincroniza Keycloak). Si no, quitarlo en Keycloak |
| Sin ficha que le corresponda | Dar de alta la ficha desde **Usuarios**, o revisar el [vínculo](#vínculo-entre-fichas-y-cuentas-de-keycloak) si la ficha existe |
| Ficha deshabilitada con la cuenta habilitada | Habilitar la ficha desde **Usuarios** si la persona debe entrar; si no, deshabilitar la cuenta en Keycloak |
| Cuenta vinculada a varias fichas | Ver [vínculo](#vínculo-entre-fichas-y-cuentas-de-keycloak) |

Guardar un usuario desde **Usuarios** reemplaza sus roles de Keycloak por los de la ficha.

**Si ningún administrador puede entrar** (la ficha semilla perdió el rol o quedó deshabilitada), se
corrige en la base, con la identidad confirmada:

```sql
UPDATE prisma.users SET enabled = true WHERE id = 'b0000000-0000-0000-0000-000000000001';
INSERT INTO prisma.user_roles (user_id, role)
VALUES ('b0000000-0000-0000-0000-000000000001', 'PRISMA_ADMIN') ON CONFLICT DO NOTHING;
```

La cuenta de Keycloak también tiene que estar habilitada y tener `PRISMA_ADMIN`.

**Síntomas en la aplicación:** `401` con `ACCOUNT_DISABLED` = la ficha está deshabilitada (la
interfaz cierra la sesión). `403` con «Tu cuenta de acceso no corresponde a ningún usuario de
PRISMA» = no hay ficha para esa cuenta. `403` en una sola acción = el rol no está en la ficha o el
token es anterior a que se lo dieran (volver a ingresar).

## Bloqueo de cuenta por intentos fallidos (RF-AUTH-08)

Keycloak bloquea la cuenta tras **10 intentos fallidos consecutivos en 15 minutos** y la mantiene
bloqueada **15 minutos** (espera fija, sin crecimiento). Parámetros del realm `prisma`:

| Parámetro | Valor | Significado |
|---|---|---|
| `failureFactor` | 10 | intentos fallidos que bloquean |
| `maxDeltaTimeSeconds` | 900 | ventana en que se cuentan |
| `waitIncrementSeconds` = `maxFailureWaitSeconds` | 900 | bloqueo de 15 min, siempre igual |
| `minimumQuickLoginWaitSeconds` / `quickLoginCheckMilliSeconds` | 60 / 1000 | sin cambios: dos fallos con menos de 1 s de diferencia bloquean 60 s antes de llegar a los 10 |

Están en `infra/keycloak/realm-prisma.json` (entornos nuevos) y se aplican en los existentes con
`make auth-policy`; `make auth-policy-status` los compara con lo esperado.

**Desbloquear a un usuario** sin esperar los 15 minutos: el `PRISMA_ADMIN` abre **Usuarios** y usa el
botón con el candado abierto («Desbloquear cuenta») de la fila. Queda registrado como
`UNLOCK_USER` en la bitácora. Si la cuenta no estaba bloqueada, la pantalla lo avisa y no cambia
nada. Solo el administrador global puede hacerlo (no el `ORG_RESPONSIBLE`).

**Qué ve quien intenta entrar.** Keycloak no avisa que una cuenta está bloqueada (es por diseño: así
nadie puede averiguar qué cuentas existen): responde con el mismo error que para una contraseña
incorrecta o un usuario inexistente. Por eso el texto de ese error explica la política
(«Invalid username or password. After 10 failed attempts in a row the account is locked for 15
minutes.») y se define en el tema de login `prisma` (`infra/keycloak/themes/prisma/login/messages/`;
hay una versión en español lista para cuando se habilite el español en el realm). Los números del
texto (10 intentos, 15 minutos) son los de la tabla de arriba: si se cambian, hay que cambiarlos
también en esos archivos. El tema se asigna al realm con `make auth-policy`.

**Qué ve el administrador.** La lista de **Usuarios** muestra el estado real de cada cuenta: una
cuenta bloqueada figura como «Cuenta bloqueada · Hasta las HH:MM» en la columna Acceso (no «Puede
iniciar sesión») y su candado se resalta en rojo; las demás lo muestran atenuado. El backend lo
consulta a Keycloak por cada usuario de la página (`locked` y `lockedUntil` en `GET /api/users`); si
Keycloak no responde, esa fila queda sin marca en vez de fallar la lista.

**Al probar el bloqueo, tené en cuenta el límite de NGINX** (sección siguiente): el login admite una
ráfaga (`burst`) de 15 intentos seguidos por IP, más que los 10 fallos que bloquean la cuenta, así
que probando a mano el bloqueo de Keycloak llega antes que cualquier rechazo de NGINX. Pasados esos
15, NGINX deja pasar un intento cada 3 segundos (20 por minuto) y rechaza el resto con `429`; lo que
NGINX rechaza no llega a Keycloak y no cuenta para el bloqueo. Dos fallos con menos de 1 segundo de
diferencia activan además la espera de acceso rápido (60 s): al probar, dejá más de 1 segundo entre
intentos. Para llegar a 10 fallos sin tocar nada de NGINX también se puede probar contra Keycloak
directo (puerto 8180).

## Política de contraseñas (RF-AUTH-02)

Reglas y alcance: [`SECURITY.md`](../SECURITY.md#política-de-contraseñas-rf-auth-02). Se aplica con
`make auth-policy` (reemplaza la política de contraseñas completa del realm e imprime la anterior) y
se verifica con `make auth-policy-status`. En Swarm u otro nombre de contenedor:
`KEYCLOAK_CONTAINER=<nombre> scripts/keycloak/apply-auth-policy.sh`.

- **Nadie queda obligado a cambiar la contraseña** al aplicarla.
- En un realm **recién importado**, la cuenta semilla sí tiene que cambiarla en el primer ingreso
  (acción `UPDATE_PASSWORD` en `realm-prisma.json`). La inicial es la de
  `KEYCLOAK_SEED_ADMIN_PASSWORD` del `.env`, propia de cada instalación (ver
  [`SECURITY.md`](../SECURITY.md#clave-inicial-de-la-cuenta-semilla)).
- **Keycloak no arranca en una instalación nueva** con `invalidPasswordMin...Message` mientras
  importa el realm: falta `KEYCLOAK_SEED_ADMIN_PASSWORD` o no cumple la política. Correr
  `bash scripts/ensure-seed-password.sh` (si hay un valor que no cumple, vaciarlo antes) y volver a
  levantar; el import fallido no deja el realm a medias.
- **Se perdió la contraseña de `admin@prisma.local`:** restablecerla en la consola de Keycloak
  (realm `prisma` → Users → Credentials, con el usuario de `KEYCLOAK_ADMIN`). Cambiar la variable
  del `.env` no la modifica.
- «La contraseña no puede repetir ninguna de las últimas 5» al restablecerle la clave a alguien: se
  eligió una que ya usó (la vigente incluida). Generar otra.
- Un alta con contraseña temporal no se puede volver «permanente» fijando la misma contraseña: la
  temporal ya cuenta en el historial.

## Rate limiting de login (RNF-07)

NGINX limita los intentos de login **por IP** (zona `auth_login`, ver `infra/nginx/nginx.conf` y
`infra/nginx/conf.d/prisma-locations.inc`):

| Parámetro | Valor | Significado |
|---|---|---|
| `rate` | `20r/m` | en régimen, un intento cada 3 segundos (20 por minuto) |
| `burst` | `15` (`nodelay`) | los primeros 16 intentos seguidos de una IP pasan sin esperar |
| código al rechazar | `429` | `limit_req_status` / `limit_conn_status` (antes 503) |

Se aplica solo al endpoint donde Keycloak procesa usuario/contraseña del formulario de login
(`/auth/realms/*/login-actions/authenticate`) — no al endpoint de token
(`protocol/openid-connect/token`), que también usa el refresh silencioso de sesión del frontend y
no debe verse afectado. Esto es independiente de la protección de fuerza bruta de Keycloak
(sección anterior), que es por cuenta/usuario tras varios fallos; este límite de NGINX es por IP,
sin importar a qué usuario se le esté probando la contraseña. El `burst` es mayor que los 10 fallos
con que Keycloak bloquea una cuenta a propósito: así el bloqueo de la cuenta llega antes que el
rechazo de NGINX. Como es por IP, varias personas detrás de la misma IP (una red o una VPN)
comparten el cupo.

El resto de los límites de NGINX: `/api/` admite 30 solicitudes por segundo por IP (`burst=50`) y
hasta 20 conexiones simultáneas. Todos rechazan con `429`. `backend-ai` no se publica por NGINX:
solo lo llama `backend-core` por la red interna.

**Síntoma si se excede:** NGINX responde `429 Too Many Requests` (en el login, el navegador muestra
esa página de NGINX). Esos intentos no llegan a Keycloak. La zona de rate limiting vive en memoria
compartida: para levantar el límite antes de que se libere solo basta con esperar unos segundos, o
reiniciar el contenedor (`docker compose restart nginx`). Cambiar `rate`/`burst` no requiere
reiniciar: se edita el archivo (está montado en el contenedor), se valida con
`docker exec prisma-nginx nginx -t` y se recarga con `docker exec prisma-nginx nginx -s reload`.

## Backup y recuperación (RNF-13)

```bash
make backup    # corrida manual inmediata: pg_dump + espejo del bucket de evidencias a backups/
make restore   # restaura Postgres + evidencias desde el backup MÁS RECIENTE en backups/
```

El respaldo corre automáticamente **una vez al día** (Ofelia, servicio `backup-scheduler`, perfil
`management` o `full`) ejecutando `scripts/backup/backup.sh` dentro del contenedor
`backup-runner` — el mismo script que corren los `make` de arriba a mano. Cada corrida genera, en
`./backups/`:

- `postgres_<timestamp>.sql.gz` — dump completo de Postgres.
- `evidences_<timestamp>/` — espejo completo del bucket `prisma-evidences` de RustFS (vía `aws s3
  sync` contra el endpoint de RustFS, el mismo protocolo S3 que ya usa `backend-core` para
  subir/bajar evidencia).

Cada corrida verifica la integridad del dump de Postgres (`gzip -t` + que no haya quedado vacío)
antes de darlo por bueno; si falla esa verificación, si el dump queda corrupto, o si no se pudo
espejar el bucket de evidencias, el script termina con exit code distinto de cero y, si está
configurada `BACKUP_ALERT_WEBHOOK_URL` (ver `.env.example`), notifica el fallo por webhook
(Slack/Discord/Teams-compatible).

Los backups con más de `BACKUP_RETENTION_DAYS` días (30 por defecto, ver `.env.example`) se borran
al final de cada corrida. `make restore` toma siempre el dump de Postgres y el espejo de
evidencias más recientes; para restaurar un punto en el tiempo específico, correr
`scripts/backup/restore.sh` a mano dentro del contenedor apuntando al timestamp deseado.

## Retención de la bitácora (RF-TRZ-04)

Los registros de `audit.audit_logs` se retienen **al menos 365 días**. Lo garantiza el motor, no
solo el código: el trigger `trg_audit_logs_retention` (migración
`V31__audit_log_retention.sql`) rechaza cualquier `DELETE` de una fila con menos de 365 días,
venga de la aplicación, de un script o de una consola. El error que se ve es:

```
ERROR:  RF-TRZ-04: los registros de la bitácora se retienen al menos 365 días (registro <id> del <fecha>)
```

Los backups diarios (30 días, ver arriba) no cubren por sí solos este período: la copia de los 12
meses vive en la propia base.

**Purga de registros vencidos (opcional, solo si el volumen lo justifica).** La aplicación nunca
purga sola. Si hace falta liberar espacio, borrar únicamente lo que ya cumplió el período, tras un
`make backup`:

```sql
DELETE FROM audit.audit_logs WHERE created_at < now() - INTERVAL '365 days';
```

Si la condición alcanzara alguna fila más nueva, el trigger aborta el `DELETE` completo y no se
borra nada. `TRUNCATE` no pasa por el trigger: no usarlo sobre esta tabla salvo en mantenimiento
deliberado (p. ej. reinicializar un ambiente de pruebas).

## Identidad visual de los correos de Keycloak (PRI-366)

Los correos que envía Keycloak (recuperación de contraseña, verificación de email, etc.) usan
el theme `prisma` (`infra/keycloak/themes/prisma/email/`), montado al contenedor vía
`docker-compose.yml` y activado con `"emailTheme": "prisma"` en `realm-prisma.json`. Solo se
sobrescribe `email/html/template.ftl` (el wrapper que envuelve todos los correos) con una banda
de color + el wordmark "PRISMA" — el contenido de cada correo (textos, botones, links) sigue
viniendo del theme `keycloak` por defecto (`parent=keycloak`), así que alcanza con ese único
archivo para que **todos** los correos, incluido "¿Olvidaste tu contraseña?", queden con la
identidad visual de PRISMA.

**Cómo probarlo:**
1. `make up` (o el target que levante el perfil `security`/`full`, que incluye Keycloak).
2. Si existe el botón "Enviar correo de prueba" en la configuración de SMTP del panel de admin,
   usarlo apunta a probar la conexión SMTP en sí (PRI-362), no este theme — no sirve para ver el
   branding.
3. Para ver el theme real: en la pantalla de login, click en "¿Olvidaste tu contraseña?",
   ingresar un email de un usuario existente, y revisar la bandeja de ese usuario. El correo
   debe mostrar la banda azul oscuro con "PRISMA" en el encabezado.

**Si el cambio no se refleja:** Keycloak en `start-dev` (el modo que usa este proyecto, ver el
`command` del servicio `keycloak`) desactiva el cache de temas por defecto, así que un cambio en
los archivos del theme se toma sin reiniciar el contenedor — alcanza con refrescar/reintentar el
envío. Si corre en modo `start` (producción, cache de temas activado), hay que reiniciar el
contenedor de Keycloak (`docker compose restart keycloak`) después de cambiar cualquier archivo
de `infra/keycloak/themes/`.

## Publicar una versión de los términos de uso y privacidad

El texto vigente es `apps/backend-core/src/main/resources/agreement/agreement.md`. Empieza con un
encabezado:

```
---
version: "1.0"
status: aprobado
---
```

1. Reemplazar el texto y cambiar `version` (hasta 20 caracteres: letras, números, punto y guion). Si el
   cuerpo repite la versión en una línea «**Versión:**», tiene que coincidir.
2. `status` es `preliminar` o `aprobado`. Mientras sea `preliminar` la pantalla muestra «Texto preliminar,
   en validación».
3. Revisar con `bash scripts/check-agreement.sh`: avisa si el estado no es `aprobado` o si quedan campos
   `[POR COMPLETAR]`. Los despliegues de producción muestran el mismo aviso, sin interrumpirse.
4. Antes de publicar, confirmar que lo que afirma el texto coincide con la instalación (proveedores,
   grabación de sesiones, plazos de conservación, anonimización).
5. Construir y desplegar `backend-core`: el archivo va dentro de la imagen. Un encabezado mal formado
   impide que arranque.

Al cambiar `version`, **todas las cuentas tienen que aceptar de nuevo**, incluso quienes tienen una sesión
abierta (la web les muestra la pantalla en su siguiente petición). Cambiar el texto sin cambiar la versión
no pide aceptar otra vez. Con varias réplicas, durante la actualización conviven las dos versiones: hacerlo
en un momento de poco uso. Después de una versión nueva, volver a ejecutar `make perf-setup` antes de las
pruebas de performance.

Quién aceptó qué versión:

```sql
SELECT u.email, a.version, a.accepted_at
FROM prisma.agreement_acceptances a LEFT JOIN prisma.users u ON u.id = a.user_id
ORDER BY a.accepted_at DESC;
```

El enlace a los términos de la pantalla de ingreso es parte del tema de Keycloak: con Keycloak en modo
`start` (producción) hay que reiniciarlo para que tome el cambio del tema
(`docker compose restart keycloak`). El enlace apunta a `/terminos` en el mismo origen, así que funciona
detrás de NGINX; con Keycloak accedido directo en otro puerto (desarrollo con Vite) no encuentra la página.

## Rotación de secretos (JWT/DB)

1. Actualizar el valor en Keycloak y en `.env` — **excepción:** `KEYCLOAK_ADMIN_CLIENT_SECRET` no
   se puede rotar sólo en `.env` (ver [`SECURITY.md`](../SECURITY.md) y
   [`Certificados-TLS.md`](Certificados-TLS.md)); hay que cambiarlo también en Keycloak (Admin
   Console → Clients → `prisma-backend` → Credentials → Regenerate) o en tu copia de
   `realm-prisma.json` antes del primer `--import-realm`.
2. `make restart`
3. Todos los usuarios deben re-loguearse.

## Sellado de los PDF (RF-REP-06, PRI-314)

Los PDF de los reportes salen firmados por PRISMA y por el usuario que los descarga (ver
[`API.md`](../arquitectura/API.md)). Operación:

- **Activarlo.** `make report-signing-cert` emite el certificado intermedio «PRISMA – Sellado de
  reportes» con la CA interna y lo guarda, con su cadena, en `infra/tls/signing/report-signing.p12`
  (ignorado por git; solo contiene la clave del certificado intermedio, nunca la de la CA raíz). El
  comando imprime una contraseña si no se le da `PDF_SIGNING_KEYSTORE_PASSWORD`. Poner en el `.env`
  `PDF_SIGNING_ENABLED=true` y esa contraseña, y recrear: `docker compose up -d --force-recreate
  backend-core`. Requiere haber corrido antes `make certs` (necesita `infra/tls/ca.key`).
- **Producción.** `docker-compose.prod.yml` fija `PDF_SIGNING_ENABLED=true`: si el keystore falta o
  la contraseña no es la correcta, `backend-core` no arranca (se prefiere no arrancar a emitir
  reportes sin firma sin que nadie lo note). En desarrollo, sin la variable, los reportes salen sin
  firmar y el log avisa.
- **Verificar un PDF.** En **Reportes → Verificar documento** se sube el PDF y se ve si fue sellado
  por PRISMA, firmado por el usuario, no se modificó y la emisión figura en la bitácora. Lo mismo
  por API: `POST /api/reports/verify`.
- **Los lectores de PDF** (Adobe Reader, etc.) mostrarán «firma válida, identidad desconocida»
  hasta que se importe `infra/tls/ca.crt` como raíz de confianza; la verificación de PRISMA no
  depende de eso.
- **Rotación y vencimiento.** El certificado dura 5 años (`CERT_DAYS`). Para renovarlo se repite
  `make report-signing-cert` (pide confirmación) y se recrea `backend-core`. Los PDF firmados antes
  siguen verificándose mientras la CA raíz sea la misma. **Regenerar la CA** (`make certs-force`)
  obliga a emitir de nuevo el certificado de sellado, y los PDF anteriores dejan de verificarse
  como de confianza.
- **El PDF verificado debe ser el descargado tal cual.** Abrirlo y volver a guardarlo, imprimirlo a
  PDF o editarlo cambia su contenido y la verificación lo marca como modificado.

## SLOs objetivo

- Disponibilidad: 99.5%
- Latencia p95 API: < 500 ms
- Backup Postgres + evidencias (RustFS): diario, retención 30 días (ver arriba)

## Alertas y monitoreo

Prometheus evalúa las reglas de `infra/monitoring/prometheus/rules/` (`availability.yml`,
`saturation.yml`, `security.yml`) y manda lo que dispara a Alertmanager, que las envía por correo.
Las alertas activas se ven en Grafana → carpeta PRISMA → **«PRISMA · Estado general y alertas»**.

| Tablero | Qué muestra |
|---|---|
| Estado general y alertas | Alertas activas, estado de cada servicio (ACTIVO/CAÍDO), saturación del host, contenedores, API |
| Seguridad: DoS y fuerza bruta | Peticiones y 429 de NGINX, logins fallidos de Keycloak, 401/403 de la API, conexiones TCP |
| Elasticsearch | Estado del clúster, shards, heap, indexación y búsquedas |
| Observabilidad y sondas | Prometheus, Alertmanager, Loki, Promtail, Grafana, Keycloak y latencia de las sondas |

**Qué alerta:** servicio caído (`ServiceDown`, `ProbeDown`, `ContainerNotRunning`), saturación de
CPU, memoria, disco, conexiones de PostgreSQL, heap de la JVM y Redis, errores 5xx y latencia de la
API, y seguridad: DoS (`DosRateLimit*`, `RequestFloodSpike`, `TcpConnectionsFlood`,
`SynFloodSuspected`) y fuerza bruta (`LoginFailuresHigh`, `BruteForceInProgress`,
`LoginRateLimitHit`, `ApiUnauthorizedSpike`). Del antivirus: `AntivirusLimitsAlertMissing` y
`AntivirusLimitsAlertUnchecked` (ver [«ClamAV sin la alerta de límites»](#clamav-sin-la-alerta-de-límites)),
`AntivirusEncryptedAlertMissing` y `AntivirusEncryptedAlertUnchecked` (ver
[«ClamAV sin la alerta de contenido cifrado»](#clamav-sin-la-alerta-de-contenido-cifrado)).
Los umbrales están en cada regla.

**Correo:** por defecto las alertas llegan a Mailpit (buzón de pruebas, <http://localhost:8025>).
Para producción se definen en `.env` `ALERT_EMAIL_TO`, `ALERT_SMTP_FROM`, `ALERT_SMTP_SMARTHOST`,
`ALERT_SMTP_USER`, `ALERT_SMTP_PASSWORD` y `ALERT_SMTP_REQUIRE_TLS` (cuenta propia del sistema).

**Probar las alertas:** detener un servicio (`docker stop prisma-pgadmin`) dispara `ProbeDown` al
minuto; 25 logins fallidos seguidos disparan `LoginFailuresHigh`. Tras recrear contenedores,
`docker exec prisma-nginx nginx -s reload` si `/auth` responde 502.

Validar las reglas: `promtool check rules infra/monitoring/prometheus/rules/*.yml`.

## Bloqueo automático de IPs (fail2ban)

El contenedor `prisma-fail2ban` lee el `access.log` de NGINX y bloquea las IPs que abusan de la plataforma. Un bloqueo agrega `deny <IP>;` a la lista que NGINX incluye (`/etc/nginx/banlist/f2b.conf`) y recarga NGINX con una señal HUP. La IP bloqueada recibe 403.

| Jail | Qué detecta | Umbral | Bloqueo |
|---|---|---|---|
| `prisma-nginx-ratelimit` | Respuestas 429 (límite de tasa de NGINX) | 30 en 1 min | 10 min |
| `prisma-nginx-login` | 429 en `login-actions/authenticate` (fuerza bruta contra el formulario) | 5 en 5 min | 30 min |
| `prisma-nginx-scan` | 401, 403 o 404 (escaneo o credenciales robadas), sin contar `/assets/` | 120 en 1 min | 10 min |

Cada reincidencia duplica el tiempo de bloqueo, hasta un máximo de 24 h. Los bloqueos se guardan en el volumen `prisma-fail2ban-data` y se restauran al reiniciar el contenedor.

- Ver las IPs bloqueadas: `docker exec prisma-fail2ban fail2ban-client banned`
- Estado de un jail: `docker exec prisma-fail2ban fail2ban-client status prisma-nginx-ratelimit`
- Desbloquear una IP: `docker exec prisma-fail2ban fail2ban-client unban <IP>`
- Probar un filtro contra el log: `docker exec prisma-fail2ban fail2ban-regex /logs/access.log prisma-nginx-ratelimit`
- Cada bloqueo dispara la alerta `Fail2banIpBanned` (dashboard y correo).

Notas:
- Para que no se bloquee a los administradores, poner sus IPs en `F2B_IGNORE_IPS` (`.env`).
- Si NGINX queda detrás de otro proxy o balanceador, todas las peticiones llegan con la IP de ese proxy: agregarla a `F2B_IGNORE_IPS` o configurar `real_ip` en NGINX antes de usar fail2ban (con Cloudflare Tunnel, desplegar con `docker-compose.cloudflare.yml`, que ya lo hace).
- El contenedor usa el socket de Docker solo para enviar la señal de recarga a `prisma-nginx`. El log compartido se vacía solo cuando supera los 50 MB.
- Protege contra el abuso de una IP o de pocas IPs. No reemplaza una protección de red contra un DDoS volumétrico (CDN o proveedor).

## Configuración de alertas desde la plataforma

El administrador define a dónde y cómo se envían las alertas desde **Configuración → Alertas del sistema**, sin editar archivos:

- Destinatarios (hasta 10), servidor SMTP, puerto, remitente, usuario, contraseña y TLS.
- **Guardar configuración** valida los datos, reescribe la configuración de Alertmanager y la recarga sin reiniciarlo.
- **Enviar alerta de prueba** comprueba la conexión con el servidor SMTP y manda una alerta `PruebaDeCorreo` a los destinatarios guardados (llega en menos de un minuto).
- Los correos de cambio y recuperación de contraseña son otra configuración (pestaña **Correo electrónico**, SMTP de Keycloak).

Cómo funciona:

- backend-core y Alertmanager comparten el volumen `prisma-alertmanager-config`. Un contenedor de arranque (`alertmanager-config-init`) le da permisos para los dos.
- Los datos (menos la contraseña) se guardan en la tabla `prisma.alert_settings`. La contraseña SMTP solo se escribe en el archivo `smtp_password` del volumen, nunca en la base de datos ni en las respuestas de la API.
- Hasta la primera vez que se guarda, Alertmanager usa los valores de `ALERT_*` del `.env` (por defecto, el buzón de pruebas Mailpit). Después, manda lo guardado en la plataforma y esas variables dejan de usarse. El archivo `.managed` del volumen marca ese cambio.
- Al arrancar, backend-core vuelve a escribir la configuración de Alertmanager con lo guardado, para que no quede desfasada si cambia la plantilla.
- Para volver a los valores del `.env`: borrar `.managed` del volumen y reiniciar Alertmanager.

## Portainer: administrador inicial

Portainer se bloquea («instance timed out for security purposes») si nadie crea el administrador en los 5 minutos siguientes a cada arranque. Para que no pase, el compose lo crea al arrancar con la contraseña del archivo `.secrets/portainer_admin_password` (ignorado por git). Usuario: `admin`.

- En un entorno nuevo, crear el archivo antes de levantar Portainer: `mkdir -p .secrets && openssl rand -base64 24 | tr -d "/+=
" > .secrets/portainer_admin_password`.
- Ver la contraseña: `cat .secrets/portainer_admin_password`.
- La contraseña se aplica solo cuando Portainer todavía no tiene administrador. Para cambiarla después, hacerlo desde la propia interfaz (Users).

## Alta disponibilidad con Docker Swarm (un solo servidor)

El stack `docker-stack.yml` corre sobre un Swarm de un único nodo. Da 2 réplicas de `backend-core`, `frontend` y `keycloak` (configurables con `BACKEND_CORE_REPLICAS`, `FRONTEND_REPLICAS`, `KEYCLOAK_REPLICAS`), actualizaciones sin corte (`start-first` con vuelta atrás automática) y reposición de réplicas caídas. **No protege contra la caída del servidor**: si el host cae, cae todo.

| Servicio | Réplicas | Actualización |
|---|---|---|
| `backend-core`, `frontend`, `keycloak` | 2 | `start-first`, sin corte |
| `nginx` | 1 (puertos en modo `host` para conservar la IP real) | `stop-first`, corte de unos segundos |
| `backend-ai`, `clamav`, `postgres`, `keycloak-db`, `redis`, `rustfs`, `ollama`, `fail2ban` | 1 | `stop-first` |

Las herramientas de monitoreo, SonarQube, Portainer y pgAdmin siguen en `docker-compose.yml`; se unen a la red `prisma-net` (overlay attachable) del stack.

Despliegue y operación:

```bash
make swarm-deploy        # no construye: usa imágenes ghcr.io/$GHCR_ORG/prisma-*:$TAG (TAG = commit actual por defecto)
make swarm-ps            # estado de servicios y tareas
make swarm-down          # quita el stack (los volúmenes se conservan)
```

- Las imágenes se construyen y se suben antes con una etiqueta de versión; `latest` no se usa.
- Los volúmenes conservan los nombres `prisma-*` de Compose, así que migrar desde Compose reutiliza los datos. Detener primero el stack de Compose.
- `backend-core` usa ShedLock (tabla `shedlock`): con 2 réplicas, el sondeo de logins fallidos y el reanálisis de evidencias corren una sola vez.
- Keycloak forma un clúster Infinispan con `KC_CACHE_STACK=jdbc-ping`: la sesión sobrevive a la caída de una réplica.
- Con Cloudflare Tunnel, los puertos en modo `host` escuchan en todas las interfaces (Swarm no permite fijar `127.0.0.1`). Cerrar `NGINX_HTTPS_PORT` y `NGINX_HTTP_PORT` hacia fuera con el firewall del servidor y dejar entrar solo a `cloudflared`.
- Fail2ban avisa a nginx buscando el servicio Swarm `prisma_nginx` por etiqueta.
- Primer despliegue sobre una base de Keycloak vacía: desplegar con `KEYCLOAK_REPLICAS=1` y subir a 2 después. Con 2 réplicas desde cero, ambas crean el esquema a la vez y una se reinicia sola (se recupera, pero queda ruido en los logs).
- Keycloak ancla JGroups a la interfaz de la red overlay (`-Djgroups.bind.address=match-interface:eth0`). Sin eso, los nodos se anuncian con la IP de `docker_gwbridge` y no se ven entre sí.
- nginx reintenta sin límite al arrancar: Swarm solo resuelve el nombre de un servicio cuando ya tiene tareas en marcha, y nginx falla si algún upstream no resuelve.
- Para probar en paralelo a un entorno existente: `STACK`, `VOLUME_PREFIX`, `NETWORK_NAME`, `NGINX_HTTP_PORT`, `NGINX_HTTPS_PORT` y `RESOLVE_IMAGE=never` (imágenes locales) se pueden pasar por entorno a `scripts/swarm/deploy.sh`, y pisan lo que diga el `.env`.

## Referencias

- Setup completo del entorno: [`Dev-Config.md`](../desarrollo/Dev-Config.md)
- Modelo de seguridad y endurecimientos recientes: [`SECURITY.md`](../SECURITY.md)
- Testing (automatizado + metodología manual que encontró varios de estos incidentes): [`Testing.md`](../desarrollo/Testing.md)
