<template>
  <div class="relative" style="height: 260px">
    <Bar :data="chartData" :options="chartOptions" :aria-label="ariaLabel" />
  </div>
</template>

<script setup lang="ts">
  import { computed } from 'vue';
  import { Bar } from 'vue-chartjs';
  import type { TooltipItem } from 'chart.js';
  import { useThemeStore } from '@/stores/theme';
  import { getMaturityColor } from '@/utils/helpers';

  const props = defineProps<{
    items: { name: string; level: number }[];
  }>();

  // Ver el comentario en StatusDoughnutChart.vue: Chart.js dibuja en <canvas>, no sigue el CSS de
  // Tailwind -- sin esto los números del eje quedaban con el gris oscuro por defecto de Chart.js,
  // ilegibles sobre la tarjeta oscura del modo oscuro.
  const themeStore = useThemeStore();

  const formatLevel = (level: number) =>
    level.toLocaleString('es-UY', { minimumFractionDigits: 1, maximumFractionDigits: 1 });

  // El valor va en la etiqueta de cada barra: una barra en 0 no se ve.
  const chartData = computed(() => ({
    labels: props.items.map((i) => `${i.name} · ${formatLevel(i.level)}`),
    datasets: [
      {
        label: 'Nivel de madurez',
        data: props.items.map((i) => i.level),
        // La paleta es por nivel entero: se usa el más cercano.
        backgroundColor: props.items.map((i) => getMaturityColor(Math.round(i.level))),
        borderRadius: 4,
        maxBarThickness: 28,
      },
    ],
  }));

  const ariaLabel = computed(
    () =>
      `Madurez por función (nivel 0 a 4). ${props.items
        .map((i) => `${i.name} ${formatLevel(i.level)}`)
        .join(', ')}`,
  );

  const chartOptions = computed(() => {
    const isDark = themeStore.theme === 'dark';
    const tickColor = isDark ? '#cbd5e1' : '#475569'; // slate-300 / slate-600
    return {
      indexAxis: 'y' as const,
      responsive: true,
      maintainAspectRatio: false,
      scales: {
        x: {
          min: 0,
          max: 4,
          ticks: { stepSize: 1, color: tickColor },
          grid: { color: isDark ? '#334155' : '#f1f5f9' }, // slate-700 / slate-100
        },
        y: { ticks: { color: tickColor }, grid: { display: false } },
      },
      plugins: {
        legend: { display: false },
        tooltip: {
          callbacks: {
            label: (ctx: TooltipItem<'bar'>) => `Nivel ${formatLevel(ctx.parsed.x ?? 0)} de 4`,
          },
        },
      },
    };
  });
</script>
