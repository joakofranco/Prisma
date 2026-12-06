<template>
  <Teleport to="body">
    <div
      v-if="notice || session.renewalFailed || session.nearMaxSession"
      class="fixed inset-x-0 top-16 z-[90] mx-auto flex w-full max-w-2xl flex-col gap-2 px-4"
    >
      <div
        v-if="notice"
        class="flex items-start gap-3 rounded-lg border border-blue-200 bg-blue-50 px-4 py-3 text-sm text-blue-800 shadow-lg dark:border-blue-800 dark:bg-blue-950 dark:text-blue-200"
        role="alert"
        data-testid="session-notice"
      >
        <p class="flex-1">{{ noticeText }}</p>
        <button type="button" class="font-semibold underline" @click="notice = null">
          Entendido
        </button>
      </div>
      <div
        v-if="session.renewalFailed"
        class="rounded-lg border border-amber-200 bg-amber-50 px-4 py-3 text-sm text-amber-800 shadow-lg dark:border-amber-800 dark:bg-amber-950 dark:text-amber-200"
        role="alert"
        data-testid="session-renewal-failed"
      >
        No se pudo renovar tu sesión. Los cambios sin confirmar de una evaluación quedan guardados
        en este navegador. Revisá la conexión: si la sesión termina, se recuperan al volver a
        ingresar.
      </div>
      <div
        v-if="session.nearMaxSession"
        class="flex flex-wrap items-center gap-3 rounded-lg border border-amber-300 bg-amber-50 px-4 py-3 text-sm text-amber-900 shadow-lg dark:border-amber-700 dark:bg-amber-950 dark:text-amber-200"
        role="alert"
        data-testid="session-max-warning"
      >
        <p class="flex-1">
          Tu sesión termina a las {{ maxEndTime }} (quedan
          {{ formatCountdown(session.maxRemainingMs ?? 0) }}). Es la duración máxima desde el
          ingreso y la actividad no la extiende. Volvé a ingresar antes para no cortar el trabajo.
        </p>
        <button
          type="button"
          class="font-semibold underline"
          data-testid="session-sign-in-again"
          @click="session.signInAgain()"
        >
          Volver a ingresar
        </button>
      </div>
    </div>

    <div
      v-if="session.phase === 'closing'"
      class="fixed inset-0 z-[110] flex items-center justify-center bg-slate-900 p-6"
      role="alertdialog"
      aria-modal="true"
      aria-label="Cierre de sesión por inactividad"
      data-testid="session-closing"
    >
      <p class="max-w-md text-center text-sm text-white">
        Se está cerrando tu sesión por inactividad.
        <span v-if="session.waitingConnection" class="mt-2 block">
          Sin conexión: se termina de cerrar cuando vuelva. Los cambios sin confirmar quedan en este
          navegador.
        </span>
      </p>
    </div>
  </Teleport>

  <!-- Con v-if se monta recién al avisar, y así queda por encima de cualquier otro diálogo. -->
  <BaseModal
    v-if="session.phase === 'warning'"
    :model-value="true"
    title="Tu sesión está por cerrarse"
    size="sm"
    persistent
  >
    <!-- Se anuncia solo la frase fija: la cuenta cambia cada segundo. -->
    <p class="text-sm" role="alert">No hubo actividad en la pantalla.</p>
    <p class="mt-1 text-sm" data-testid="session-warning">
      La sesión se cierra en <strong>{{ formatCountdown(session.remainingMs) }}</strong
      >.
    </p>
    <template #footer>
      <BaseButton ref="stayButton" data-testid="stay-connected" @click="session.stayConnected()">
        Seguir conectado
      </BaseButton>
    </template>
  </BaseModal>
</template>

<script setup lang="ts">
  import { computed, onUnmounted, ref, watch } from 'vue';
  import BaseButton from '@/components/common/BaseButton.vue';
  import BaseModal from '@/components/common/BaseModal.vue';
  import { useAuthStore } from '@/stores/auth';
  import { useSessionStore } from '@/stores/session';
  import { formatCountdown } from '@/utils/sessionPolicy';
  import type { SessionNotice } from '@/utils/sessionState';

  const authStore = useAuthStore();
  const session = useSessionStore();
  const notice = ref<SessionNotice | null>(null);
  const stayButton = ref<InstanceType<typeof BaseButton>>();

  // El diálogo aparece solo: el foco va al botón para poder responderlo con el teclado.
  watch(stayButton, (button) => (button?.$el as HTMLElement | undefined)?.focus(), {
    flush: 'post',
  });

  // Al cerrar la sesión no se detiene nada: la pantalla de cierre se mantiene hasta que el navegador
  // sale de la página.
  watch(
    () => authStore.isAuthenticated,
    (authenticated) => {
      if (!authenticated) return;
      notice.value = session.takeNotice();
      void session.start();
    },
    { immediate: true },
  );
  onUnmounted(() => session.stop());

  const noticeText = computed(() => {
    const recover =
      'Si quedaron cambios sin confirmar en una evaluación, se conservan en este navegador y se' +
      ' recuperan al volver a abrirla.';
    if (notice.value?.reason === 'idle') {
      return `Tu sesión anterior se cerró tras ${notice.value.idleMinutes} minutos sin actividad. ${recover}`;
    }
    if (notice.value?.reason === 'max') {
      return `Tu sesión anterior llegó a su duración máxima. ${recover}`;
    }
    return `Tu sesión anterior terminó porque no se pudo renovar. ${recover}`;
  });

  const maxEndTime = computed(() =>
    new Date(session.maxEndsAt ?? 0).toLocaleTimeString('es-UY', {
      hour: '2-digit',
      minute: '2-digit',
      hour12: false,
    }),
  );
</script>
