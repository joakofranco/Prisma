import { describe, it, expect, vi, beforeEach } from 'vitest';
import { mount } from '@vue/test-utils';
import { setActivePinia, createPinia } from 'pinia';
import { defineComponent, h } from 'vue';

// RF-VIZ-07 (PRI-321): gráfico del avance por período. Chart.js no dibuja en jsdom: se reemplaza
// <Line> por un stub que guarda los datos, las opciones y el plugin de las marcas.
interface Captured {
  data: { labels: string[]; datasets: { type: string; label: string; data: number[] }[] };
  options: {
    layout: { padding: { top: number } };
    scales: { y1: { position: string } };
    plugins: {
      tooltip: {
        callbacks: {
          title: (items: { dataIndex: number }[]) => string;
          label: (item: { dataIndex: number; datasetIndex: number }) => string | string[];
          footer: (items: { dataIndex: number }[]) => string;
        };
        filter: (item: { datasetIndex: number }) => boolean;
      };
    };
    onClick: (e: unknown, elements: { index: number }[]) => void;
  };
  plugins: { afterDatasetsDraw: (chart: unknown) => void }[];
}
const captured = vi.hoisted(() => ({}) as Captured);
vi.mock('vue-chartjs', () => ({
  Line: defineComponent({
    props: {
      data: { type: Object, required: true },
      options: { type: Object, required: true },
      plugins: { type: Array, required: true },
    },
    setup(props) {
      return () => {
        Object.assign(captured, props);
        return h('canvas');
      };
    },
  }),
}));

import EvaluationProgressChart from '@/components/charts/EvaluationProgressChart.vue';
import { useThemeStore } from '@/stores/theme';
import { layoutBadges, statusMarks, type StatusMark } from '@/utils/statusMarkers';
import type { EvaluationProgress, ProgressPeriod } from '@/types';

const change = (code: string, functionName: string) => ({
  controlId: code,
  code,
  description: code,
  functionName,
  changedAt: '2026-06-03T12:00:00',
  changedBy: null,
});

const period = (
  start: string,
  end: string,
  over: Partial<ProgressPeriod> = {},
): ProgressPeriod => ({
  periodStart: start,
  periodEnd: end,
  compliantControls: 0,
  answeredControls: 0,
  totalControls: 10,
  responseActivity: 0,
  evidenceActivity: 0,
  gained: [],
  lost: [],
  ...over,
});

function fakeCtx() {
  const texts: { text: string; x: number; y: number }[] = [];
  return {
    texts,
    fillStyle: '',
    save: vi.fn(),
    restore: vi.fn(),
    beginPath: vi.fn(),
    moveTo: vi.fn(),
    lineTo: vi.fn(),
    stroke: vi.fn(),
    fill: vi.fn(),
    roundRect: vi.fn(),
    setLineDash: vi.fn(),
    measureText: (t: string) => ({ width: t.length * 6 }),
    fillText: vi.fn((text: string, x: number, y: number) => texts.push({ text, x, y })),
  };
}

/** Dibuja el plugin con los períodos separados por `step` píxeles. */
function draw(step: number) {
  const ctx = fakeCtx();
  captured.plugins[0]!.afterDatasetsDraw({
    ctx,
    chartArea: { top: 24, bottom: 100, left: 0, right: step * 3 },
    scales: { x: { getPixelForValue: (i: number) => i * step } },
  });
  return ctx;
}

const event = (status: string, occurredAt: string) => ({ status, label: status, occurredAt });

/** El caso reproducido en dev: tres cambios de estado el mismo día, en el último período. */
const sameDay: EvaluationProgress['statusEvents'] = [
  event('IN_PROGRESS', '2026-06-01T12:00:00'),
  event('APPROVED', '2026-06-16T10:07:30'),
  event('READY_FOR_AUDIT', '2026-06-16T10:05:00'),
  event('IN_AUDIT', '2026-06-16T10:07:05'),
];

const progress: EvaluationProgress = {
  evaluationId: 'e-1',
  evaluationName: 'EVA-1',
  status: 'IN_PROGRESS',
  statusLabel: 'En Curso',
  profileName: 'Estándar',
  startedAt: '2026-06-01T12:00:00',
  compliantControls: 3,
  answeredControls: 4,
  totalControls: 10,
  last30DaysDelta: 2,
  last30DaysAnsweredDelta: 1,
  granularity: 'WEEK',
  periods: [
    period('2026-05-25', '2026-05-31'),
    period('2026-06-01', '2026-06-07', {
      compliantControls: 2,
      answeredControls: 3,
      responseActivity: 4,
      evidenceActivity: 1,
      gained: [change('PR.AA-1', 'Proteger'), change('ID.AM-1', 'Identificar')],
    }),
    period('2026-06-08', '2026-06-14', { compliantControls: 2, answeredControls: 3 }),
    period('2026-06-15', '2026-06-21', {
      compliantControls: 3,
      answeredControls: 4,
      responseActivity: 3,
      gained: [change('PR.DS-2', 'Proteger'), change('DE.CM-1', 'Detectar')],
      lost: [change('ID.AM-1', 'Identificar')],
    }),
  ],
  statusEvents: [
    { status: 'IN_PROGRESS', label: 'En Curso', occurredAt: '2026-06-01T12:00:00' },
    { status: 'READY_FOR_AUDIT', label: 'Lista', occurredAt: '2026-06-09T12:00:00' },
    { status: 'RETURNED', label: 'Devuelta', occurredAt: '2026-06-10T12:00:00' },
    { status: 'IN_PROGRESS', label: 'En Curso', occurredAt: '2026-06-16T12:00:00' },
    { status: 'ARCHIVED', label: 'Archivada', occurredAt: '2026-06-16T12:00:00' },
  ],
};

