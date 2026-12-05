<template>
  <EnvironmentBanner />
  <NotificationToast />
  <SessionMonitor />
  <!-- RNF-PRV-03: sin aceptar los términos vigentes, esta pantalla reemplaza a la aplicación. -->
  <AgreementGate v-if="showAgreementGate" />
  <!-- Las vistas no se montan hasta que haya aceptación; si se pide de nuevo más tarde, solo se
       ocultan para no perder lo que se estaba completando. -->
  <div v-if="mountViews" v-show="!showAgreementGate">
    <AppLayout v-if="!isBlankLayout">
      <router-view />
    </AppLayout>
    <template v-else>
      <router-view />
      <AgreementLink v-if="!route.meta.public" class="pb-4" />
    </template>
  </div>
</template>

<script setup lang="ts">
  import { computed, onMounted, watch } from 'vue';
  import { useRoute } from 'vue-router';
  import AgreementLink from '@/components/agreement/AgreementLink.vue';
  import NotificationToast from '@/components/common/NotificationToast.vue';
  import AppLayout from '@/components/layout/AppLayout.vue';
  import EnvironmentBanner from '@/components/layout/EnvironmentBanner.vue';
  import SessionMonitor from '@/components/session/SessionMonitor.vue';
  import { useAgreementStore } from '@/stores/agreement';
  import { useAppInfoStore } from '@/stores/appInfo';
  import { useAuthStore } from '@/stores/auth';
  import { isAgreementPath } from '@/utils/agreement';
  import AgreementGate from '@/views/agreement/AgreementGate.vue';

  const route = useRoute();
  const appInfo = useAppInfoStore();
  const authStore = useAuthStore();
  const agreement = useAgreementStore();

  // Versión y entorno de la API: al arrancar (es público, lo necesita el login) y otra vez al
  // iniciar sesión, para sumar el commit.
  onMounted(() => appInfo.fetch());
  watch(
    () => authStore.isAuthenticated,
    (authenticated) => {
      if (authenticated) appInfo.fetch();
    },
  );

  const isBlankLayout = computed(() => route.meta.layout === 'blank');

  // La página pública del texto no pide aceptación.
  const isPublicPage = computed(
    () => route.meta.public === true || isAgreementPath(window.location.pathname),
  );
  watch(
    () => authStore.isAuthenticated,
    (authenticated) => {
      if (authenticated && !isPublicPage.value) void agreement.check();
    },
    { immediate: true },
  );

  // Una vez empezada la comprobación el requisito se mantiene, también mientras se cierra la sesión:
  // así las vistas no llegan a montarse durante la salida.
  const needsAgreement = computed(
    () => !isPublicPage.value && (authStore.isAuthenticated || agreement.state !== 'unknown'),
  );
  const showAgreementGate = computed(() => needsAgreement.value && agreement.state !== 'accepted');
  const mountViews = computed(() => !needsAgreement.value || agreement.wasAccepted);
</script>
