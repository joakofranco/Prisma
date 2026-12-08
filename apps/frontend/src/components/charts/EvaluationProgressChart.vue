<template>
  <div class="space-y-3">
    <div class="relative" style="height: 300px">
      <Line
        :data="chartData"
        :options="chartOptions"
        :plugins="[statusMarkers]"
        :aria-label="ariaLabel"
        :aria-describedby="markers.length ? marksId : undefined"
        role="img"
      />
    </div>
    <slot name="legend" />
    <section v-if="markers.length" :id="marksId" data-testid="progress-marks">
      <h4 class="text-xs font-semibold text-slate-700 dark:text-slate-300">Cambios de estado</h4>
      <p v-if="markers.length > 1" class="text-xs text-slate-500 dark:text-slate-400">
        Los números corresponden a las marcas del gráfico; un rango (por ejemplo, «1–3») agrupa
        marcas muy cercanas.
      </p>
      <ol class="mt-1.5 space-y-1">
        <li
          v-for="m in markers"
          :key="m.number"
          class="flex items-start gap-2 text-xs text-slate-700 dark:text-slate-200"
        >
          <span
            class="inline-flex h-[18px] min-w-[18px] shrink-0 items-center justify-center rounded-full px-1 text-[11px] font-bold text-white dark:text-slate-900"
            :style="{ backgroundColor: isDark ? m.color.dark : m.color.light }"
            >{{ m.number }}</span
          >
          <span class="flex flex-wrap gap-x-2 leading-[18px]">
            <span class="font-medium">{{ m.label }}</span>
            <time :datetime="m.occurredAt" class="text-slate-500 dark:text-slate-400">{{
              formatDateTime(m.occurredAt)
            }}</time>
          </span>
        </li>
      </ol>
    </section>
  </div>
</template>

