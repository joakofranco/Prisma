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

describe('DashboardView: escala de madurez', () => {
  beforeEach(() => {
    setActivePinia(createPinia());
    vi.clearAllMocks();
    dashboardService.getStats.mockResolvedValue({
      data: {
        totalEvaluations: 1,
        activeOrganizations: 1,
        avgMaturityLevel: 2.2,
        pendingImprovements: 0,
        evaluationsByStatus: {},
        maturityByFunction: [],
      },
    });
    evaluationsService.getAll.mockResolvedValue({ data: { data: [], total: 0 } });
  });

  it('la madurez promedio se informa en la escala 0 a 4', async () => {
    const wrapper = mount(DashboardView, {
      global: { stubs: { RouterLink: true, 'router-link': true } },
    });
    await flushPromises();

    expect(wrapper.text()).toContain('Escala 0 a 4');
    expect(wrapper.text()).not.toContain('1-5');
  });
});
