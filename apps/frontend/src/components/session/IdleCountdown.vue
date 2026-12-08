<template>
  <!-- Sin aria-live: anunciar cada segundo taparía al lector de pantalla. El aviso final es un
       diálogo. -->
  <div
    v-if="session.phase === 'active' || session.phase === 'warning'"
    class="fixed bottom-3 right-3 z-40 rounded-full border px-3 py-1 text-xs shadow"
    :class="
      urgent
        ? 'border-amber-600 bg-amber-400 font-semibold text-amber-950'
        : 'border-slate-200 bg-white text-slate-600 dark:border-slate-600 dark:bg-slate-800 dark:text-slate-300'
    "
    role="timer"
    :data-urgent="urgent"
    data-testid="idle-countdown"
    title="La actividad en pantalla reinicia el contador"
  >
    {{ urgent ? 'Sin actividad, la sesión se cierra en' : 'Cierre por inactividad en' }}
    <span class="tabular-nums">{{ formatCountdown(session.remainingMs) }}</span>
  </div>
</template>

<script setup lang="ts">
  import { computed } from 'vue';
  import { useSessionStore } from '@/stores/session';
  import { IDLE_HIGHLIGHT_MS, formatCountdown } from '@/utils/sessionPolicy';

  const session = useSessionStore();
  const urgent = computed(() => session.remainingMs <= IDLE_HIGHLIGHT_MS);
</script>
