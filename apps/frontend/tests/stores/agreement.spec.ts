import { beforeEach, describe, expect, it, vi } from 'vitest';
import { createPinia, setActivePinia } from 'pinia';
import { AxiosError } from 'axios';
import type { AxiosAdapter, AxiosResponse, InternalAxiosRequestConfig } from 'axios';

const authStore = {
  isAuthenticated: true,
  getAccessToken: () => 'token',
  refreshToken: vi.fn<() => Promise<boolean>>(),
  logout: vi.fn<() => Promise<void>>(),
};
vi.mock('@/stores/auth', () => ({ useAuthStore: () => authStore }));

import apiClient from '@/services/api';
import { useAgreementStore } from '@/stores/agreement';

interface Reply {
  status: number;
  data?: unknown;
}

let replies: Record<string, Reply>;
let calls: string[];

const adapter: AxiosAdapter = (config: InternalAxiosRequestConfig) => {
  const key = `${config.method?.toUpperCase()} ${config.url}`;
  calls.push(config.data ? `${key} ${config.data as string}` : key);
  const { status, data } = replies[key] ?? { status: 404 };
  const response = { data, status, statusText: '', headers: {}, config } as AxiosResponse;
  return status >= 400
    ? Promise.reject(new AxiosError('fail', String(status), config, null, response))
    : Promise.resolve(response);
};

const status = (accepted: boolean) => ({
  status: 200,
  data: { version: '0.1', status: 'preliminar', accepted, acceptedAt: null },
});
const text = (version: string) => ({
  status: 200,
  data: { version, status: 'preliminar', preliminary: true, content: '# T' },
});
const required = { status: 403, data: { code: 'AGREEMENT_REQUIRED', message: 'Aceptá' } };

describe('store de aceptación de los términos', () => {
  beforeEach(() => {
    setActivePinia(createPinia());
    apiClient.interceptors.response.clear();
    apiClient.defaults.adapter = adapter;
    calls = [];
    replies = { 'GET /agreement/status': status(false), 'GET /agreement': text('0.1') };
    vi.spyOn(console, 'error').mockImplementation(() => undefined);
  });

  it('sin aceptación trae el texto y queda pendiente', async () => {
    const store = useAgreementStore();

    await store.check();

    expect(store.state).toBe('pending');
    expect(store.document?.version).toBe('0.1');
    expect(store.wasAccepted).toBe(false);
  });

  it('con la versión vigente aceptada no pide el texto', async () => {
    replies['GET /agreement/status'] = status(true);
    const store = useAgreementStore();

    await store.check();

    expect(store.state).toBe('accepted');
    expect(calls).toEqual(['GET /agreement/status']);
  });

  it('acepta la versión que está en pantalla', async () => {
    replies['POST /agreement/acceptance'] = status(true);
    const store = useAgreementStore();
    await store.check();

    await store.accept();

    expect(calls).toContain('POST /agreement/acceptance {"version":"0.1"}');
    expect(store.state).toBe('accepted');
  });

  it('si el texto cambió mientras se leía, muestra el vigente y no da por aceptado', async () => {
    const store = useAgreementStore();
    await store.check();
    replies['POST /agreement/acceptance'] = { status: 409, data: { message: 'El texto cambió' } };
    replies['GET /agreement'] = text('1.0');

    await store.accept();

    expect(store.state).toBe('pending');
    expect(store.document?.version).toBe('1.0');
    expect(store.acceptError).toBe('El texto cambió');
  });

  it('si no puede consultar, queda en error y se puede reintentar', async () => {
    replies['GET /agreement/status'] = { status: 500 };
    const store = useAgreementStore();

    await store.check();
    expect(store.state).toBe('error');

    replies['GET /agreement/status'] = status(true);
    await store.check();
    expect(store.state).toBe('accepted');
  });

  it('un rechazo de la API por falta de aceptación vuelve a pedirla, sin cerrar la sesión', async () => {
    replies['GET /agreement/status'] = status(true);
    const store = useAgreementStore();
    await store.check();
    replies['GET /agreement/status'] = status(false);
    replies['GET /agreement'] = text('1.0');
    replies['GET /users'] = required;

    await expect(apiClient.get('/users')).rejects.toThrow();
    await vi.waitFor(() => expect(store.state).toBe('pending'));

    expect(store.wasAccepted).toBe(true);
    expect(authStore.logout).not.toHaveBeenCalled();
  });

  it('otro 403 no cambia nada', async () => {
    replies['GET /agreement/status'] = status(true);
    const store = useAgreementStore();
    await store.check();
    replies['GET /users'] = { status: 403, data: { code: 'ACCESS_DENIED' } };

    await expect(apiClient.get('/users')).rejects.toThrow();

    expect(store.state).toBe('accepted');
  });
});
