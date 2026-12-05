import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils';
import { createPinia, setActivePinia } from 'pinia';

const service = vi.hoisted(() => ({ get: vi.fn(), update: vi.fn() }));

vi.mock('@/services/resources', () => ({
  sessionSettingsService: service,
  accountService: {},
}));
vi.mock('@/plugins/logrocket', () => ({ identifyLogRocketUser: vi.fn() }));

import SessionSettingsPanel from '@/components/settings/SessionSettingsPanel.vue';
import { useSessionStore } from '@/stores/session';

enableAutoUnmount(afterEach);

async function mountPanel() {
  const pinia = createPinia();
  setActivePinia(pinia);
  const wrapper = mount(SessionSettingsPanel, { global: { plugins: [pinia] } });
  await flushPromises();
  return wrapper;
}

const idle = '#session-idle-minutes';

describe('panel de configuración de sesión', () => {
  beforeEach(() => {
    service.get.mockReset().mockResolvedValue({
      data: { idleTimeoutMinutes: 30, warningSeconds: 60 },
    });
    service.update.mockReset().mockImplementation(async (data) => ({ data }));
  });

  it('guarda los valores y los aplica en la pestaña', async () => {
    const wrapper = await mountPanel();

    await wrapper.find(idle).setValue('15');
    await wrapper.find('form').trigger('submit');
    await flushPromises();

    expect(service.update).toHaveBeenCalledWith({ idleTimeoutMinutes: 15, warningSeconds: 60 });
    expect(useSessionStore().settings.idleTimeoutMinutes).toBe(15);
  });

  it('no deja guardar valores fuera de rango', async () => {
    const wrapper = await mountPanel();

    await wrapper.find(idle).setValue('200');
    await wrapper.find('form').trigger('submit');

    expect(service.update).not.toHaveBeenCalled();
    expect(wrapper.text()).toContain('entre 5 y 120');
  });

  it('avisa que más de 30 minutos choca con la inactividad de Keycloak', async () => {
    const wrapper = await mountPanel();
    expect(wrapper.find('[data-testid="session-keycloak-warning"]').exists()).toBe(false);

    await wrapper.find(idle).setValue('60');

    expect(wrapper.find('[data-testid="session-keycloak-warning"]').exists()).toBe(true);
  });

  it('sin los valores vigentes no ofrece el formulario', async () => {
    service.get.mockRejectedValue(new Error('Network Error'));

    const wrapper = await mountPanel();

    expect(wrapper.find('form').exists()).toBe(false);
  });
});
