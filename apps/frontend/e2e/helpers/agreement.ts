import { expect, type Page } from '@playwright/test';

/**
 * Una cuenta que todavía no aceptó la versión vigente de los términos (RNF-PRV-03) no puede usar la
 * aplicación: ve la pantalla de aceptación en lugar de las vistas. Esto la completa si aparece; en
 * las corridas siguientes contra la misma base ya está aceptada y no hace nada.
 *
 * Es una aceptación real, registrada a nombre de la cuenta: usar solo cuentas de prueba.
 */
export async function acceptAgreementIfPending(page: Page): Promise<void> {
  const checkbox = page.locator('#agreement-checkbox');
  const app = page.locator('aside');
  await expect(checkbox.or(app).first()).toBeVisible({ timeout: 15_000 });
  if (await checkbox.isVisible()) {
    await checkbox.check();
    await page.getByTestId('agreement-accept').click();
    await expect(app.first()).toBeVisible({ timeout: 15_000 });
  }
}
