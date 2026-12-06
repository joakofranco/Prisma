<template>
  <div class="space-y-6">
    <div class="flex items-center justify-between">
      <div>
        <h1 class="text-2xl font-bold text-slate-900 dark:text-white">Panel</h1>
        <p class="text-sm text-slate-500 dark:text-slate-400 mt-1">
          Resumen general de la plataforma PRISMA
        </p>
      </div>
      <BaseButton
        v-if="canCreateEvaluation"
        variant="primary"
        data-testid="new-evaluation"
        @click="router.push('/evaluations/new')"
      >
        <PlusIcon class="w-4 h-4" />
        Nueva Evaluación
      </BaseButton>
    </div>

    <div v-if="dashboardStore.error" class="space-y-3" data-testid="dashboard-stats-error">
      <BaseAlert variant="danger" title="No se pudieron cargar las estadísticas del panel">
        {{ dashboardStore.error }}
      </BaseAlert>
      <BaseButton variant="secondary" data-testid="dashboard-stats-retry" @click="loadStats">
        Reintentar
      </BaseButton>
    </div>

    <div class="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-4">
      <StatsCard
        title="Total Evaluaciones"
        :value="stats?.totalEvaluations ?? NO_DATA"
        :icon="ClipboardDocumentCheckIcon"
        icon-bg-class="bg-blue-50 dark:bg-blue-950"
        icon-color-class="text-blue-600 dark:text-blue-400"
      />
      <StatsCard
        title="Organizaciones Activas"
        :value="stats?.activeOrganizations ?? NO_DATA"
        :icon="BuildingOffice2Icon"
        icon-bg-class="bg-emerald-50 dark:bg-emerald-950"
        icon-color-class="text-emerald-700 dark:text-emerald-400"
      />
      <StatsCard
        title="Nivel de Madurez Promedio"
        :value="stats?.avgMaturityLevel?.toFixed(1) ?? NO_DATA"
        :icon="ChartBarIcon"
        icon-bg-class="bg-amber-50 dark:bg-amber-950"
        icon-color-class="text-amber-700 dark:text-amber-400"
        subtitle="Escala 0 a 4"
      />
      <StatsCard
        title="Mejoras Pendientes"
        :value="stats?.pendingImprovements ?? NO_DATA"
        :icon="ArrowTrendingUpIcon"
        icon-bg-class="bg-red-50 dark:bg-red-950"
        icon-color-class="text-red-600 dark:text-red-400"
      />
    </div>

    <!-- RF-VIZ-07 (PRI-321): actores del RF = Responsable de Organización y Administrador. -->
    <MaturityTrendPanel v-if="showTrend" :is-platform-admin="authStore.isAdmin" />

    <div class="grid grid-cols-1 lg:grid-cols-2 gap-6">
      <!-- Si no hay madurez que mostrar, la otra tarjeta queda sola y ocupa todo el ancho. -->
      <div
        class="bg-white dark:bg-slate-800 rounded-xl border border-slate-200 dark:border-slate-700 p-5 lg:only:col-span-2"
      >
        <h3 class="text-sm font-semibold text-slate-900 dark:text-white mb-4">
          Evaluaciones por Estado
        </h3>
        <p v-if="!stats" class="text-sm text-slate-500 text-center py-16 dark:text-slate-400">
          {{ NO_DATA }}
        </p>
        <StatusDoughnutChart v-else-if="totalByStatus > 0" :data="stats.evaluationsByStatus" />
        <p v-else class="text-sm text-slate-500 text-center py-16 dark:text-slate-400">
          No hay evaluaciones aún
        </p>
      </div>

      <MaturityByFunctionCard />
    </div>

    <div
      class="bg-white dark:bg-slate-800 rounded-xl border border-slate-200 dark:border-slate-700 p-5"
    >
      <div class="flex items-center justify-between mb-4">
        <h3 class="text-sm font-semibold text-slate-900 dark:text-white">Últimas Evaluaciones</h3>
        <router-link
          to="/evaluations"
          class="text-sm text-blue-600 hover:text-blue-700 font-medium dark:text-blue-400 dark:hover:text-blue-300"
        >
          Ver todas →
        </router-link>
      </div>
      <div v-if="evaluationsError" class="space-y-3" data-testid="dashboard-evaluations-error">
        <BaseAlert variant="danger" title="No se pudieron cargar las últimas evaluaciones">
          {{ evaluationsError }}
        </BaseAlert>
        <BaseButton
          variant="secondary"
          data-testid="dashboard-evaluations-retry"
          @click="loadEvaluations"
        >
          Reintentar
        </BaseButton>
      </div>
      <DataTable v-else :columns="evaluationColumns" :data="recentEvaluations" :loading="loading">
        <template #cell-status="{ value }">
          <span
            class="inline-flex items-center px-2.5 py-0.5 rounded-full text-xs font-medium badge-themed"
            :style="getStatusBadgeStyle(value as string)"
          >
            {{ getStatusLabel(value as string) }}
          </span>
        </template>
        <template #cell-createdAt="{ value }">
          {{ formatDate(value as string) }}
        </template>
      </DataTable>
    </div>
  </div>