describe('EvaluationProgressChart (PRI-321)', () => {
  beforeEach(() => setActivePinia(createPinia()));

  it('dos líneas (respondido y cumple) y barras de actividad, arrancando en 0', () => {
    mount(EvaluationProgressChart, { props: { progress } });
    const [answered, compliant, activity] = captured.data.datasets;

    expect(captured.data.labels).toEqual(['25/05', '01/06', '08/06', '15/06']);
    expect(answered!.label).toBe('% respondido');
    expect(answered!.data).toEqual([0, 30, 30, 40]);
    expect(compliant!.label).toBe('% que cumple');
    expect(compliant!.data).toEqual([0, 20, 20, 30]);
    expect(activity!.type).toBe('bar');
    expect(activity!.data).toEqual([0, 5, 0, 3]);
    expect(captured.options.scales.y1.position).toBe('right');
  });

  it('numera los cambios de estado en orden cronológico, salvo el inicio', () => {
    const w = mount(EvaluationProgressChart, { props: { progress } });
    const marks = (w.vm as unknown as { markers: StatusMark[] }).markers;

    expect(marks.map((m) => [m.number, m.index, m.label])).toEqual([
      [1, 2, 'Enviada a auditoría'],
      [2, 2, 'Devuelta con observaciones'],
      [3, 3, 'Reanudada'],
    ]);
  });

  it('la lista de referencias muestra número, cambio, fecha y hora, en orden cronológico', () => {
    const w = mount(EvaluationProgressChart, {
      props: { progress: { ...progress, statusEvents: sameDay } },
    });
    const items = w.findAll('[data-testid="progress-marks"] li');

    const parts = items.map((li) => [
      li.find('span').text(),
      li.find('span.font-medium').text(),
      li.find('time').text(),
    ]);
    expect(parts).toEqual([
      ['1', 'Enviada a auditoría', '16/06/2026 10:05'],
      ['2', 'En auditoría', '16/06/2026 10:07'],
      ['3', 'Aprobada', '16/06/2026 10:07'],
    ]);
    expect(items[0]!.find('time').attributes('datetime')).toBe('2026-06-16T10:05:00');
    const chart = w.find('[role="img"]');
    expect(chart.attributes('aria-describedby')).toBe(
      w.find('[data-testid="progress-marks"]').attributes('id'),
    );
    expect(chart.attributes('aria-label')).toContain('3 cambios de estado detallados');
    expect(captured.options.layout.padding.top).toBeGreaterThan(0);
  });

  it('sin cambios de estado no hay lista ni espacio reservado', () => {
    const w = mount(EvaluationProgressChart, {
      props: { progress: { ...progress, statusEvents: [progress.statusEvents[0]!] } },
    });

    expect(w.find('[data-testid="progress-marks"]').exists()).toBe(false);
    expect(w.find('[role="img"]').attributes('aria-label')).not.toContain('cambio');
    expect(w.find('[role="img"]').attributes('aria-describedby')).toBeUndefined();
    expect(captured.options.layout.padding.top).toBe(0);
  });

  it('la leyenda de las series va entre el gráfico y las referencias', () => {
    const w = mount(EvaluationProgressChart, {
      props: { progress },
      slots: { legend: '<p data-testid="legend">leyenda</p>' },
    });
    const html = w.html();

    expect(html.indexOf('<canvas')).toBeLessThan(html.indexOf('data-testid="legend"'));
    expect(html.indexOf('data-testid="legend"')).toBeLessThan(html.indexOf('progress-marks'));
  });

  it('el tooltip resume trabajo, resultado, actividad y cambio por función', () => {
    mount(EvaluationProgressChart, { props: { progress } });
    const cb = captured.options.plugins.tooltip.callbacks;

    expect(cb.title([{ dataIndex: 3 }])).toBe('Semana del 15/06 al 21/06');
    const lines = cb.label({ dataIndex: 3, datasetIndex: 0 }) as string[];
    expect(lines[0]).toBe('Respondidos: 4 de 10 (40 %)');
    expect(lines[1]).toBe('Cumplen: 3 de 10 (30 %)');
    expect(lines[2]).toBe('Actividad: 3 respuestas guardadas');
    expect(lines).toContain('▲ +2 pasaron a «Cumple»');
    expect(lines).toContain('▼ −1 pasaron a «No cumple»');
    expect(lines).toContain('  Proteger +1');
    expect(lines).toContain('  Identificar −1');
    expect((cb.label({ dataIndex: 1, datasetIndex: 0 }) as string[])[2]).toBe(
      'Actividad: 4 respuestas guardadas y 1 evidencia',
    );
    expect(cb.label({ dataIndex: 3, datasetIndex: 1 })).toBe('');
    expect(captured.options.plugins.tooltip.filter({ datasetIndex: 2 })).toBe(false);
    expect(cb.footer([{ dataIndex: 3 }])).toBe('Clic para ver qué controles fueron');
    expect(cb.footer([{ dataIndex: 2 }])).toBe('');
    expect(cb.label({ dataIndex: 9, datasetIndex: 0 })).toEqual([]);
  });

  it('un clic en un período lo emite', () => {
    const w = mount(EvaluationProgressChart, { props: { progress } });

    captured.options.onClick({}, [{ index: 3 }]);
    captured.options.onClick({}, []);

    expect(w.emitted('select')).toEqual([[3]]);
  });

  it('el plugin dibuja una línea por período con cambios y solo números sobre el gráfico', () => {
    mount(EvaluationProgressChart, { props: { progress } });

    const ctx = draw(100);
    captured.plugins[0]!.afterDatasetsDraw({ ctx, chartArea: null, scales: {} });

    expect(ctx.stroke).toHaveBeenCalledTimes(2);
    expect(ctx.texts.map((t) => t.text)).toEqual(['1–2', '3']);
    // Los rótulos van arriba del área del gráfico, sin tapar las líneas.
    expect(ctx.texts.every((t) => t.y < 24)).toBe(true);
  });

  it('en una pantalla angosta une los rótulos que se pisarían', () => {
    mount(EvaluationProgressChart, { props: { progress } });

    expect(draw(10).texts.map((t) => t.text)).toEqual(['1–3']);
  });

  it('cambia los colores de las marcas en tema oscuro', () => {
    const theme = useThemeStore();
    theme.theme = 'light';
    const w = mount(EvaluationProgressChart, { props: { progress } });
    const badge = () => w.find('[data-testid="progress-marks"] li span').attributes('style');

    expect(badge()).toContain('rgb(124, 58, 237)');
    expect(draw(100).fillStyle).toBe('#ffffff');

    theme.theme = 'dark';
    return w.vm.$nextTick().then(() => {
      expect(badge()).toContain('rgb(167, 139, 250)');
      expect(draw(100).fillStyle).toBe('#0f172a');
    });
  });

  it('describe el avance para lectores de pantalla', () => {
    const w = mount(EvaluationProgressChart, { props: { progress } });

    expect(w.find('[role="img"]').attributes('aria-label')).toContain(
      'hoy 40 % respondido y 30 % que cumple',
    );
  });
});

