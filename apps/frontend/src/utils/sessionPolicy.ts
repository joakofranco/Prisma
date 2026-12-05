// Reglas del cierre de sesión por inactividad (RF-AUTH-06) y del límite de sesión de Keycloak.
import type { SessionSettings } from '@/types';

/** Valores iniciales y límites: los mismos que SessionSettingsService del backend. */
export const DEFAULT_SESSION_SETTINGS: SessionSettings = {
  idleTimeoutMinutes: 30,
  warningSeconds: 60,
};
export const MIN_IDLE_MINUTES = 5;
export const MAX_IDLE_MINUTES = 120;
export const MIN_WARNING_SECONDS = 15;
export const MAX_WARNING_SECONDS = 300;

/**
 * Copia de `ssoSessionIdleTimeout` y `ssoSessionMaxLifespan` de infra/keycloak/realm-prisma.json:
 * la aplicación no puede consultar la configuración del realm. Una prueba verifica que coincidan.
 */
export const KEYCLOAK_SSO_IDLE_SECONDS = 1800;
export const KEYCLOAK_SSO_MAX_SECONDS = 36000;

/** El contador de inactividad se destaca cuando queda este tiempo. */
export const IDLE_HIGHLIGHT_MS = 5 * 60_000;
/** Anticipación con la que se avisa del límite de sesión de Keycloak. */
export const MAX_SESSION_WARNING_MS = 15 * 60_000;
/** A esta distancia del límite se vacía el autoguardado, mientras el token todavía sirve. */
export const MAX_SESSION_FLUSH_MS = 60_000;

export type SessionSettingsErrors = Partial<Record<keyof SessionSettings, string>>;

export function validateSessionSettings(value: SessionSettings): SessionSettingsErrors {
  const errors: SessionSettingsErrors = {};
  const { idleTimeoutMinutes: idle, warningSeconds: warning } = value;
  if (!Number.isInteger(idle) || idle < MIN_IDLE_MINUTES || idle > MAX_IDLE_MINUTES) {
    errors.idleTimeoutMinutes = `Un número entero entre ${MIN_IDLE_MINUTES} y ${MAX_IDLE_MINUTES}`;
  }
  if (
    !Number.isInteger(warning) ||
    warning < MIN_WARNING_SECONDS ||
    warning > MAX_WARNING_SECONDS
  ) {
    errors.warningSeconds = `Un número entero entre ${MIN_WARNING_SECONDS} y ${MAX_WARNING_SECONDS}`;
  } else if (!errors.idleTimeoutMinutes && warning >= idle * 60) {
    errors.warningSeconds = 'Tiene que ser menor que el tiempo de inactividad';
  }
  return errors;
}

/** «4:59», «29:00» o «1:05:00». Redondea hacia arriba: «0:00» es que no queda nada. */
export function formatCountdown(ms: number): string {
  const total = Math.max(0, Math.ceil(ms / 1000));
  const hours = Math.floor(total / 3600);
  const minutes = Math.floor((total % 3600) / 60);
  const seconds = String(total % 60).padStart(2, '0');
  return hours
    ? `${hours}:${String(minutes).padStart(2, '0')}:${seconds}`
    : `${minutes}:${seconds}`;
}

export interface RefreshTimes {
  iat: number;
  exp: number;
}

/** Margen para las diferencias de redondeo entre dos tokens. */
const TOLERANCE_SECONDS = 5;

/**
 * Estima cuándo termina la sesión por su duración máxima (en segundos del reloj del servidor), que
 * la actividad no extiende. Usa dos señales:
 * - la hora de ingreso (`auth_time`) más el máximo del realm, salvo que un refresh token venza más
 *   tarde que eso (el realm tiene otro valor);
 * - el vencimiento del refresh token, cuando deja de avanzar al renovarlo: Keycloak lo recorta al
 *   final de la sesión.
 */
export function createSessionEndEstimator() {
  let previous: RefreshTimes | null = null;
  let capped: number | null = null;

  return function estimate(authTime: number | null, refresh: RefreshTimes | null): number | null {
    if (refresh?.exp && refresh.iat !== previous?.iat) {
      if (previous && refresh.iat > previous.iat) {
        const shrunk = refresh.iat - previous.iat - (refresh.exp - previous.exp);
        capped = shrunk > TOLERANCE_SECONDS ? refresh.exp : null;
      }
      previous = { iat: refresh.iat, exp: refresh.exp };
    }
    let declared = authTime ? authTime + KEYCLOAK_SSO_MAX_SECONDS : null;
    if (declared && previous && previous.exp > declared + TOLERANCE_SECONDS) declared = null;
    const known = [declared, capped].filter((v): v is number => v !== null);
    return known.length ? Math.min(...known) : null;
  };
}
