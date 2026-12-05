import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { AxiosAdapter, AxiosResponse, InternalAxiosRequestConfig } from 'axios';
import { AxiosError } from 'axios';

const authStore = {
  isAuthenticated: true,
  getAccessToken: () => 'token',
  refreshToken: vi.fn<(minValidity?: number) => Promise<boolean>>(),
  logout: vi.fn<() => Promise<void>>(),
};

vi.mock('@/stores/auth', () => ({ useAuthStore: () => authStore }));

import apiClient from '@/services/api';

function respond(config: InternalAxiosRequestConfig, status: number): Promise<AxiosResponse> {
  const response = { data: {}, status, statusText: '', headers: {}, config } as AxiosResponse;
  if (status >= 400) {
    return Promise.reject(new AxiosError('fail', String(status), config, null, response));
  }
  return Promise.resolve(response);
}

describe('apiClient: plazos y respuesta 401', () => {
  let adapter: ReturnType<typeof vi.fn<AxiosAdapter>>;

  beforeEach(() => {
    authStore.isAuthenticated = true;
    authStore.refreshToken.mockReset();
    authStore.refreshToken.mockResolvedValue(false);
    authStore.logout.mockReset();
    authStore.logout.mockResolvedValue();
    adapter = vi.fn<AxiosAdapter>();
    apiClient.defaults.adapter = adapter;
  });

  it('no refresca el token ni cierra sesión cuando falla session-event (evita el bucle de logout)', async () => {
    adapter.mockImplementation((config) => respond(config, 401));

    await expect(apiClient.post('/account/session-event', { event: 'LOGOUT' })).rejects.toThrow();

    expect(authStore.refreshToken).not.toHaveBeenCalledWith(-1);
    expect(authStore.logout).not.toHaveBeenCalled();
    expect(adapter).toHaveBeenCalledTimes(1);
  });

  it('cierra sesión una sola vez si el refresco del token falla en otra petición', async () => {
    adapter.mockImplementation((config) => respond(config, 401));
    authStore.refreshToken.mockResolvedValue(false);

    await expect(apiClient.get('/users')).rejects.toThrow();

    expect(authStore.refreshToken.mock.calls).toEqual([[30], [-1]]);
    expect(authStore.logout).toHaveBeenCalledTimes(1);
    expect(adapter).toHaveBeenCalledTimes(1);
  });

  const fileForm = () => {
    const form = new FormData();
    form.append('file', new Blob(['x'.repeat(125_000)]), 'acta.pdf');
    return form;
  };
  const upload = () =>
    apiClient.post('/evidence', fileForm(), { headers: { 'Content-Type': 'multipart/form-data' } });

  it('una subida espera según el peso del archivo y arranca con un token recién emitido', async () => {
    adapter.mockImplementation((config) => respond(config, 200));

    await upload();

    // 150 s de servidor más 1 s para transferir 125.000 bytes.
    expect(adapter.mock.calls[0][0].timeout).toBe(151_000);
    expect(authStore.refreshToken.mock.calls).toEqual([[-1]]);
  });

  it('el reintento de una subida tras un 401 conserva su espera', async () => {
    adapter.mockImplementationOnce((config) => respond(config, 401));
    adapter.mockImplementationOnce((config) => respond(config, 200));
    authStore.refreshToken.mockResolvedValue(true);

    await upload();

    expect(adapter.mock.calls[1][0].timeout).toBe(151_000);
    expect(adapter.mock.calls[1][0].data).toBeInstanceOf(FormData);
  });

  it('las demás peticiones conservan los 30 s', async () => {
    adapter.mockImplementation((config) => respond(config, 200));

    await apiClient.post('/evaluations', { name: 'x' });

    expect(adapter.mock.calls[0][0].timeout).toBe(30_000);
    expect(authStore.refreshToken.mock.calls).toEqual([[30]]);
  });

  it('reintenta una sola vez cuando el refresco del token funciona', async () => {
    adapter.mockImplementationOnce((config) => respond(config, 401));
    adapter.mockImplementationOnce((config) => respond(config, 200));
    authStore.refreshToken.mockResolvedValue(true);

    const response = await apiClient.get('/users');

    expect(response.status).toBe(200);
    expect(adapter).toHaveBeenCalledTimes(2);
    expect(authStore.logout).not.toHaveBeenCalled();
  });
});