describe('marcas de cambios de estado', () => {
  const periods = progress.periods;

  it('ordena por fecha y hora, y numera sin saltos aunque haya eventos que no se marcan', () => {
    const marks = statusMarks(
      [
        ...sameDay,
        event('ARCHIVED', '2026-06-16T11:00:00'),
        event('APPROVED', '2027-01-01T10:00:00'),
      ],
      periods,
    );

    expect(marks.map((m) => `${m.number} ${m.label}`)).toEqual([
      '1 Enviada a auditoría',
      '2 En auditoría',
      '3 Aprobada',
    ]);
  });

  const marksAt = (...indexes: number[]) =>
    indexes.map((index, i) => ({
      number: i + 1,
      index,
      label: 'x',
      occurredAt: '2026-06-16T10:00:00',
      color: { light: '#000000', dark: '#ffffff' },
    }));
  const measure = (t: string) => t.length * 6;

  it.each([4, 12, 19, 40, 200])(
    'los rótulos no se pisan ni se salen, con períodos cada %i px',
    (step) => {
      const bounds = { left: 0, right: step * 9 + 20 };
      const marks = marksAt(0, 0, 1, 2, 3, 3, 3, 5, 8, 9, 9, 9);
      const badges = layoutBadges(marks, (i) => i * step, measure, bounds);

      expect(badges.flatMap((b) => b.marks.map((m) => m.number))).toEqual(
        marks.map((m) => m.number),
      );
      badges.forEach((b, n) => {
        expect(b.left).toBeGreaterThanOrEqual(bounds.left);
        expect(b.left + b.width).toBeLessThanOrEqual(bounds.right);
        const previous = badges[n - 1];
        if (previous) expect(b.left).toBeGreaterThanOrEqual(previous.left + previous.width);
      });
    },
  );

  it('en el borde derecho el rótulo queda dentro del gráfico', () => {
    const [badge] = layoutBadges(marksAt(3, 3, 3), (i) => i * 100, measure, {
      left: 0,
      right: 300,
    });

    expect(badge!.text).toBe('1–3');
    expect(badge!.left + badge!.width).toBe(300);
  });
});
