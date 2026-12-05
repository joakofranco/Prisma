import { describe, it, expect, vi, beforeEach } from 'vitest';
import { mount, flushPromises } from '@vue/test-utils';
import { defineComponent, h } from 'vue';

// Tarjeta «Madurez por Función» del Panel.
const dashboardService = vi.hoisted(() => ({ getMaturityByFunction: vi.fn() }));
vi.mock('@/services/resources', () => ({ dashboardService }));
vi.mock('@/stores/theme', () => ({ useThemeStore: () => ({ theme: 'light' }) }));
// Chart.js dibuja en un <canvas>: el stub expone las etiquetas y los valores que recibe.
vi.mock('vue-chartjs', () => ({
  Bar: defineComponent({
    props: { data: { type: Object, required: true }, options: { type: Object, default: null } },
    setup(props) {
      return () =>
        h('div', { 'data-testid': 'chart' }, [
          (props.data as { labels: string[] }).labels.join(' | '),
        ]);
    },
  }),
}));

import MaturityByFunctionCard from '@/components/dashboard/MaturityByFunctionCard.vue';
import BaseSelect from '@/components/common/BaseSelect.vue';

const VIEW = {
  organizationId: 'org-1',
  organizationName: 'Novatek',
  evaluationId: 'ev-2',
  evaluationName: 'Segunda evaluación',
  organizations: [
    { id: 'org-1', name: 'Novatek' },
    { id: 'org-2', name: 'Rivera' },
  ],
  evaluations: [
    { id: 'ev-2', name: 'Segunda evaluación', status: 'IN_PROGRESS', createdAt: '2026-11-20' },
    { id: 'ev-1', name: 'Primera evaluación', status: 'APPROVED', createdAt: '2026-03-14' },
  ],
  functions: [
    { functionId: 'f1', code: 'GV', name: 'Gobernar', level: 1.4 },
    { functionId: 'f2', code: 'PR', name: 'Proteger', level: 0 },
  ],
};

const EMPTY = {
  organizationId: null,
  organizationName: null,
  evaluationId: null,
  evaluationName: null,
  organizations: [],
  evaluations: [],
  functions: [],
};

async function mountCard() {
  const wrapper = mount(MaturityByFunctionCard);
  await flushPromises();
  return wrapper;
}

type Card = Awaited<ReturnType<typeof mountCard>>;

const select = (w: Card, label: string) =>
  w.findAllComponents(BaseSelect).find((s) => s.props('label') === label);

describe('MaturityByFunctionCard', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    dashboardService.getMaturityByFunction.mockResolvedValue({ data: VIEW });
  });

  it('indica organización y evaluación y muestra cada valor con un decimal, también el 0,0', async () => {
    const wrapper = await mountCard();

    expect(dashboardService.getMaturityByFunction).toHaveBeenCalledWith({});
    expect(wrapper.find('[data-testid="function-maturity-context"]').text()).toBe(
      'Novatek · Segunda evaluación',
    );
    expect(wrapper.find('[data-testid="chart"]').text()).toBe('Gobernar · 1,4 | Proteger · 0,0');
    expect(wrapper.find('[aria-label^="Madurez por función"]').attributes('aria-label')).toBe(
      'Madurez por función (nivel 0 a 4). Gobernar 1,4, Proteger 0,0',
    );
  });

  it('se oculta cuando no hay evaluaciones con resultados', async () => {
    dashboardService.getMaturityByFunction.mockResolvedValue({ data: EMPTY });

    const wrapper = await mountCard();

    expect(wrapper.find('[data-testid="function-maturity"]').exists()).toBe(false);
    expect(wrapper.text()).toBe('');
  });

  it('con una sola organización ofrece solo el selector de evaluación', async () => {
    dashboardService.getMaturityByFunction.mockResolvedValue({
      data: { ...VIEW, organizations: [VIEW.organizations[0]] },
    });

    const wrapper = await mountCard();

    expect(select(wrapper, 'Organización')).toBeUndefined();
    expect(select(wrapper, 'Evaluación')?.props('options')).toHaveLength(2);
  });

  it('vuelve a pedir los datos al cambiar de organización o de evaluación', async () => {
    const wrapper = await mountCard();

    select(wrapper, 'Evaluación')!.vm.$emit('update:modelValue', 'ev-1');
    await flushPromises();
    expect(dashboardService.getMaturityByFunction).toHaveBeenLastCalledWith({
      evaluationId: 'ev-1',
    });

    select(wrapper, 'Organización')!.vm.$emit('update:modelValue', 'org-2');
    await flushPromises();
    expect(dashboardService.getMaturityByFunction).toHaveBeenLastCalledWith({
      organizationId: 'org-2',
    });
  });

  it('si la API falla informa el error sin mostrar ningún valor, y permite reintentar', async () => {
    dashboardService.getMaturityByFunction.mockRejectedValueOnce(new Error('sin conexión'));

    const wrapper = await mountCard();

    expect(wrapper.text()).toContain('sin conexión');
    expect(wrapper.find('[data-testid="chart"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="function-maturity-context"]').exists()).toBe(false);

    await wrapper.find('[data-testid="function-maturity-retry"]').trigger('click');
    await flushPromises();
    expect(wrapper.find('[data-testid="chart"]').exists()).toBe(true);
  });

  it('si falla el cambio de selección no deja los valores de la anterior', async () => {
    const wrapper = await mountCard();
    dashboardService.getMaturityByFunction.mockRejectedValueOnce(new Error('sin conexión'));

    select(wrapper, 'Evaluación')!.vm.$emit('update:modelValue', 'ev-1');
    await flushPromises();

    expect(wrapper.find('[data-testid="chart"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="function-maturity-context"]').exists()).toBe(false);
  });

  it('una respuesta atrasada no pisa la selección más nueva', async () => {
    const wrapper = await mountCard();
    let resolveSlow: (value: unknown) => void = () => {};
    dashboardService.getMaturityByFunction
      .mockReturnValueOnce(new Promise((resolve) => (resolveSlow = resolve)))
      .mockResolvedValueOnce({ data: { ...VIEW, evaluationName: 'La nueva' } });

    select(wrapper, 'Evaluación')!.vm.$emit('update:modelValue', 'ev-1');
    select(wrapper, 'Evaluación')!.vm.$emit('update:modelValue', 'ev-2');
    await flushPromises();
    resolveSlow({ data: { ...VIEW, evaluationName: 'La atrasada' } });
    await flushPromises();

    expect(wrapper.find('[data-testid="function-maturity-context"]').text()).toContain('La nueva');
  });
});
