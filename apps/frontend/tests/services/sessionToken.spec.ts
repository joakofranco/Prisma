import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createPinia, setActivePinia } from 'pinia';
import axios, { AxiosError } from 'axios';
import type { AxiosAdapter, AxiosResponse, InternalAxiosRequestConfig } from 'axios';

// Store, servicio de Keycloak e interceptores reales: solo se simulan keycloak-js y la red, para
// cubrir el recorrido completo del token desde que se renueva hasta el encabezado de la petición.
const kc = vi.hoisted(() => ({
  token: '',
  tokenParsed: {},
  subject: 'sub-1',
  realmAccess: { roles: ['PRISMA_ADMIN'] },
  expired: false,
  renewalFails: false,
  issued: 1,
  init: vi.fn(),
  login: vi.fn(),
  logout: vi.fn(),
  updateToken: vi.fn<(minValidity: number) => Promise<boolean>>(),
}));

vi.mock('keycloak-js', () => ({
  default: function Keycloak() {
    return kc;
  },
}));
vi.mock('@/plugins/logrocket', () => ({ identifyLogRocketUser: vi.fn() }));

import apiClient from '@/services/api';
import { setSessionListeners, stopTokenRefresh } from '@/services/auth';
import { useAuthStore } from '@/stores/auth';
import { useAppInfoStore } from '@/stores/appInfo';

interface Sent {
  url: string;
  authorization: string;
}

/** API simulada: responde 401 a todo token que no esté en `accepted`. */
let sent: Sent[];
let accepted: (token: string) => boolean;

const server: AxiosAdapter = (config: InternalAxiosRequestConfig) => {
  const authorization = String(config.headers.Authorization ?? '');
  sent.push({ url: config.url ?? '', authorization });
  const status = accepted(authorization.replace('Bearer ', '')) ? 200 : 401;
  const response = { data: {}, status, statusText: '', headers: {}, config } as AxiosResponse;
  if (status === 401) {
    return Promise.reject(new AxiosError('fail', '401', config, null, response));
  }
  return Promise.resolve(response);
};

/** Lo que hace keycloak-js por su cuenta (timer, onTokenExpired): cambia `token` sin avisar. */
function issueToken() {
  kc.issued += 1;
  kc.token = `token-${kc.issued}`;
  kc.expired = false;
}

const requestsTo = (url: string) => sent.filter((r) => r.url === url);

async function startSession() {
  const store = useAuthStore();
  await store.init();
  sent = [];
  kc.updateToken.mockClear();
  return store;
}

describe('sesión: token que se adjunta a la API', () => {
  const originalAdapter = axios.defaults.adapter;

  beforeEach(() => {
    setActivePinia(createPinia());
    sessionStorage.clear();
    sent = [];
    accepted = (token) => token === kc.token;
    Object.assign(kc, { token: 'token-1', issued: 1, expired: false, renewalFails: false });
    kc.init.mockReset().mockResolvedValue(true);
    kc.logout.mockReset().mockResolvedValue(undefined);
    kc.updateToken.mockReset().mockImplementation(async (minValidity) => {
      if (minValidity !== -1 && !kc.expired) return false;
      if (kc.renewalFails) throw new Error('refresh token vencido');
      issueToken();
      return true;
    });
    apiClient.defaults.adapter = server;
    axios.defaults.adapter = server;
  });

  afterEach(() => {
    stopTokenRefresh();
    axios.defaults.adapter = originalAdapter;
  });

  it('tras renovarse el token, la petición siguiente lleva el nuevo', async () => {
    await startSession();
    await apiClient.get('/organizations');

    issueToken();
    await apiClient.get('/organizations');

    expect(sent.map((r) => r.authorization)).toEqual(['Bearer token-1', 'Bearer token-2']);
  });

  it('renueva antes de enviar un token vencido (equipo suspendido, pestaña de fondo)', async () => {
    await startSession();
    kc.expired = true;

    await apiClient.get('/organizations');

    expect(kc.updateToken).toHaveBeenCalledWith(30);
    expect(sent).toEqual([{ url: '/organizations', authorization: 'Bearer token-2' }]);
  });

  it('401 con el token todavía válido: fuerza la renovación, reintenta y no cierra sesión', async () => {
    const store = await startSession();
    accepted = (token) => token === 'token-2';

    const response = await apiClient.get('/organizations');

    expect(response.status).toBe(200);
    expect(kc.updateToken).toHaveBeenCalledWith(-1);
    expect(sent.map((r) => r.authorization)).toEqual(['Bearer token-1', 'Bearer token-2']);
    expect(kc.logout).not.toHaveBeenCalled();
    expect(store.isAuthenticated).toBe(true);
  });

  it('un 401 que persiste tras renovar se devuelve como error, sin cerrar sesión', async () => {
    const store = await startSession();
    accepted = () => false;

    await expect(apiClient.get('/organizations')).rejects.toMatchObject({
      response: { status: 401 },
    });

    expect(sent.map((r) => r.authorization)).toEqual(['Bearer token-1', 'Bearer token-2']);
    expect(kc.logout).not.toHaveBeenCalled();
    expect(store.isAuthenticated).toBe(true);
  });

  it('si la renovación falla, varias peticiones a la vez cierran la sesión una sola vez', async () => {
    const store = await startSession();
    accepted = () => false;
    kc.renewalFails = true;

    const results = await Promise.allSettled([
      apiClient.get('/organizations'),
      apiClient.get('/users'),
      apiClient.get('/evaluations'),
    ]);

    expect(results.map((r) => r.status)).toEqual(['rejected', 'rejected', 'rejected']);
    expect(requestsTo('/account/session-event')).toHaveLength(1);
    expect(kc.logout).toHaveBeenCalledTimes(1);
    expect(store.isAuthenticated).toBe(false);
  });

  it('si la renovación falla, avisa que la sesión se perdió antes de cerrarla', async () => {
    await startSession();
    const lost = vi.fn(() => expect(kc.logout).not.toHaveBeenCalled());
    setSessionListeners({ lost });
    accepted = () => false;
    kc.renewalFails = true;

    await expect(apiClient.get('/users')).rejects.toThrow();

    expect(lost).toHaveBeenCalledTimes(1);
    expect(kc.logout).toHaveBeenCalledTimes(1);
    setSessionListeners({});
  });

  it('el aviso de LOGOUT lleva el token vigente, para que quede en la bitácora', async () => {
    const store = await startSession();
    issueToken();

    await store.logout();

    expect(sent).toEqual([{ url: '/account/session-event', authorization: 'Bearer token-2' }]);
  });

  it('la consulta de versión usa el token vigente', async () => {
    await startSession();
    issueToken();

    await useAppInfoStore().fetch();

    expect(sent.map((r) => r.authorization)).toEqual(['Bearer token-2']);
  });
});
