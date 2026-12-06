<template>
  <p
    v-if="document.preliminary"
    class="mb-4 rounded-lg border border-amber-300 bg-amber-50 px-4 py-3 text-sm font-semibold text-amber-900 dark:border-amber-700 dark:bg-amber-950 dark:text-amber-200"
    role="status"
    data-testid="agreement-preliminary"
  >
    Texto preliminar, en validación
  </p>
  <article
    class="rounded-xl border border-slate-200 bg-white p-5 dark:border-slate-700 dark:bg-slate-800 sm:p-8"
    data-testid="agreement-text"
  >
    <MarkdownContent :source="document.content" />
  </article>
  <p class="mt-2 text-xs text-slate-600 dark:text-slate-400">Versión {{ document.version }}</p>
</template>

<script setup lang="ts">
  import MarkdownContent from './MarkdownContent';
  import type { AgreementDocument } from '@/services/agreement';

  defineProps<{ document: AgreementDocument }>();
</script>
