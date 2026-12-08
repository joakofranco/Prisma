import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { enableAutoUnmount, mount } from '@vue/test-utils';
import { createPinia, setActivePinia } from 'pinia';
import { installMemoryStorage } from '../helpers/memoryStorage';

const settings = vi.hoisted(() => ({ get: vi.fn() }));

vi.mock('@/services/resources', () => ({
  accountService: { recordSessionEvent: vi.fn() },
  sessionSettingsService: settings,
}));
vi.mock('@/services/auth', () => ({
  initKeycloak: vi.fn(),
  loginKeycloak: vi.fn(),
  logoutKeycloak: vi.fn(),
  getKeycloak: vi.fn(() => null),
  updateToken: vi.fn(async () => true),
  startTokenRefresh: vi.fn(),
  stopTokenRefresh: vi.fn(),
  getSessionClaims: () => ({ sid: 'sid-1', authTime: null, refresh: null, timeSkew: 0 }),
  setSessionListeners: vi.fn(),
}));
vi.mock('@/plugins/logrocket', () => ({ identifyLogRocketUser: vi.fn() }));

import SessionMonitor from '@/components/session/SessionMonitor.vue';
import IdleCountdown from '@/components/session/IdleCountdown.vue';
import { useAuthStore } from '@/stores/auth';
import { writeSessionNotice } from '@/utils/sessionState';

enableAutoUnmount(afterEach);

const tick = (ms = 0) => vi.advanceTimersByTimeAsync(ms);
const find = (testId: string) => document.body.querySelector(`[data-testid="${testId}"]`);

async function mountSession() {
  const pinia = createPinia();
  setActivePinia(pinia);
  useAuthStore().isAuthenticated = true;
  const global = { plugins: [pinia] };
  mount(SessionMonitor, { global });
  const countdown = mount(IdleCountdown, { global });
  await tick();
  return countdown;
}

describe('sesión en pantalla', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    installMemoryStorage();
    sessionStorage.clear();
    settings.get.mockResolvedValue({ data: { idleTimeoutMinutes: 30, warningSeconds: 60 } });
  });

  afterEach(() => {
    vi.useRealTimers();
    document.body.innerHTML = '';
  });

  it('el contador se destaca en los últimos 5 minutos', async () => {
    const countdown = await mountSession();
    const chip = () => countdown.find('[data-testid="idle-countdown"]');
    expect(chip().text()).toContain('30:00');
    expect(chip().attributes('data-urgent')).toBe('false');

    await tick(25 * 60_000);

    expect(chip().text()).toContain('5:00');
    expect(chip().attributes('data-urgent')).toBe('true');
  });

  it('muestra el aviso final y «Seguir conectado» lo cierra', async () => {
    await mountSession();
    expect(find('session-warning')).toBeNull();

    await tick(29 * 60_000);
    expect(find('session-warning')?.textContent).toContain('1:00');
    expect(document.activeElement).toBe(find('stay-connected'));
    (find('stay-connected') as HTMLButtonElement).click();
    await tick(1000);

    expect(find('session-warning')).toBeNull();
  });

  it('al volver a ingresar cuenta una sola vez por qué se cerró la sesión', async () => {
    writeSessionNotice({ reason: 'idle', idleMinutes: 30 });
    await mountSession();

    expect(find('session-notice')?.textContent).toContain('30 minutos sin actividad');
    expect(sessionStorage.getItem('prisma:session-notice')).toBeNull();
  });
});
