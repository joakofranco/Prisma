<template>
  <section
    v-if="visible"
    class="bg-white dark:bg-slate-800 rounded-xl border border-slate-200 dark:border-slate-700 p-5 space-y-4"
    aria-labelledby="function-maturity-title"
    data-testid="function-maturity"
  >
    <div>
      <h3 id="function-maturity-title" class="text-sm font-semibold text-slate-900 dark:text-white">
        Madurez por Función
      </h3>
      <p
        v-if="shown"
        class="text-xs text-slate-500 dark:text-slate-400 mt-1"
        data-testid="function-maturity-context"
      >
        {{ shown.organizationName }} · {{ shown.evaluationName }}
      </p>
    </div>

    <div v-if="view && view.organizations.length" class="grid grid-cols-1 sm:grid-cols-2 gap-3">
      <BaseSelect
        v-if="view.organizations.length > 1"
        :model-value="organizationId"
        label="Organización"
        :options="organizationOptions"
        data-testid="function-maturity-organization"
        @update:model-value="selectOrganization"
      />
      <BaseSelect
        :model-value="evaluationId"
        label="Evaluación"
        placeholder="Elegí una evaluación"
        :options="evaluationOptions"
        data-testid="function-maturity-evaluation"
        @update:model-value="selectEvaluation"
      />
    </div>

    <p v-if="loading" class="text-sm text-slate-500 dark:text-slate-400 py-16 text-center">
      Cargando la madurez por función…
    </p>
    <div v-else-if="error" class="space-y-3">
      <BaseAlert variant="danger">{{ error }}</BaseAlert>
      <BaseButton
        variant="secondary"
        data-testid="function-maturity-retry"
        @click="load(lastQuery)"
      >
        Reintentar
      </BaseButton>
    </div>
    <MaturityBarChart v-else-if="shown?.functions.length" :items="shown.functions" />
    <p v-else class="text-sm text-slate-500 dark:text-slate-400 py-16 text-center">
      La organización elegida no tiene evaluaciones con resultados.
    </p>
  </section>
</template>

<script setup lang="ts">
  import { computed, onMounted, ref } from 'vue';
  import { dashboardService } from '@/services/resources';
  import { formatDate, getErrorMessage, getStatusLabel } from '@/utils/helpers';
  import BaseAlert from '@/components/common/BaseAlert.vue';
  import BaseButton from '@/components/common/BaseButton.vue';
  import BaseSelect from '@/components/common/BaseSelect.vue';
  import MaturityBarChart from '@/components/charts/MaturityBarChart.vue';
  import type { MaturityByFunction } from '@/types';

  // La tarjeta pide sus propios datos: solo muestra lo que respondió el backend, que además limita
  // el alcance por organización. Sin evaluaciones con resultados no se dibuja nada.
  type Query = { organizationId?: string; evaluationId?: string };

  const view = ref<MaturityByFunction | null>(null);
  const loading = ref(false);
  const error = ref('');
  const organizationId = ref('');
  const evaluationId = ref('');
  const lastQuery = ref<Query>({});
  let requests = 0;

  const visible = computed(() => !!error.value || !!view.value?.organizations.length);
  /** Lo que se puede mostrar como vigente: nada mientras se carga otra selección o si falló. */
  const shown = computed(() =>
    !loading.value && !error.value && view.value?.evaluationId ? view.value : null,
  );

  const organizationOptions = computed(() =>
    (view.value?.organizations ?? []).map((o) => ({ value: o.id, label: o.name })),
  );

  const evaluationOptions = computed(() =>
    // Mientras llega la otra organización, las evaluaciones de la anterior no se ofrecen.
    view.value?.organizationId === organizationId.value
      ? view.value.evaluations.map((e) => ({
          value: e.id,
          label: `${e.name} — ${getStatusLabel(e.status)} (${formatDate(e.createdAt)})`,
        }))
      : [],
  );

  async function load(query: Query) {
    const request = ++requests;
    lastQuery.value = query;
    loading.value = true;
    error.value = '';
    try {
      const { data } = await dashboardService.getMaturityByFunction(query);
      // Una respuesta atrasada no pisa la selección más nueva.
      if (request !== requests) return;
      view.value = data;
      organizationId.value = data.organizationId ?? '';
      evaluationId.value = data.evaluationId ?? '';
    } catch (err) {
      if (request !== requests) return;
      error.value = getErrorMessage(err, 'No se pudo cargar la madurez por función');
    } finally {
      if (request === requests) loading.value = false;
    }
  }

  function selectOrganization(value: string | number) {
    organizationId.value = String(value);
    evaluationId.value = '';
    load({ organizationId: organizationId.value });
  }

  function selectEvaluation(value: string | number) {
    evaluationId.value = String(value);
    load({ evaluationId: evaluationId.value });
  }

  onMounted(() => load({}));
</script>
