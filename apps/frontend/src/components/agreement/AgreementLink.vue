<template>
  <!-- En otra pestaña: leer el texto no hace perder lo que se esté completando. -->
  <p class="text-center text-xs">
    <a
      :href="AGREEMENT_PATH"
      target="_blank"
      rel="noopener"
      class="text-slate-600 underline hover:text-slate-900 dark:text-slate-400 dark:hover:text-white"
      data-testid="agreement-link"
    >
      {{ AGREEMENT_LINK_LABEL }}
    </a>
  </p>
</template>

<script setup lang="ts">
  import { AGREEMENT_LINK_LABEL, AGREEMENT_PATH } from '@/utils/agreement';
</script>
