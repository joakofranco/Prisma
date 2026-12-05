<template>
  <main
    class="min-h-screen bg-slate-50 px-4 py-8 dark:bg-slate-900"
    data-testid="agreement-gate"
    aria-live="polite"
  >
    <div class="mx-auto max-w-3xl">
      <div class="mb-4 flex flex-wrap items-center justify-between gap-3">
        <p class="text-sm font-semibold text-slate-700 dark:text-slate-300">{{ APP_NAME }}</p>
        <BaseButton variant="secondary" data-testid="agreement-logout" @click="authStore.logout()">
          Cerrar sesión
        </BaseButton>
      </div>

      <template v-if="agreement.state === 'pending' && agreement.document">
        <p class="mb-4 text-sm text-slate-700 dark:text-slate-300">
          Para seguir usando la plataforma tenés que leer y aceptar este documento.
        </p>
        <AgreementText :document="agreement.document" />

        <form
          class="mt-6 space-y-4 rounded-xl border border-slate-200 bg-white p-5 dark:border-slate-700 dark:bg-slate-800"
          @submit.prevent="submit"
        >
          <BaseCheckbox
            id="agreement-checkbox"
            v-model="read"
            data-testid="agreement-checkbox"
            label="Leí los términos de uso y la política de privacidad, y los acepto"
          />
          <p
            v-if="agreement.acceptError"
            class="text-sm text-red-700 dark:text-red-300"
            role="alert"
            data-testid="agreement-error"
          >
            {{ agreement.acceptError }}
          </p>
          <BaseButton
            type="submit"
            :disabled="!read"
            :loading="agreement.accepting"
            data-testid="agreement-accept"
          >
            Aceptar y continuar
          </BaseButton>
        </form>
      </template>

      <div
        v-else-if="agreement.state === 'error'"
        class="rounded-xl border border-red-200 bg-white p-5 dark:border-red-800 dark:bg-slate-800"
        data-testid="agreement-unavailable"
      >
        <p class="mb-4 text-sm text-slate-700 dark:text-slate-300" role="alert">
          No se pudo comprobar la aceptación de los términos. Revisá la conexión y probá de nuevo.
        </p>
        <BaseButton data-testid="agreement-retry" @click="agreement.check()">Reintentar</BaseButton>
      </div>

      <p v-else class="text-sm text-slate-700 dark:text-slate-300">Cargando…</p>
    </div>
  </main>
</template>

<script setup lang="ts">
  import { ref, watch } from 'vue';
  import AgreementText from '@/components/agreement/AgreementText.vue';
  import BaseButton from '@/components/common/BaseButton.vue';
  import BaseCheckbox from '@/components/common/BaseCheckbox.vue';
  import { useAgreementStore } from '@/stores/agreement';
  import { useAuthStore } from '@/stores/auth';
  import { APP_NAME } from '@/utils/constants';

  const agreement = useAgreementStore();
  const authStore = useAuthStore();
  const read = ref(false);

  // La casilla vale para el texto que estaba en pantalla: si cambia, hay que volver a marcarla.
  watch(
    () => agreement.document?.version,
    () => (read.value = false),
  );

  function submit() {
    if (read.value) void agreement.accept();
  }
</script>
