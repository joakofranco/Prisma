import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createPinia, setActivePinia, type Pinia } from 'pinia';
import { installMemoryStorage } from '../helpers/memoryStorage';
import type { SessionClaims, SessionListeners } from '@/services/auth';

const keycloak = vi.hoisted(() => ({
  claims: null as unknown,
  listeners: {} as Record<string, () => void>,
  logout: vi.fn<() => Promise<void>>(),
  updateToken: vi.fn<(minValidity: number) => Promise<boolean>>(),
}));
const api = vi.hoisted(() => ({
  getSettings: vi.fn(),
  recordSessionEvent: vi.fn<(event: string) => Promise<void>>(),
}));

vi.mock('@/services/auth', () => ({
  initKeycloak: vi.fn(),
  loginKeycloak: vi.fn(),
  logoutKeycloak: async () => {
    keycloak.listeners.logout?.();
    await keycloak.logout();
  },
  getKeycloak: vi.fn(() => null),
  updateToken: keycloak.updateToken,
  startTokenRefresh: vi.fn(),
  stopTokenRefresh: vi.fn(),
  getSessionClaims: () => keycloak.claims,
  setSessionListeners: (l: Partial<SessionListeners>) => {
    keycloak.listeners = l as Record<string, () => void>;
  },
}));
vi.mock('@/services/resources', () => ({
  accountService: { recordSessionEvent: api.recordSessionEvent },
  sessionSettingsService: { get: api.getSettings },
}));
vi.mock('@/plugins/logrocket', () => ({ identifyLogRocketUser: vi.fn() }));

import { FLUSH_TIMEOUT_MS, FOLLOWER_RELOAD_MS, useSessionStore } from '@/stores/session';
import { isForcedExit, registerPendingSave } from '@/utils/pendingSaves';
import { readSessionNotice, readSessionRecord, writeSessionRecord } from '@/utils/sessionState';

const MINUTE = 60_000;
const START = new Date('2026-12-04T12:00:00Z').getTime();

const reload = vi.fn();
const tick = (ms = 0) => vi.advanceTimersByTimeAsync(ms);
const act = () => window.dispatchEvent(new Event('keydown'));

function claims(overrides: Partial<SessionClaims> = {}): SessionClaims {
  const now = Math.floor(START / 1000);
  return {
    sid: 'sid-1',
    authTime: now,
    refresh: { iat: now, exp: now + 1800 },
    timeSkew: 0,
    ...overrides,
  };
}

const unregisters: (() => void)[] = [];
const stores: ReturnType<typeof useSessionStore>[] = [];

function pendingSave(result = true) {
  const save = vi.fn(async () => result);
  unregisters.push(registerPendingSave(save));
  return save;
}

async function startTab(pinia: Pinia = createPinia()) {
  setActivePinia(pinia);
  const store = useSessionStore(pinia);
  stores.push(store);
  await store.start();
  return store;
}

function setOnline(value: boolean) {
  Object.defineProperty(navigator, 'onLine', { value, configurable: true });
}

