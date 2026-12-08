import { describe, it, expect, vi, beforeEach } from 'vitest';
import { mount, flushPromises } from '@vue/test-utils';
import { setActivePinia, createPinia } from 'pinia';

const dashboardService = vi.hoisted(() => ({ getStats: vi.fn() }));
const evaluationsService = vi.hoisted(() => ({ getAll: vi.fn() }));

vi.mock('@/services/resources', () => ({ dashboardService, evaluationsService }));
vi.mock('@/stores/auth', () => ({
  useAuthStore: () => ({ isAdmin: false, hasRole: () => false, hasAnyRole: () => false }),
}));
vi.mock('vue-router', () => ({ useRouter: () => ({ push: vi.fn() }) }));

import DashboardView from '@/views/dashboard/DashboardView.vue';
import StatsCard from '@/components/common/StatsCard.vue';

const STATS = {
  totalEvaluations: 3,
  activeOrganizations: 2,
  avgMaturityLevel: 0,
  pendingImprovements: 0,
  evaluationsByStatus: {},
};

async function mountDashboard() {
  const wrapper = mount(DashboardView, {
    global: {
      stubs: {
        RouterLink: true,
        'router-link': true,
        MaturityByFunctionCard: true,
        StatusDoughnutChart: true,
      },
    },
  });
  await flushPromises();
  return wrapper;
}

const cardValues = (w: Awaited<ReturnType<typeof mountDashboard>>) =>
  w.findAllComponents(StatsCard).map((c) => c.props('value'));

describe('DashboardView: fallas de carga', () => {
  beforeEach(() => {
    setActivePinia(createPinia());
    vi.clearAllMocks();
    vi.spyOn(console, 'error').mockImplementation(() => {});
    dashboardService.getStats.mockResolvedValue({ data: STATS });
    evaluationsService.getAll.mockResolvedValue({ data: { data: [], total: 0 } });
  });

  it('muestra los valores que responde la API, incluidos los ceros', async () => {
    const wrapper = await mountDashboard();

    expect(cardValues(wrapper)).toEqual([3, 2, '0.0', 0]);
    expect(wrapper.find('[data-testid="dashboard-stats-error"]').exists()).toBe(false);
  });

  it('si fallan las estadísticas avisa y no inventa ningún valor', async () => {
    dashboardService.getStats.mockRejectedValueOnce(new Error('sin conexión'));

    const wrapper = await mountDashboard();

    expect(cardValues(wrapper)).toEqual(['—', '—', '—', '—']);
    expect(wrapper.findComponent({ name: 'StatusDoughnutChart' }).exists()).toBe(false);
    expect(wrapper.text()).not.toContain('No hay evaluaciones aún');
    expect(wrapper.find('[data-testid="dashboard-stats-error"]').text()).toContain('sin conexión');

    await wrapper.find('[data-testid="dashboard-stats-retry"]').trigger('click');
    await flushPromises();
    expect(cardValues(wrapper)).toEqual([3, 2, '0.0', 0]);
    expect(wrapper.find('[data-testid="dashboard-stats-error"]').exists()).toBe(false);
  });

  it('si una recarga falla no deja los valores anteriores', async () => {
    const first = await mountDashboard();
    first.unmount();
    dashboardService.getStats.mockRejectedValueOnce(new Error('sin conexión'));

    const wrapper = await mountDashboard();

    expect(cardValues(wrapper)).toEqual(['—', '—', '—', '—']);
  });

  it('si falla la lista de últimas evaluaciones lo informa y permite reintentar', async () => {
    evaluationsService.getAll.mockRejectedValueOnce(new Error('sin conexión'));

    const wrapper = await mountDashboard();

    const alert = wrapper.find('[data-testid="dashboard-evaluations-error"]');
    expect(alert.text()).toContain('No se pudieron cargar las últimas evaluaciones');
    expect(wrapper.text()).not.toContain('No hay datos disponibles');

    await wrapper.find('[data-testid="dashboard-evaluations-retry"]').trigger('click');
    await flushPromises();
    expect(wrapper.find('[data-testid="dashboard-evaluations-error"]').exists()).toBe(false);
    expect(wrapper.text()).toContain('No hay datos disponibles');
  });
});