</template>

<script setup lang="ts">
  import { onMounted, computed, ref } from 'vue';
  import { useRouter } from 'vue-router';
  import { useDashboardStore } from '@/stores/dashboard';
  import { useEvaluationsStore } from '@/stores/evaluations';
  import {
    getStatusLabel,
    getStatusBadgeStyle,
    getErrorMessage,
    formatDate,
  } from '@/utils/helpers';
  import StatsCard from '@/components/common/StatsCard.vue';
  import DataTable from '@/components/common/DataTable.vue';
  import BaseButton from '@/components/common/BaseButton.vue';
  import BaseAlert from '@/components/common/BaseAlert.vue';
  import StatusDoughnutChart from '@/components/charts/StatusDoughnutChart.vue';
  import MaturityByFunctionCard from '@/components/dashboard/MaturityByFunctionCard.vue';
  import MaturityTrendPanel from '@/components/dashboard/MaturityTrendPanel.vue';
  import { useAuthStore } from '@/stores/auth';
  import { EVALUATION_CREATOR_ROLES } from '@/utils/permissions';
  import {
    PlusIcon,
    ClipboardDocumentCheckIcon,
    BuildingOffice2Icon,
    ChartBarIcon,
    ArrowTrendingUpIcon,
  } from '@heroicons/vue/24/outline';

  /** Lo que se muestra en lugar de un valor que no se tiene. */
  const NO_DATA = '—';

  const router = useRouter();
  const dashboardStore = useDashboardStore();
  const evaluationsStore = useEvaluationsStore();
  const authStore = useAuthStore();
  const canCreateEvaluation = computed(() => authStore.hasAnyRole(...EVALUATION_CREATOR_ROLES));
  const showTrend = computed(() => authStore.isAdmin || authStore.hasRole('ORG_RESPONSIBLE'));

  const loading = computed(() => dashboardStore.loading || evaluationsStore.loading);
  const stats = computed(() => dashboardStore.stats);
  const recentEvaluations = computed(() => evaluationsStore.evaluations.slice(0, 5));
  const totalByStatus = computed(() =>
    Object.values(stats.value?.evaluationsByStatus || {}).reduce(
      (sum, count) => sum + (count || 0),
      0,
    ),
  );

  const evaluationColumns = [
    { key: 'name', label: 'Nombre' },
    { key: 'organizationName', label: 'Organización' },
    { key: 'status', label: 'Estado' },
    { key: 'createdAt', label: 'Fecha' },
  ];

  const evaluationsError = ref('');

  function loadStats() {
    return dashboardStore.fetchStats();
  }

  async function loadEvaluations() {
    evaluationsError.value = '';
    try {
      await evaluationsStore.fetchEvaluations(1, 5);
    } catch (err) {
      evaluationsError.value = getErrorMessage(err);
    }
  }

  onMounted(() => Promise.all([loadStats(), loadEvaluations()]));
</script>
