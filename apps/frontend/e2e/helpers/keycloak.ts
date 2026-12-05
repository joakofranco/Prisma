import type { Page } from '@playwright/test';

/**
 * Usuario semilla del realm de Keycloak (ver infra/keycloak/realm-prisma.json). Se puede
 * sobreescribir por env var para correr contra un realm distinto (p.ej. un ambiente de staging)
 * sin tocar código.
 *
 * Ninguna contraseña está escrita acá. La inicial es propia de cada instalación
 * (KEYCLOAK_SEED_ADMIN_PASSWORD del .env; ver scripts/ensure-seed-password.sh) y se pasa en
 * E2E_ADMIN_PASSWORD. El realm la importa con la required action UPDATE_PASSWORD: el primer login
 * obliga a elegir una nueva, que se toma de E2E_ADMIN_NEW_PASSWORD (tiene que cumplir la política
 * de RF-AUTH-02; ver e2e/README.md). En las corridas siguientes contra el mismo Keycloak la inicial
 * ya no sirve y se entra con esa misma variable.
 */
export const E2E_ADMIN = {
  email: process.env.E2E_ADMIN_EMAIL ?? 'admin@prisma.local',
  password: process.env.E2E_ADMIN_PASSWORD || process.env.KEYCLOAK_SEED_ADMIN_PASSWORD || undefined,
  newPassword: process.env.E2E_ADMIN_NEW_PASSWORD || undefined,
};

interface Credenciales {
  email: string;
  password?: string;
  newPassword?: string;
}

type ResultadoLogin = 'adentro' | 'cambio-obligatorio' | 'rechazado';

/**
 * Entra a la app (que redirige directo a Keycloak, sin pantalla intermedia), completa el formulario
 * y devuelve en qué quedó el intento.
 */
async function enviarCredenciales(
  page: Page,
  email: string,
  password: string,
): Promise<ResultadoLogin> {
  await page.goto('/');

  // Cross-origin redirect a Keycloak (login.gub / prisma-keycloak). Se espera por los campos del
  // formulario en vez de por la URL exacta: el hostname/puerto varía según el ambiente
  // (localhost:8180 en local, otro host en docker compose/CI).
  const username = page.locator('#username');
  await username.waitFor({ state: 'visible', timeout: 15_000 });
  await username.fill(email);
  await page.locator('#password').fill(password);
  await page.locator('#kc-login').click();

  const timeout = 15_000;
  return Promise.any<ResultadoLogin>([
    page.waitForURL(/\/dashboard/, { timeout }).then(() => 'adentro'),
    page
      .locator('#password-new')
      .waitFor({ state: 'visible', timeout })
      .then(() => 'cambio-obligatorio'),
    // Error de credenciales del tema de login (themes/prisma/login/login.ftl).
    page
      .locator('#input-error')
      .waitFor({ state: 'visible', timeout })
      .then(() => 'rechazado'),
  ]);
}

/**
 * Ejecuta el login real contra Keycloak (sin mockear el redirect ni el token) y deja la página
 * autenticada en /dashboard, completando el cambio obligatorio de contraseña si Keycloak lo pide.
 * Los mensajes de error no incluyen contraseñas.
 */
export async function loginViaKeycloak(
  page: Page,
  { email, password, newPassword }: Credenciales = E2E_ADMIN,
): Promise<void> {
  if (!password && !newPassword) {
    throw new Error(
      'Falta la contraseña de la cuenta de prueba: definí E2E_ADMIN_PASSWORD (en un realm recién ' +
        'importado, el valor de KEYCLOAK_SEED_ADMIN_PASSWORD) o E2E_ADMIN_NEW_PASSWORD (ver ' +
        'e2e/README.md).',
    );
  }

  let resultado: ResultadoLogin = password
    ? await enviarCredenciales(page, email, password)
    : 'rechazado';

  // La contraseña inicial ya se cambió en una corrida anterior contra este mismo Keycloak.
  if (resultado === 'rechazado' && newPassword) {
    resultado = await enviarCredenciales(page, email, newPassword);
  }

  if (resultado === 'rechazado') {
    throw new Error(
      'Keycloak rechazó las credenciales de la cuenta de prueba. Si el cambio obligatorio ya se ' +
        'hizo en este realm, definí E2E_ADMIN_NEW_PASSWORD con la contraseña elegida entonces ' +
        '(ver e2e/README.md).',
    );
  }

  if (resultado === 'cambio-obligatorio') {
    if (!newPassword) {
      throw new Error(
        'Keycloak exige cambiar la contraseña de la cuenta de prueba: definí ' +
          'E2E_ADMIN_NEW_PASSWORD con una contraseña que cumpla la política (ver e2e/README.md).',
      );
    }
    await page.locator('#password-new').fill(newPassword);
    await page.locator('#password-confirm').fill(newPassword);
    // La pantalla de cambio es la del tema base keycloak.v2: su botón es <button id="kc-submit">.
    await page.locator('#kc-submit').click();
    // Si no llega al dashboard, lo más probable es que la nueva no cumpla la política.
    await page.waitForURL(/\/dashboard/, { timeout: 15_000 });
  }
}
