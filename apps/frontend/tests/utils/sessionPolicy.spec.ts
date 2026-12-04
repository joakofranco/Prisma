import { describe, expect, it } from 'vitest';
import realm from '../../../../infra/keycloak/realm-prisma.json';
import {
  KEYCLOAK_SSO_IDLE_SECONDS,
  KEYCLOAK_SSO_MAX_SECONDS,
  createSessionEndEstimator,
  formatCountdown,
  validateSessionSettings,
} from '@/utils/sessionPolicy';

describe('política de sesión', () => {
  it('los tiempos de Keycloak copiados en la web coinciden con el realm', () => {
    expect(KEYCLOAK_SSO_IDLE_SECONDS).toBe(realm.ssoSessionIdleTimeout);
    expect(KEYCLOAK_SSO_MAX_SECONDS).toBe(realm.ssoSessionMaxLifespan);
  });

  it('valida la configuración con los mismos límites que el backend', () => {
    expect(validateSessionSettings({ idleTimeoutMinutes: 30, warningSeconds: 60 })).toEqual({});
    expect(
      Object.keys(validateSessionSettings({ idleTimeoutMinutes: 4, warningSeconds: 301 })),
    ).toEqual(['idleTimeoutMinutes', 'warningSeconds']);
    expect(
      validateSessionSettings({ idleTimeoutMinutes: 5, warningSeconds: 300 }).warningSeconds,
    ).toMatch(/menor/);
    expect(
      validateSessionSettings({ idleTimeoutMinutes: NaN, warningSeconds: 60 }).idleTimeoutMinutes,
    ).toBeTruthy();
  });

  it('formatea el contador', () => {
    expect(formatCountdown(30 * 60_000)).toBe('30:00');
    expect(formatCountdown(299_001)).toBe('5:00');
    expect(formatCountdown(9_000)).toBe('0:09');
    expect(formatCountdown(3_900_000)).toBe('1:05:00');
    expect(formatCountdown(-1)).toBe('0:00');
  });

  describe('fin de la sesión por duración máxima', () => {
    const login = 1_000_000;

    it('parte de la hora de ingreso', () => {
      const estimate = createSessionEndEstimator();

      expect(estimate(login, { iat: login, exp: login + 1800 })).toBe(login + 36000);
    });

    it('descarta la hora de ingreso si el realm admite sesiones más largas', () => {
      const estimate = createSessionEndEstimator();

      expect(estimate(login, { iat: login + 36000, exp: login + 37800 })).toBeNull();
    });

    it('detecta un máximo menor cuando el vencimiento del refresh token deja de avanzar', () => {
      const estimate = createSessionEndEstimator();
      const end = login + 3600;

      expect(estimate(null, { iat: login + 840, exp: login + 2640 })).toBeNull();
      expect(estimate(null, { iat: login + 1680, exp: login + 3480 })).toBeNull();
      expect(estimate(null, { iat: login + 2520, exp: end })).toBe(end);
      // Consultado otra vez con el mismo token, se mantiene.
      expect(estimate(null, { iat: login + 2520, exp: end })).toBe(end);
      expect(estimate(null, { iat: login + 3360, exp: end })).toBe(end);
    });
  });
});
