<template>
  <main class="min-h-screen bg-slate-50 px-4 py-8 dark:bg-slate-900">
    <div class="mx-auto max-w-3xl">
      <p class="mb-4 text-sm">
        <a href="/" class="text-blue-700 underline dark:text-blue-300">Ir a {{ APP_NAME }}</a>
      </p>
      <AgreementText v-if="document" :document="document" />
      <p v-else-if="failed" class="text-sm text-slate-700 dark:text-slate-300" role="alert">
        No se pudo cargar el texto. Recargá la página para intentarlo de nuevo.
      </p>
      <p v-else class="text-sm text-slate-700 dark:text-slate-300">Cargando…</p>
    </div>
  </main>
</template>

<script setup lang="ts">
  import { onMounted, ref } from 'vue';
  import AgreementText from '@/components/agreement/AgreementText.vue';
  import { agreementService } from '@/services/agreement';
  import type { AgreementDocument } from '@/services/agreement';
  import { APP_NAME } from '@/utils/constants';

  const document = ref<AgreementDocument | null>(null);
  const failed = ref(false);

  onMounted(async () => {
    try {
      document.value = (await agreementService.document()).data;
    } catch (err) {
      console.error('Error loading the agreement:', err);
      failed.value = true;
    }
  });
</script>
