# Pasar a producción

Lista de control para dejar un servidor en producción. No repite la instalación: el detalle está en
[`Ambientes-Despliegue.md`](Ambientes-Despliegue.md),
[`PUBLICACION-CLOUDFLARE.md`](PUBLICACION-CLOUDFLARE.md),
[`Certificados-TLS.md`](Certificados-TLS.md) y [`RUNBOOK.md`](RUNBOOK.md).

## 1. Elegir el comando

| Comando | Qué hace | Qué no hace |
|---|---|---|
| `make prod-up` | Genera las contraseñas que sigan en su valor inicial y levanta `docker-compose.yml` + `docker-compose.prod.yml` (perfil `full`) | No suma `docker-compose.cloudflare.yml` (los puertos no quedan restringidos a la VPN) ni ajusta las variables del dominio |
| `make deploy-cloudflare DOMINIO=<dominio> PROD=1` | Ajusta las variables del dominio en el `.env`, levanta los tres archivos de compose y comprueba la salud de `backend-core`, el issuer y NGINX | Solo genera la clave inicial de la cuenta semilla; **no genera las demás contraseñas**: correr antes `make prod-secrets` |

En un servidor publicado con Cloudflare Tunnel usar siempre el segundo: `make prod-up` recrea los
contenedores sin las restricciones de ese archivo.

`PROD=0` es el valor por defecto de `deploy-cloudflare` y **no** es producción. El script informa el
entorno al empezar y, sin `PROD=1`, avisa en un recuadro. Esto incluye el caso `ENV=production` con
`PROD=0`: la web se presenta como producción, pero no se usa `docker-compose.prod.yml`.

> En un servidor de producción no usar `make up`, `make restart` ni `docker compose up` sin
> `-f docker-compose.prod.yml`: vuelven a la configuración de desarrollo. Esto vale también para los
> procedimientos del [`RUNBOOK.md`](RUNBOOK.md) que recrean contenedores de esa forma: aplicar el
> cambio repitiendo el comando de despliegue de producción.

## 2. Partir de una base limpia

**Desplegar en producción no borra los datos de prueba.** Los volúmenes de Docker (`prisma-*`) se
conservan: organizaciones, usuarios, evaluaciones, evidencias y cuentas de Keycloak siguen ahí, y las
etiquetas de desarrollo desaparecen igual.

- **Recomendado:** un servidor sin volúmenes previos de PRISMA y un `.env` nuevo a partir de
  `.env.example`. En el primer arranque se cargan el esquema, el catálogo MCU 5.0, los perfiles y un
  único usuario, el semilla.
