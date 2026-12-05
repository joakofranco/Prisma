import Keycloak from 'keycloak-js';
import { KEYCLOAK_URL, KEYCLOAK_REALM, KEYCLOAK_CLIENT_ID } from '@/utils/constants';

let keycloak: Keycloak | null = null;

/** Lo que le pasa a la sesión de Keycloak (lo escucha stores/session.ts). */
export interface SessionListeners {
  renewed(): void;
  renewalFailed(): void;
  /** El token dejó de servir sin que la persona cerrara la sesión en esta pestaña. */
  lost(): void;
  /** Esta pestaña va a cerrar la sesión en Keycloak. */
  logout(): void;
}

let listeners: Partial<SessionListeners> = {};

export function setSessionListeners(next: Partial<SessionListeners>): void {
  listeners = next;
}

export function notifySessionLost(): void {
  listeners.lost?.();
}

export function initKeycloak(): Promise<boolean> {
  keycloak = new Keycloak({
    url: KEYCLOAK_URL,
    realm: KEYCLOAK_REALM,
    clientId: KEYCLOAK_CLIENT_ID,
  });
  keycloak.onAuthRefreshSuccess = () => listeners.renewed?.();
  keycloak.onAuthRefreshError = () => listeners.renewalFailed?.();
  // keycloak-js lo llama justo antes de redirigir al ingreso cuando descarta el token.
  keycloak.onAuthLogout = () => listeners.lost?.();

  return new Promise((resolve, reject) => {
    keycloak!
      .init({
        onLoad: 'login-required',
        pkceMethod: 'S256',
      })
      .then((authenticated) => {
        // Sin esto, keycloak-js no refresca el token por su cuenta: una pantalla larga (armar un
        // perfil comunitario, responder una evaluación) no dispara requests, el access token vence
        // y recién se descubre al guardar, con un 401. onTokenExpired + el timer de abajo
        // (startTokenRefresh) lo renuevan en segundo plano.
        keycloak!.onTokenExpired = () => {
          void keycloak!.updateToken(30).catch(() => undefined);
        };
        resolve(authenticated);
      })
      .catch((err) => {
        console.error('Keycloak init error:', err);
        reject(err);
      });
  });
}

let refreshTimer: ReturnType<typeof setInterval> | null = null;

/** Refresca el token en segundo plano cada 60s (si le quedan &lt;70s de vida). Idempotente. */
export function startTokenRefresh(): void {
  if (refreshTimer) return;
  refreshTimer = setInterval(() => {
    void updateToken(70);
  }, 60_000);
}

export function stopTokenRefresh(): void {
  if (refreshTimer) {
    clearInterval(refreshTimer);
    refreshTimer = null;
  }
}

export function getKeycloak(): Keycloak {
  if (!keycloak) throw new Error('Keycloak not initialized');
  return keycloak;
}

export async function loginKeycloak(): Promise<void> {
  const kc = getKeycloak();
  await kc.login({ redirectUri: window.location.origin });
}

export async function logoutKeycloak(): Promise<void> {
  const kc = getKeycloak();
  listeners.logout?.();
  await kc.logout({ redirectUri: window.location.origin });
}

export interface SessionClaims {
  /** Identifica la sesión de Keycloak; es la misma en todas las pestañas. */
  sid: string | null;
  authTime: number | null;
  refresh: { iat: number; exp: number } | null;
  /** Reloj del navegador menos reloj del servidor, en segundos. */
  timeSkew: number;
}

export function getSessionClaims(): SessionClaims {
  const kc = getKeycloak();
  const authTime = (kc.tokenParsed?.auth_time as number | undefined) ?? null;
  const refresh = kc.refreshTokenParsed;
  return {
    sid:
      kc.sessionId ??
      (kc.tokenParsed?.sid as string | undefined) ??
      (kc.subject && authTime ? `${kc.subject}:${authTime}` : null),
    authTime,
    refresh: refresh?.iat && refresh.exp ? { iat: refresh.iat, exp: refresh.exp } : null,
    timeSkew: kc.timeSkew ?? 0,
  };
}

export function getKeycloakToken(): string | undefined {
  return getKeycloak()?.token;
}

export function getKeycloakRefreshToken(): string | undefined {
  return getKeycloak()?.refreshToken;
}

export function isTokenExpired(): boolean {
  return getKeycloak()?.isTokenExpired() ?? true;
}

export async function updateToken(minValidity: number = 30): Promise<boolean> {
  const kc = getKeycloak();
  try {
    return await kc.updateToken(minValidity);
  } catch {
    return false;
  }
}
