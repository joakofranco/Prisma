import { defineStore } from 'pinia';
import { ref } from 'vue';
import type { DashboardStats } from '@/types';
import { dashboardService } from '@/services/resources';
import { getErrorMessage } from '@/utils/helpers';

export const useDashboardStore = defineStore('dashboard', () => {
  const stats = ref<DashboardStats | null>(null);
  const loading = ref(false);
  const error = ref('');

  async function fetchStats() {
    loading.value = true;
    error.value = '';
    try {
      const { data } = await dashboardService.getStats();
      stats.value = data;
    } catch (err) {
      console.error('Error fetching dashboard stats:', err);
      // Sin datos no se muestra ningún valor: ni inventados ni los de una consulta anterior.
      stats.value = null;
      error.value = getErrorMessage(err);
    } finally {
      loading.value = false;
    }
  }

  return { stats, loading, error, fetchStats };
});
