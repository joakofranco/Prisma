import { describe, it, expect, vi, beforeEach } from 'vitest';
import { mount, flushPromises } from '@vue/test-utils';
import { createPinia, setActivePinia } from 'pinia';
import { reactive } from 'vue';
import { createRouter, createMemoryHistory } from 'vue-router';

const http = vi.hoisted(() => ({ get: vi.fn() }));
const authState = vi.hoisted(() => ({
  value: null as unknown as { isAuthenticated: boolean; getAccessToken: () => string | null },
}));

const agreement = vi.hoisted(() => ({
  status: vi.fn(),
  document: vi.fn(),
  accept: vi.fn(),
  required: null as null | (() => void),
}));

vi.mock('axios', () => ({ default: { get: http.get, isAxiosError: () => false } }));
vi.mock('@/services/agreement', () => ({
  agreementService: agreement,
  onAgreementRequired: (handler: () => void) => (agreement.required = handler),
}));
vi.mock('@/stores/auth', () => ({ useAuthStore: () => authState.value }));
// AppLayout (aunque se reemplace por un stub) importa el banner, que importa los servicios.
vi.mock('@/services/resources', () => ({ organizationsService: {} }));

import App from '../src/App.vue';

async function mountApp() {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/', component: { template: '<div />' } }],
  });
  await router.push('/');
  await router.isReady();

  const wrapper = mount(App, {
    global: {
      plugins: [createPinia(), router],
      stubs: {
        NotificationToast: true,
        SessionMonitor: true,
        RouterView: true,
        AgreementGate: { template: '<div data-testid="agreement-gate" />' },
        AppLayout: { template: '<div><slot /></div>' },
      },
    },
  });
  await flushPromises();
  return wrapper;
}

describe('App', () => {
  beforeEach(() => {
    setActivePinia(createPinia());
    vi.clearAllMocks();
    authState.value = reactive({ isAuthenticated: false, getAccessToken: () => null });
    agreement.status.mockResolvedValue({ data: { accepted: true } });
    agreement.document.mockResolvedValue({
      data: { version: '0.1', status: 'preliminar', preliminary: true, content: 'texto' },
    });
    http.get.mockResolvedValue({
      data: {
        application: 'prisma-backend-core',
        version: '0.6.0',
        environment: 'development',
        development: true,
      },
    });
  });

  it('monta el componente raíz con el outlet del router', async () => {
    const wrapper = await mountApp();

    expect(wrapper.findComponent({ name: 'RouterView' }).exists()).toBe(true);
  });

  it('pide la versión y el entorno de la API al arrancar, y otra vez al iniciar sesión', async () => {
    await mountApp();
    expect(http.get).toHaveBeenCalledTimes(1);

    authState.value.isAuthenticated = true;
    await flushPromises();

    expect(http.get).toHaveBeenCalledTimes(2);
  });

  it('en un entorno de desarrollo muestra el cartel', async () => {
    const wrapper = await mountApp();

    expect(wrapper.find('[data-testid="environment-banner"]').exists()).toBe(true);
  });

  const gate = '[data-testid="agreement-gate"]';
  const views = (wrapper: Awaited<ReturnType<typeof mountApp>>) =>
    wrapper.findComponent({ name: 'RouterView' });

  it('sin aceptar los términos muestra solo esa pantalla y no monta las vistas', async () => {
    authState.value.isAuthenticated = true;
    agreement.status.mockResolvedValue({ data: { accepted: false } });

    const wrapper = await mountApp();

    expect(wrapper.find(gate).exists()).toBe(true);
    expect(views(wrapper).exists()).toBe(false);
    // El control de la sesión por inactividad sigue activo aunque falte aceptar.
    expect(wrapper.findComponent({ name: 'SessionMonitor' }).exists()).toBe(true);

    // Al cerrar la sesión las vistas tampoco llegan a montarse.
    authState.value.isAuthenticated = false;
    await flushPromises();
    expect(views(wrapper).exists()).toBe(false);
  });

  it('con los términos aceptados muestra la aplicación', async () => {
    authState.value.isAuthenticated = true;

    const wrapper = await mountApp();

    expect(wrapper.find(gate).exists()).toBe(false);
    expect(views(wrapper).exists()).toBe(true);
  });

  it('si se publica otra versión, oculta las vistas abiertas sin destruirlas', async () => {
    authState.value.isAuthenticated = true;
    const wrapper = await mountApp();
    agreement.status.mockResolvedValue({ data: { accepted: false } });

    agreement.required?.();
    await flushPromises();

    expect(wrapper.find(gate).exists()).toBe(true);
    expect(views(wrapper).exists()).toBe(true);
  });
});
