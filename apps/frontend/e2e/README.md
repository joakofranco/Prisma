# E2E + Accesibilidad (Playwright)

Suite de Playwright para PRISMA: humo de navegación end-to-end (login real contra Keycloak +
recorrido de las vistas principales) y verificación de accesibilidad **WCAG 2.1 AA**, el nivel
exigido a los sitios del Estado uruguayo por el **Decreto N° 406/022** (accesibilidad digital,
normativa técnica de AGESIC) — ver [impo.com.uy/bases/decretos-originales/406-2022](https://www.impo.com.uy/bases/decretos-originales/406-2022).
PRISMA es un proyecto académico que evalúa el Marco de Ciberseguridad v5.0 de AGESIC y está pensado
para organizaciones del Estado, por eso se adopta esa norma como objetivo.

## Estructura

```
e2e/
├── auth.setup.ts           # login real contra Keycloak, guarda la sesión en .auth/admin.json
├── helpers/
│   ├── keycloak.ts         # loginViaKeycloak() -- completa el formulario real de Keycloak
│   ├── agreement.ts        # acceptAgreementIfPending() -- acepta los términos si la cuenta no lo hizo
│   ├── a11y.ts             # assertNoWcagViolations() -- axe-core con los tags WCAG 2.1 AA
│   └── routes.ts           # rutas autenticadas "estáticas" a recorrer
├── public/                 # sin sesión (project "public-chromium"): login de Keycloak y términos
└── authenticated/          # con sesión (projects "chromium"/"firefox"/"webkit"): resto del menú
```

## Cómo correrlo

### 1. Sólo accesibilidad del login de Keycloak + de las vistas autenticadas (chromium)

```bash
npm run test:a11y
```

### 2. Todo (multi-browser, humo + accesibilidad)

```bash
npm run test:e2e            # headless
npm run test:e2e:ui         # con la UI de Playwright, para depurar
```

### Requisitos de entorno

Los tests autenticados (todo lo que vive en `e2e/authenticated/`, más el login real de
`auth.setup.ts`) necesitan Keycloak **y** backend-core realmente corriendo y alcanzables:

```bash
# Desde la raíz del repo, con .env configurado (ver .env.example):
bash scripts/ensure-seed-password.sh   # clave inicial de la cuenta semilla (realm nuevo)
docker compose --profile app --profile security up -d postgres redis backend-core keycloak-db keycloak
```

Luego, en `apps/frontend/.env` (no versionado, copiar de `.env.example`):

```
VITE_KEYCLOAK_URL=http://localhost:8180/auth
```

El `/auth` es obligatorio: Keycloak corre con `KC_HTTP_RELATIVE_PATH=/auth` (ver
`docker-compose.yml`), así que nunca responde en la raíz del host.

Playwright arma el frontend con `vite build && vite preview` en el puerto **5173** (no el 4173 por
defecto de `vite preview`; ver `playwright.config.ts`). El realm versionado acepta cualquier
`redirectUri` (`"*"` en `infra/keycloak/realm-prisma.json`); si el realm de tu ambiente tiene una
lista fija de hosts, el login real falla en la pantalla de Keycloak con "Invalid parameter:
redirect_uri" hasta que se agregue `http://localhost:5173`.

**Importante — issuer del token:** si accedés a Keycloak directo por `localhost:8180` (como hace
esta suite en local, sin pasar por nginx), el JWT que emite tiene `iss=http://localhost:8180/auth/realms/prisma`.
`backend-core` sólo confía por defecto en los issuers de `https://prisma.local` y
`https://localhost` (`KEYCLOAK_TRUSTED_ISSUERS`, ver `docker-compose.yml`), así que **todas las
llamadas a la API devuelven 401** salvo que agregues ese origen a la lista:

```bash
export KEYCLOAK_TRUSTED_ISSUERS="https://prisma.local/auth/realms/prisma,https://localhost/auth/realms/prisma,http://localhost:8180/auth/realms/prisma"
docker compose --profile app --profile security up -d backend-core   # recrea el contenedor con el nuevo env
```

Sin este paso, `auth.setup.ts` y los tests de accesibilidad del login (que no llaman a la API)
funcionan igual; sólo `e2e/authenticated/navigation.spec.ts` (que además verifica "cero errores de
consola") y las vistas con datos que dependen del backend se ven afectadas por los 401.

### Contra el stack completo (CI / staging)

Si ya tenés el frontend corriendo en algún lado (contenedor, nginx, staging), apuntá la suite ahí
en vez de que Playwright levante su propio preview:

```bash
E2E_BASE_URL=https://localhost npx playwright test
```

## Usuario de prueba

El realm seedeado (`infra/keycloak/realm-prisma.json`) trae un único usuario: `admin@prisma.local`
(rol `PRISMA_ADMIN`, cubre todas las rutas del menú). Su contraseña **inicial** es propia de cada
instalación (`KEYCLOAK_SEED_ADMIN_PASSWORD` del `.env`, la genera
`scripts/ensure-seed-password.sh`) y tiene la acción obligatoria `UPDATE_PASSWORD`, así que en un
realm recién importado Keycloak obliga a cambiarla en el primer login. La inicial se pasa en
`E2E_ADMIN_PASSWORD` (o `KEYCLOAK_SEED_ADMIN_PASSWORD`) y la nueva en `E2E_ADMIN_NEW_PASSWORD`, que
tiene que cumplir la política (RF-AUTH-02): 12 caracteres o más con mayúscula, minúscula, número y
símbolo, distinta del email y de la inicial.

```bash
export E2E_ADMIN_PASSWORD='<el valor de KEYCLOAK_SEED_ADMIN_PASSWORD del .env>'
export E2E_ADMIN_NEW_PASSWORD='<una contraseña de prueba que cumpla la política>'
npm run test:e2e
```

- **Primera corrida:** `helpers/keycloak.ts` entra con la inicial y completa el cambio con la nueva.
- **Corridas siguientes contra el mismo Keycloak:** la inicial ya no sirve; alcanza con
  `E2E_ADMIN_NEW_PASSWORD`, que tiene que ser siempre el mismo valor.
- **Si la cambiaste a mano:** pasá en `E2E_ADMIN_NEW_PASSWORD` la que elegiste. Si no la recordás,
  restablecela desde la consola de Keycloak o recreá el realm local.
- **Keycloak importado antes de este cambio:** la cuenta conserva la contraseña que ya tenía;
  pasala en `E2E_ADMIN_PASSWORD`.
- **CI:** el job de E2E genera la inicial y la nueva en cada corrida y las enmascara en los logs.
  Los reportes y trazas de Playwright pueden registrar lo que se escribe en los formularios: usá
  valores que solo sirvan para pruebas.

El proyecto `setup-webkit` corre después de `setup` (dos primeros logins a la vez se pisarían), así
que correr solo `webkit` también necesita Chromium instalado. Para correr contra otro realm se
pueden sobreescribir `E2E_ADMIN_EMAIL` y `E2E_ADMIN_PASSWORD`.

## Términos de uso y privacidad

Una cuenta que no aceptó la versión vigente de los términos no puede usar la aplicación. `auth.setup.ts`
llama a `acceptAgreementIfPending()` después del login; la aceptación queda registrada a nombre de la
cuenta, así que usar solo cuentas de prueba. Un spec que ingrese con otro usuario tiene que llamarlo
también.

`public/agreement.spec.ts` lee `/terminos` sin sesión (necesita backend-core) y comprueba el enlace de la
pantalla de ingreso (necesita Keycloak con el tema `prisma`). Con Keycloak directo en `localhost:8180` el
enlace se comprueba, pero seguirlo no lleva a la aplicación: apunta a `/terminos` en el origen de Keycloak.

## Hallazgos detectados al construir esta suite (no corregidos acá)

Quedan documentados para que quien los aborde no tenga que re-descubrirlos:

1. **Botón de colapsar sidebar sin nombre accesible** (`AppSidebar.vue`) — **corregido**: el botón
   ya tiene `aria-label` y `title` («Contraer menú» / «Expandir menú»).
2. **Contraste insuficiente en texto `slate-400`** (regla axe `color-contrast`, impacto
   **serio**) — se ve sobre todo en estados vacíos ("sin resultados") y textos secundarios
   `text-xs`. WCAG 1.4.3.
3. **Dos `<h1>` por vista autenticada**: `AppHeader` pinta su propio heading con el título de la
   ruta además del `<h1>` de la vista. No es una violación axe per se, pero rompe la navegación por
   headings de un lector de pantalla y obligó a esta suite a usar `.first()` en varios
   `getByRole('heading', ...)`.
4. **Sin pantalla de login propia**: la app usa `onLoad: 'login-required'`, así que entrar sin sesión
   redirige directo al formulario de Keycloak (tema `prisma`). `e2e/public/login.spec.ts` espera
   `#username` en ese formulario.