describe('sesión: inactividad (RF-AUTH-06)', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    vi.setSystemTime(START);
    installMemoryStorage();
    sessionStorage.clear();
    setOnline(true);
    vi.stubGlobal('location', { reload, origin: 'http://localhost' });
    reload.mockReset();
    keycloak.claims = claims();
    keycloak.listeners = {};
    keycloak.logout.mockReset().mockResolvedValue();
    keycloak.updateToken.mockReset().mockResolvedValue(true);
    api.getSettings.mockReset().mockResolvedValue({
      data: { idleTimeoutMinutes: 30, warningSeconds: 60 },
    });
    api.recordSessionEvent.mockReset().mockResolvedValue();
  });

  afterEach(() => {
    stores.splice(0).forEach((s) => s.stop());
    unregisters.splice(0).forEach((u) => u());
    vi.unstubAllGlobals();
    vi.useRealTimers();
  });

  it('usa los tiempos que devuelve la API', async () => {
    api.getSettings.mockResolvedValue({ data: { idleTimeoutMinutes: 10, warningSeconds: 120 } });
    const store = await startTab();

    await tick(8 * MINUTE - 1000);
    expect(store.phase).toBe('active');
    await tick(1000);
    expect(store.phase).toBe('warning');
    expect(store.remainingMs).toBe(2 * MINUTE);
  });

  it('si la API falla rigen 30 minutos y 60 segundos, y se vuelve a pedir', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => undefined);
    api.getSettings.mockRejectedValueOnce(new Error('Network Error'));
    api.getSettings.mockResolvedValue({ data: { idleTimeoutMinutes: 10, warningSeconds: 60 } });
    const store = await startTab();
    expect(store.settings).toEqual({ idleTimeoutMinutes: 30, warningSeconds: 60 });

    await tick(MINUTE);

    expect(store.settings.idleTimeoutMinutes).toBe(10);
  });

  it('la actividad en pantalla reinicia el contador', async () => {
    const store = await startTab();
    await tick(20 * MINUTE);
    act();
    expect(store.remainingMs).toBe(30 * MINUTE);

    await tick(28 * MINUTE);

    expect(store.phase).toBe('active');
    expect(api.recordSessionEvent).not.toHaveBeenCalled();
  });

  it('la actividad en otra pestaña mantiene la sesión', async () => {
    const store = await startTab();
    await tick(29.5 * MINUTE);
    expect(store.phase).toBe('warning');

    writeSessionRecord('sid-1', { at: Date.now() });
    await tick(1000);

    expect(store.phase).toBe('active');
  });

  it('en el aviso final vacía el autoguardado y solo «Seguir conectado» extiende la sesión', async () => {
    const store = await startTab();
    const save = pendingSave();

    await tick(29 * MINUTE);
    expect(store.phase).toBe('warning');
    expect(save).toHaveBeenCalledTimes(1);

    act();
    await tick(1000);
    expect(store.phase).toBe('warning');

    await store.stayConnected();

    expect(store.phase).toBe('active');
    expect(store.remainingMs).toBeGreaterThan(29 * MINUTE);
    expect(keycloak.updateToken).toHaveBeenCalledWith(-1);
    expect(readSessionRecord('sid-1')?.at).toBe(Date.now());
  });

  it('si «Seguir conectado» no puede renovar el token, lo avisa', async () => {
    keycloak.updateToken.mockRejectedValue(new Error('sin red'));
    const store = await startTab();
    await tick(29 * MINUTE);

    await store.stayConnected();

    expect(store.renewalFailed).toBe(true);
    keycloak.listeners.renewed();
    expect(store.renewalFailed).toBe(false);
  });

  it('al vencer vacía el autoguardado, registra SESSION_TIMEOUT y cierra la sesión', async () => {
    const order: string[] = [];
    unregisters.push(
      registerPendingSave(async () => {
        order.push('flush');
        return true;
      }),
    );
    api.recordSessionEvent.mockImplementation(async (event) => void order.push(event));
    keycloak.logout.mockImplementation(async () => void order.push('keycloak'));
    const store = await startTab();

    await tick(30 * MINUTE);

    expect(order).toEqual(['flush', 'flush', 'SESSION_TIMEOUT', 'keycloak']);
    expect(store.phase).toBe('closing');
    expect(isForcedExit()).toBe(true);
    expect(readSessionNotice()).toEqual({ reason: 'idle', idleMinutes: 30 });
    expect(readSessionRecord('sid-1')?.closed).toBe('idle');
  });

  it('un guardado colgado no impide cerrar', async () => {
    const store = await startTab();
    unregisters.push(registerPendingSave(() => new Promise<boolean>(() => undefined)));

    await tick(30 * MINUTE + FLUSH_TIMEOUT_MS);

    expect(store.phase).toBe('closing');
    expect(api.recordSessionEvent).toHaveBeenCalledWith('SESSION_TIMEOUT');
  });

  it('sin conexión espera a que vuelva para guardar, registrar y salir', async () => {
    const store = await startTab();
    const save = pendingSave(false);
    setOnline(false);

    await tick(31 * MINUTE);
    expect(store.waitingConnection).toBe(true);
    expect(api.recordSessionEvent).not.toHaveBeenCalled();
    expect(keycloak.logout).not.toHaveBeenCalled();
    save.mockClear();

    setOnline(true);
    window.dispatchEvent(new Event('online'));
    await tick();

    expect(save).toHaveBeenCalledTimes(1);
    expect(api.recordSessionEvent).toHaveBeenCalledWith('SESSION_TIMEOUT');
    expect(keycloak.logout).toHaveBeenCalledTimes(1);
  });

  it('tras una suspensión, el primer movimiento no revive la sesión vencida', async () => {
    const store = await startTab();

    vi.setSystemTime(START + 45 * MINUTE);
    act();
    await tick();

    expect(store.phase).toBe('closing');
    expect(api.recordSessionEvent).toHaveBeenCalledWith('SESSION_TIMEOUT');
  });

  it('con varias pestañas, una sola registra el cierre y la otra se recarga', async () => {
    const first = await startTab();
    const second = await startTab();
    const save = pendingSave();

    await tick(30 * MINUTE);

    expect([first.phase, second.phase]).toEqual(['closing', 'closing']);
    expect(save).toHaveBeenCalled();
    expect(api.recordSessionEvent).toHaveBeenCalledTimes(1);
    expect(keycloak.logout).toHaveBeenCalledTimes(1);
    await tick(FOLLOWER_RELOAD_MS);
    expect(reload).toHaveBeenCalledTimes(1);
  });

  it('al recargar una sesión que ya había vencido, la cierra', async () => {
    writeSessionRecord('sid-1', { at: START - 31 * MINUTE });

    const store = await startTab();

    expect(store.phase).toBe('closing');
    expect(api.recordSessionEvent).toHaveBeenCalledWith('SESSION_TIMEOUT');
  });

  it('completa un cierre por inactividad que otra pestaña dejó a medias', async () => {
    writeSessionRecord('sid-1', { at: START - MINUTE, closed: 'idle', by: 'otra' });

    await startTab();

    expect(keycloak.logout).toHaveBeenCalledTimes(1);
  });

  it('un ingreso nuevo no hereda la inactividad de la sesión anterior', async () => {
    writeSessionRecord('sid-anterior', { at: START - 31 * MINUTE, closed: 'idle', by: 'otra' });

    const store = await startTab();

    expect(store.phase).toBe('active');
    expect(api.recordSessionEvent).not.toHaveBeenCalled();
  });

  describe('token que deja de renovarse', () => {
    it('avisa el motivo al volver y no deja que el navegador retenga la salida', async () => {
      await startTab();

      keycloak.listeners.lost();

      expect(isForcedExit()).toBe(true);
      expect(readSessionNotice()).toEqual({ reason: 'renewal' });
    });

    it('si la sesión ya estaba vencida por inactividad, el motivo es ese', async () => {
      await startTab();
      vi.setSystemTime(START + 45 * MINUTE);

      keycloak.listeners.lost();

      expect(readSessionNotice()).toEqual({ reason: 'idle', idleMinutes: 30 });
    });

    it('no avisa nada si la sesión se cerró a propósito en otra pestaña', async () => {
      await startTab();
      writeSessionRecord('sid-1', { at: START, closed: 'logout' });

      keycloak.listeners.lost();

      expect(readSessionNotice()).toBeNull();
    });

    it('«Cerrar sesión» deja marcado que fue a propósito', async () => {
      await startTab();

      keycloak.listeners.logout();

      expect(readSessionRecord('sid-1')?.closed).toBe('logout');
    });
  });

  describe('duración máxima de la sesión', () => {
    it('avisa 15 minutos antes y vacía el autoguardado antes del final', async () => {
      // Ingreso hace 9 h 44 min: quedan 16 minutos de las 10 horas, y Keycloak recorta ahí el
      // vencimiento del refresh token.
      const now = Math.floor(START / 1000);
      keycloak.claims = claims({
        authTime: now - 36000 + 16 * 60,
        refresh: { iat: now, exp: now + 16 * 60 },
      });
      const store = await startTab();
      const save = pendingSave();
      expect(store.nearMaxSession).toBe(false);

      await tick(MINUTE);
      expect(store.nearMaxSession).toBe(true);
      act();
      await tick(13 * MINUTE);
      expect(save).not.toHaveBeenCalled();
      act();
      await tick(MINUTE);

      expect(save).toHaveBeenCalledTimes(1);
      keycloak.listeners.lost();
      expect(readSessionNotice()).toEqual({ reason: 'max' });
    });

    it('«Volver a ingresar» guarda y cierra sesión sin marcarlo como inactividad', async () => {
      const store = await startTab();
      const save = pendingSave();

      await store.signInAgain();

      expect(save).toHaveBeenCalled();
      expect(api.recordSessionEvent).toHaveBeenCalledWith('LOGOUT');
      expect(readSessionNotice()).toBeNull();
    });

    it('si queda algo sin guardar pregunta antes de volver a ingresar', async () => {
      const confirm = vi.fn(() => false);
      vi.stubGlobal('confirm', confirm);
      const store = await startTab();
      pendingSave(false);

      await store.signInAgain();

      expect(confirm).toHaveBeenCalled();
      expect(keycloak.logout).not.toHaveBeenCalled();
    });
  });
});