- **Si se reutiliza un servidor de pruebas:** respaldar antes lo que haga falta
  ([respaldos](RUNBOOK.md#backup-y-recuperación-rnf-13)). `make nuke` es **destructivo e
  irreversible**: borra todos los volúmenes de PRISMA (también los modelos de Ollama) y además
  ejecuta `docker volume prune -f` en la máquina. No borra `.env`, `.secrets/`, `infra/tls/` ni
  `backups/`.
- No correr en producción `make restore` sobre un respaldo del ambiente de pruebas.

## 3. Antes del primer despliegue

1. `cp .env.example .env` y completar:

   | Variable | Nota |
   |---|---|
   | `ENV=production` | `docker-compose.prod.yml` ya fija `APP_ENV=production`; así el `.env` no lo contradice |
   | `GHCR_ORG`, `TAG` | Producción usa las imágenes publicadas en GHCR. Sin `TAG` se usa `latest` (se publica desde `main`). Para una versión fija, `build-and-push.yml` etiqueta sin la `v` (`1.2.0`) `[POR VERIFICAR en GHCR]` |
   | `PRISMA_APP_URL` | `https://<dominio>`. La usan las invitaciones por correo y **ninguno de los dos comandos la ajusta** |
   | `PUBLIC_BASE_URL`, `KEYCLOAK_ISSUER_URL`, `CORS_ALLOWED_ORIGINS`, `KEYCLOAK_TRUSTED_ISSUERS` | `deploy-cloudflare` las ajusta; con `make prod-up` se completan a mano |
   | `INTERNAL_BIND_IP`, `SERVICES_ALLOWED_CIDRS`, `F2B_IGNORE_IPS` | Ver [variables del VPS](PUBLICACION-CLOUDFLARE.md#variables-del-env-del-vps) |
   | `KEYCLOAK_SEED_ADMIN_PASSWORD` | Dejar vacía: se genera una propia de la instalación ([detalle](../SECURITY.md#clave-inicial-de-la-cuenta-semilla)) |
   | `SMTP_*` | Correo de cuentas ([`Notificaciones-Email.md`](Notificaciones-Email.md)) |
   | `ALERT_EMAIL_TO`, `ALERT_SMTP_*` | Por defecto las alertas van a Mailpit, el buzón de pruebas |

2. Certificados: `make certs` y `make report-signing-cert`; copiar al `.env` la contraseña que
   imprime el segundo (`PDF_SIGNING_KEYSTORE_PASSWORD`). En producción el sellado de PDF es
   obligatorio: sin keystore válido `backend-core` no arranca
   ([detalle](RUNBOOK.md#sellado-de-los-pdf-rf-rep-06-pri-314)).
3. Iniciar sesión en GHCR si las imágenes lo requieren ([`Ambientes-Despliegue.md`](Ambientes-Despliegue.md)).

## 4. Desplegar

```bash
# Sin Cloudflare Tunnel
make prod-up

# Con Cloudflare Tunnel
make prod-secrets
make deploy-cloudflare DOMINIO=prisma.tudominio.com PROD=1
```

Las contraseñas generadas se muestran **una sola vez**: guardarlas en un gestor de contraseñas, en
particular `KEYCLOAK_ADMIN_PASSWORD`. Qué se genera y qué pasa si ya hay volúmenes:
[contraseñas de producción](Ambientes-Despliegue.md#contraseñas-de-producción). La clave inicial de
`admin@prisma.local` no se muestra: está en `KEYCLOAK_SEED_ADMIN_PASSWORD` del `.env` del servidor.

## 5. Después del primer arranque

1. **Entrar enseguida con el usuario semilla**, con la clave de `KEYCLOAK_SEED_ADMIN_PASSWORD`;
   Keycloak obliga a cambiarla en ese primer ingreso. Hacerlo por la VPN antes de publicar la ruta en
   Cloudflare. Después, PRISMA pide aceptar los términos de uso y la política de privacidad vigentes.
   Esa clave solo se usa al importar el realm por primera vez: en un servidor que conserva el realm,
   la contraseña de la cuenta no cambia, y si sigue siendo el valor inicial que antes traía el
   repositorio (queda en el historial de git) hay que cambiarla a mano, igual que la de cualquier
   servicio que todavía lo use.
2. `make mfa-enable` y `make mfa-status`
   ([MFA](../SECURITY.md#mfa-totp-obligatoria-por-rol)).
3. `make auth-policy` y `make auth-policy-status`, con Keycloak levantado. Aplica la política de
   contraseñas (RF-AUTH-02), la vigencia del enlace de recuperación, el bloqueo de cuenta, que solo
   los administradores editen correo y usuario, el tema y el idioma del login y el SMTP del realm. Un
   realm recién importado ya trae la política; en cada ambiente existente hay que correrlo. Antes, en
   un ambiente con datos, correr `make role-differences` y las revisiones de
   [vínculo entre fichas y cuentas](RUNBOOK.md#vínculo-entre-fichas-y-cuentas-de-keycloak).
4. Rotar `KEYCLOAK_ADMIN_CLIENT_SECRET`, que no se genera solo
   ([cómo](Ambientes-Despliegue.md#contraseñas-de-producción)).
5. Con Cloudflare, restringir las URI del cliente `prisma-frontend`
   ([paso 7](PUBLICACION-CLOUDFLARE.md#7-keycloak)).
6. Descargar los modelos de IA: `make pull-llm`.

## 6. Usuario semilla (`admin@prisma.local`)

Es el administrador global creado en la instalación. La aplicación no permite eliminarlo ni
deshabilitarlo, cambiarle el correo ni quitarle el rol de administrador de la plataforma, y sus datos
(incluida la contraseña) solo los edita la propia cuenta. Su correo no es un buzón real, así que
«¿Olvidaste tu contraseña?» no sirve para recuperarlo.

**Recuperar la contraseña desde la consola de Keycloak:**

1. Abrir la consola, preferentemente por la VPN: `https://<INTERNAL_BIND_IP>/auth/admin/` (sin
   Cloudflare, `https://<host>/auth/admin/`). Con `docker-compose.prod.yml` Keycloak no atiende HTTP,
   así que el acceso por `localhost:8180` de otros ambientes no aplica `[POR VERIFICAR en el servidor]`.
2. Entrar con `KEYCLOAK_ADMIN` y `KEYCLOAK_ADMIN_PASSWORD` (realm `master`). Vale la contraseña del
   primer arranque, aunque después se haya editado el `.env`.
3. Cambiar al realm `prisma` → **Users** → `admin@prisma.local` → **Credentials** → **Reset
   password**, con **Temporary** activado. Los nombres de los botones pueden variar según la versión
   `[POR VERIFICAR en Keycloak 26.7]`.
4. Entrar a PRISMA y definir la contraseña nueva, que debe cumplir la
   [política de contraseñas](../SECURITY.md#política-de-contraseñas-rf-auth-02).

Si además se perdió el segundo factor, ver
[MFA perdida](RUNBOOK.md#un-usuario-con-mfa-perdió-el-dispositivo-del-otp); si la cuenta está
bloqueada, [bloqueo de cuenta](RUNBOOK.md#bloqueo-de-cuenta-por-intentos-fallidos-rf-auth-08).

## 7. Texto del Agreement

El texto que trae el repositorio es **preliminar**. Antes de abrir producción hay que reemplazarlo
por el aprobado, sin campos `[POR COMPLETAR]`, con `status: aprobado` y una versión nueva (por
ejemplo `1.0`), lo que vuelve a pedir la aceptación a todos. El archivo es
`apps/backend-core/src/main/resources/agreement/agreement.md` y va dentro de la imagen de
`backend-core`: hay que construirla y desplegarla. Pasos y revisión con
`bash scripts/check-agreement.sh`:
[publicar una versión](RUNBOOK.md#publicar-una-versión-de-los-términos-de-uso-y-privacidad). Los
despliegues de producción avisan si el texto no es definitivo, sin interrumpirse.

## 8. Comprobar

- [ ] `deploy-cloudflare` informó `Entorno del despliegue: production (PROD=1; …)` y no mostró el
      recuadro de advertencia.
- [ ] `https://<dominio>/api/version` responde `"environment":"production"`.
- [ ] La web no muestra el cartel ni la franja de desarrollo, y la pestaña no dice `[DEV]`.
- [ ] No hay organizaciones, usuarios ni evaluaciones de prueba.
- [ ] `make ps` muestra los servicios sanos (ante un `502`, ver
      [nginx después de recrear](Ambientes-Despliegue.md#después-de-recrear-contenedores-nginx-y-watchtower)).
- [ ] `make auth-policy-status` y `make mfa-status` sin diferencias.
- [ ] `bash scripts/check-agreement.sh` no muestra avisos y `https://<dominio>/api/agreement` responde
      `"status":"aprobado"`.
- [ ] Una invitación de prueba llega y su enlace apunta al dominio.
- [ ] Un reporte PDF descargado se verifica en **Reportes → Verificar documento**.
- [ ] `make backup` termina sin error.
- [ ] Con Cloudflare, la [verificación de publicación](PUBLICACION-CLOUDFLARE.md#verificación).
