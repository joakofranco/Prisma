import { test, expect } from '@playwright/test';
import { assertNoWcagViolations } from '../helpers/a11y';

// RNF-PRV-02: el texto se lee sin sesión y está enlazado desde el ingreso. La página necesita
// backend-core (de ahí sale el texto) y el enlace, Keycloak con el tema "prisma".
const TIMEOUT = 20_000;

test('los términos se leen sin ingresar y sin violaciones WCAG 2.1 AA', async ({
  page,
}, testInfo) => {
  await page.goto('/terminos');
  await expect(page.getByTestId('agreement-text')).toBeVisible({ timeout: TIMEOUT });
  await expect(page).toHaveURL(/\/terminos$/);
  await expect(page.locator('#username')).toHaveCount(0);
  await assertNoWcagViolations(page, testInfo);
});

test('el ingreso enlaza a los términos', async ({ page }) => {
  await page.goto('/');
  await page.locator('#username').waitFor({ state: 'visible', timeout: TIMEOUT });
  const link = page.locator('#prisma-terms-link');
  await expect(link).toBeVisible();
  await expect(link).toHaveAttribute('href', '/terminos');
});
