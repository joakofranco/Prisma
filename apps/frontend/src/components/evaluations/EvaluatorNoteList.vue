<template>
  <div class="min-w-0">
    <h4 v-if="title" class="break-words text-sm font-semibold text-slate-800 dark:text-slate-100">
      {{ title }}
    </h4>
    <p v-if="description" class="mt-0.5 break-words text-xs text-slate-500 dark:text-slate-400">
      {{ description }}
    </p>
    <ul class="mt-2 space-y-2">
      <li
        v-for="n in notes"
        :key="n.id"
        class="rounded-lg border border-slate-200 px-3 py-2 dark:border-slate-700"
        data-testid="evaluator-note"
      >
        <p class="text-xs text-slate-500 dark:text-slate-400">
          <span
            class="mr-1 rounded bg-blue-100 px-1.5 py-0.5 text-[11px] font-medium text-blue-800 dark:bg-blue-950 dark:text-blue-300"
            >Evaluador</span
          >
          <strong>{{ n.authorName || 'Autor no identificado' }}</strong>
          <span v-if="n.writtenAt"> · {{ formatDateTime(n.writtenAt) }}</span>
        </p>
        <p class="mt-1 whitespace-pre-line break-words text-sm text-slate-700 dark:text-slate-200">
          {{ n.text }}
        </p>
      </li>
    </ul>
  </div>
</template>

<script setup lang="ts">
  import type { EvaluatorNote } from '@/composables/useEvaluatorNotes';
  import { formatDateTime } from '@/utils/helpers';

  defineProps<{
    notes: EvaluatorNote[];
    /** Sin encabezado cuando lo pone quien la contiene. */
    title?: string;
    description?: string;
  }>();
</script>