<script setup lang="ts">
  import { computed, useId } from 'vue';
  import { Line } from 'vue-chartjs';
  import type { ActiveElement, Chart, ChartData, ChartEvent, TooltipItem } from 'chart.js';
  import { useThemeStore } from '@/stores/theme';
  import { formatDateTime } from '@/utils/helpers';
  import {
    answeredPercent,
    compliantPercent,
    formatMeasure,
    functionBreakdown,
    periodLabel,
    periodTitle,
  } from '@/utils/maturityTrend';
  import { layoutBadges, sharedColor, statusMarks } from '@/utils/statusMarkers';
  import type { EvaluationProgress } from '@/types';

  // RF-VIZ-07 (PRI-321): avance de una evaluación por día, semana o mes. Dos líneas separan el
  // TRABAJO (% respondido) del RESULTADO (% que cumple); las barras muestran la actividad del
  // período (respuestas guardadas y evidencias subidas), que se ve aunque «Cumple» no se mueva.
  // Una línea vertical numerada marca cada cambio de estado, con la referencia (nombre, fecha y hora)
  // en la lista de abajo. El primer período es el vacío de arranque.
  const props = defineProps<{ progress: EvaluationProgress }>();
  const emit = defineEmits<{ select: [periodIndex: number] }>();

  const themeStore = useThemeStore();
  const isDark = computed(() => themeStore.theme === 'dark');
  const marksId = useId();

  const periods = computed(() => props.progress.periods);
  const granularity = computed(() => props.progress.granularity);
  const labels = computed(() => periods.value.map((p) => periodLabel(p, granularity.value)));
  const activity = (i: number) => {
    const p = periods.value[i];
    return p ? p.responseActivity + p.evidenceActivity : 0;
  };

  const markers = computed(() => statusMarks(props.progress.statusEvents, periods.value));

  // Alto del rótulo numerado y espacio que se le reserva arriba del área del gráfico, para que no
  // tape las líneas (que pueden llegar al 100 %).
  const BADGE_HEIGHT = 18;
  const BADGE_SPACE = 24;

  // Plugin propio (sin dependencias nuevas): una línea por período con cambios de estado y, arriba,
  // los números de referencia.
  const statusMarkers = {
    id: 'prismaStatusMarkers',
    afterDatasetsDraw(chart: Chart) {
      const { ctx, chartArea, scales } = chart;
      const x = scales.x;
      if (!x || !chartArea) return;
      const tone = isDark.value ? 'dark' : 'light';
      const xOf = (index: number) => x.getPixelForValue(index);
      const top = chartArea.top - BADGE_SPACE + 2;
      ctx.save();
      ctx.lineWidth = 2;
      ctx.setLineDash([5, 4]);
      for (const index of new Set(markers.value.map((m) => m.index))) {
        ctx.strokeStyle = sharedColor(markers.value.filter((m) => m.index === index))[tone];
        ctx.beginPath();
        ctx.moveTo(xOf(index), top + BADGE_HEIGHT);
        ctx.lineTo(xOf(index), chartArea.bottom);
        ctx.stroke();
      }
      ctx.font = '700 11px Inter, system-ui, sans-serif';
      ctx.textAlign = 'center';
      ctx.textBaseline = 'middle';
      const measure = (text: string) => ctx.measureText(text).width;
      for (const badge of layoutBadges(markers.value, xOf, measure, chartArea)) {
        ctx.fillStyle = sharedColor(badge.marks)[tone];
        ctx.beginPath();
        ctx.roundRect(badge.left, top, badge.width, BADGE_HEIGHT, BADGE_HEIGHT / 2);
        ctx.fill();
        ctx.fillStyle = isDark.value ? '#0f172a' : '#ffffff';
        ctx.fillText(badge.text, badge.left + badge.width / 2, top + BADGE_HEIGHT / 2 + 1);
      }
      ctx.restore();
    },
  };

  const activityColor = computed(() => (isDark.value ? '#475569' : '#cbd5e1'));

  // Chart.js admite un dataset de barras dentro de un gráfico de líneas, pero el tipado de
  // vue-chartjs no: se declara como ChartData<'line'> (los controladores están registrados).
  const chartData = computed(
    () =>
      ({
        labels: labels.value,
        datasets: [
          {
            type: 'line' as const,
            label: '% respondido',
            data: periods.value.map(answeredPercent),
            borderColor: '#2563eb',
            backgroundColor: '#2563eb',
            pointRadius: 3,
            pointHoverRadius: 7,
            borderWidth: 3,
            tension: 0,
            yAxisID: 'y',
            order: 1,
          },
          {
            type: 'line' as const,
            label: '% que cumple',
            data: periods.value.map(compliantPercent),
            borderColor: '#16a34a',
            backgroundColor: '#16a34a',
            pointRadius: 3,
            pointHoverRadius: 7,
            borderWidth: 3,
            tension: 0,
            yAxisID: 'y',
            order: 2,
          },
          {
            type: 'bar' as const,
            label: 'Actividad',
            data: periods.value.map((_, i) => activity(i)),
            backgroundColor: activityColor.value,
            borderRadius: 3,
            maxBarThickness: 48,
            yAxisID: 'y1',
            order: 3,
          },
        ],
      }) as unknown as ChartData<'line'>,
  );

  const ariaLabel = computed(() => {
    const last = periods.value[periods.value.length - 1];
    const marks = markers.value.length;
    return (
      `Avance de ${props.progress.evaluationName}` +
      (last
        ? `: hoy ${formatMeasure(answeredPercent(last), 'compliance')} respondido y ` +
          `${formatMeasure(compliantPercent(last), 'compliance')} que cumple`
        : ', sin respuestas') +
      (marks
        ? `. ${marks} ${marks === 1 ? 'cambio de estado detallado' : 'cambios de estado detallados'}` +
          ' en la lista debajo del gráfico'
        : '')
    );
  });

  function tooltipLines(index: number): string[] {
    const p = periods.value[index];
    if (!p) return [];
    const lines = [
      `Respondidos: ${p.answeredControls} de ${p.totalControls} (${formatMeasure(answeredPercent(p), 'compliance')})`,
      `Cumplen: ${p.compliantControls} de ${p.totalControls} (${formatMeasure(compliantPercent(p), 'compliance')})`,
      `Actividad: ${p.responseActivity} ${p.responseActivity === 1 ? 'respuesta guardada' : 'respuestas guardadas'}` +
        (p.evidenceActivity
          ? ` y ${p.evidenceActivity} ${p.evidenceActivity === 1 ? 'evidencia' : 'evidencias'}`
          : ''),
    ];
    if (p.gained.length) lines.push(`▲ +${p.gained.length} pasaron a «Cumple»`);
    if (p.lost.length) lines.push(`▼ −${p.lost.length} pasaron a «No cumple»`);
    const byFunction = functionBreakdown(p);
    if (byFunction.length) {
      lines.push('Por función:');
      for (const f of byFunction)
        lines.push(`  ${f.name} ${f.delta > 0 ? '+' : '−'}${Math.abs(f.delta)}`);
    }
    return lines;
  }

  const chartOptions = computed(() => {
    const tickColor = isDark.value ? '#cbd5e1' : '#475569';
    const gridColor = isDark.value ? '#334155' : '#f1f5f9';
    return {
      responsive: true,
      maintainAspectRatio: false,
      layout: { padding: { top: markers.value.length ? BADGE_SPACE : 0 } },
      interaction: { mode: 'index' as const, intersect: false },
      scales: {
        y: {
          min: 0,
          max: 100,
          position: 'left' as const,
          ticks: { stepSize: 25, color: tickColor, callback: (v: string | number) => `${v} %` },
          grid: { color: gridColor },
        },
        y1: {
          min: 0,
          position: 'right' as const,
          title: { display: true, text: 'Actividad', color: tickColor },
          ticks: { color: tickColor, precision: 0 },
          grid: { display: false },
        },
        x: {
          ticks: { color: tickColor, maxRotation: 0, autoSkip: true },
          grid: { display: false },
        },
      },
      plugins: {
        legend: { display: false },
        tooltip: {
          callbacks: {
            title: (items: TooltipItem<'line'>[]) => {
              const p = items[0] ? periods.value[items[0].dataIndex] : undefined;
              return p ? periodTitle(p, granularity.value) : '';
            },
            // Un solo bloque de texto por período (no uno por serie).
            label: (item: TooltipItem<'line'>) =>
              item.datasetIndex === 0 ? tooltipLines(item.dataIndex) : '',
            footer: (items: TooltipItem<'line'>[]) => {
              const p = items[0] ? periods.value[items[0].dataIndex] : undefined;
              return p && (p.gained.length || p.lost.length)
                ? 'Clic para ver qué controles fueron'
                : '';
            },
          },
          filter: (item: TooltipItem<'line'>) => item.datasetIndex === 0,
        },
      },
      onClick: (_e: ChartEvent, elements: ActiveElement[]) => {
        const hit = elements[0];
        if (hit) emit('select', hit.index);
      },
    };
  });

  defineExpose({ tooltipLines, markers });
</script>
