import { beforeEach, describe, expect, it, vi } from 'vitest';
import { flushPromises, mount } from '@vue/test-utils';
import { createPinia, setActivePinia } from 'pinia';

const api = vi.hoisted(() => ({ document: vi.fn(), status: vi.fn(), accept: vi.fn() }));
const auth = vi.hoisted(() => ({ logout: vi.fn() }));
vi.mock('@/services/agreement', () => ({ agreementService: api, onAgreementRequired: vi.fn() }));
vi.mock('@/stores/auth', () => ({ useAuthStore: () => auth }));

import AgreementLink from '@/components/agreement/AgreementLink.vue';
import { useAgreementStore } from '@/stores/agreement';
import { isAgreementPath } from '@/utils/agreement';
import AgreementGate from '@/views/agreement/AgreementGate.vue';
import AgreementView from '@/views/agreement/AgreementView.vue';

const text = {
  version: '0.1',
  status: 'preliminar',
  preliminary: true,
  content: '# Términos de uso\n\nCuerpo del texto.',
};

async function mountGate() {
  const pinia = createPinia();
  setActivePinia(pinia);
  const wrapper = mount(AgreementGate, { global: { plugins: [pinia] } });
  await useAgreementStore().check();
  await flushPromises();
  return wrapper;
}

describe('pantalla de aceptación', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    api.status.mockResolvedValue({ data: { accepted: false } });
    api.document.mockResolvedValue({ data: text });
    api.accept.mockResolvedValue({ data: { accepted: true } });
  });

  it('muestra el texto y avisa que es preliminar', async () => {
    const wrapper = await mountGate();

    expect(wrapper.find('h1').text()).toBe('Términos de uso');
    expect(wrapper.find('[data-testid="agreement-preliminary"]').text()).toBe(
      'Texto preliminar, en validación',
    );
    expect(wrapper.text()).toContain('Versión 0.1');
  });

  it('un texto aprobado no lleva el aviso', async () => {
    api.document.mockResolvedValue({ data: { ...text, preliminary: false, status: 'aprobado' } });

    const wrapper = await mountGate();

    expect(wrapper.find('[data-testid="agreement-preliminary"]').exists()).toBe(false);
  });

  it('exige marcar la casilla antes de aceptar', async () => {
    const wrapper = await mountGate();
    const button = wrapper.find('[data-testid="agreement-accept"]');
    expect(button.attributes('disabled')).toBeDefined();
    await wrapper.find('form').trigger('submit');
    expect(api.accept).not.toHaveBeenCalled();

    await wrapper.find('input[type="checkbox"]').setValue(true);
    expect(button.attributes('disabled')).toBeUndefined();
    await wrapper.find('form').trigger('submit');
    await flushPromises();

    expect(api.accept).toHaveBeenCalledWith('0.1');
    expect(useAgreementStore().state).toBe('accepted');
  });

  it('permite cerrar la sesión sin aceptar', async () => {
    const wrapper = await mountGate();

    await wrapper.find('[data-testid="agreement-logout"]').trigger('click');

    expect(auth.logout).toHaveBeenCalledTimes(1);
    expect(api.accept).not.toHaveBeenCalled();
  });

  it('si la consulta falla ofrece reintentar y cerrar sesión', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => undefined);
    api.status.mockRejectedValueOnce(new Error('sin red'));
    const wrapper = await mountGate();

    expect(wrapper.find('[data-testid="agreement-logout"]').exists()).toBe(true);
    await wrapper.find('[data-testid="agreement-retry"]').trigger('click');
    await flushPromises();

    expect(wrapper.find('[data-testid="agreement-accept"]').exists()).toBe(true);
  });
});

describe('página pública y enlace permanente', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    api.document.mockResolvedValue({ data: text });
  });

  it('la página pública muestra el texto sin pedir aceptación', async () => {
    const wrapper = mount(AgreementView);
    await flushPromises();

    expect(wrapper.text()).toContain('Cuerpo del texto.');
    expect(wrapper.find('input[type="checkbox"]').exists()).toBe(false);
    expect(api.status).not.toHaveBeenCalled();
  });

  it('avisa si no puede cargar el texto', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => undefined);
    api.document.mockRejectedValue(new Error('sin red'));

    const wrapper = mount(AgreementView);
    await flushPromises();

    expect(wrapper.find('[role="alert"]').text()).toContain('No se pudo cargar el texto');
  });

  it('el enlace abre el texto en otra pestaña', () => {
    const link = mount(AgreementLink).find('a');

    expect(link.attributes('href')).toBe('/terminos');
    expect(link.attributes('target')).toBe('_blank');
  });

  it('reconoce la ruta pública, con o sin barra final', () => {
    expect(isAgreementPath('/terminos')).toBe(true);
    expect(isAgreementPath('/terminos/')).toBe(true);
    expect(isAgreementPath('/terminos/otra')).toBe(false);
    expect(isAgreementPath('/dashboard')).toBe(false);
  });
});
