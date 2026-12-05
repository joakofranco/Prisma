<template>
  <div
    class="bg-white dark:bg-slate-800 rounded-xl border border-slate-200 dark:border-slate-700 p-6 w-full"
  >
    <h2 class="text-lg font-semibold text-slate-900 dark:text-white">Cierre por inactividad</h2>
    <p class="text-sm text-slate-500 dark:text-slate-400 mt-1">
      La sesión se cierra cuando pasa este tiempo sin actividad en pantalla. Antes se avisa, con la
      opción de seguir conectado.
    </p>

    <div v-if="loading" class="py-10 text-center text-sm text-slate-500 dark:text-slate-400">
      Cargando...
    </div>
    <BaseAlert v-else-if="loadError" variant="danger" class="mt-5">{{ loadError }}</BaseAlert>

    <form v-else class="space-y-5 mt-5" novalidate @submit.prevent="handleSubmit">
      <BaseAlert v-if="saveError" variant="danger" data-testid="session-save-error">
        {{ saveError }}
      </BaseAlert>

      <div class="grid grid-cols-1 sm:grid-cols-2 gap-4">
        <BaseInput
          id="session-idle-minutes"
          :model-value="form.idleTimeoutMinutes"
          label="Inactividad (minutos)"
          type="number"
          :min="String(MIN_IDLE_MINUTES)"
          :error="errors.idleTimeoutMinutes"
          data-testid="session-idle-minutes"
          required
          @update:model-value="form.idleTimeoutMinutes = $event"
        />
        <BaseInput
          id="session-warning-seconds"
          :model-value="form.warningSeconds"
          label="Aviso previo (segundos)"
          type="number"
          :min="String(MIN_WARNING_SECONDS)"
          :error="errors.warningSeconds"
          data-testid="session-warning-seconds"
          required
          @update:model-value="form.warningSeconds = $event"
        />
      </div>

      <BaseAlert v-if="exceedsKeycloak" variant="warning" data-testid="session-keycloak-warning">
        Más de {{ ssoIdleMinutes }} minutos solo se cumple mientras PRISMA siga abierto y el equipo
        encendido: con la página cerrada o el equipo suspendido, Keycloak termina la sesión a los
        {{ ssoIdleMinutes }} minutos sin renovarla (<code>ssoSessionIdleTimeout</code>).
      </BaseAlert>

      <ul class="text-xs text-slate-500 dark:text-slate-400 space-y-1">
        <li>
          Inactividad: entre {{ MIN_IDLE_MINUTES }} y {{ MAX_IDLE_MINUTES }} minutos. Aviso: entre
          {{ MIN_WARNING_SECONDS }} y {{ MAX_WARNING_SECONDS }} segundos, menor que la inactividad.
        </li>
        <li>A cada usuario le llega al recargar la página o volver a ingresar.</li>
        <li>
          La duración máxima de la sesión ({{ ssoMaxHours }} horas) se configura en Keycloak y la
          actividad no la extiende.
        </li>
      </ul>

      <div class="flex justify-end gap-2 pt-2">
        <BaseButton type="button" variant="secondary" :disabled="!isDirty" @click="discard">
          Cancelar
        </BaseButton>
        <BaseButton
          type="submit"
          variant="primary"
          :loading="saving"
          :disabled="!isValid || !isDirty"
        >
          Guardar
        </BaseButton>
      </div>
    </form>
  </div>
</template>

<script setup lang="ts">
  import { computed, onMounted, reactive, ref } from 'vue';
  import { sessionSettingsService } from '@/services/resources';
  import { useNotificationStore } from '@/stores/notification';
  import { useSessionStore } from '@/stores/session';
  import { getErrorMessage } from '@/utils/helpers';
  import {
    DEFAULT_SESSION_SETTINGS,
    KEYCLOAK_SSO_IDLE_SECONDS,
    KEYCLOAK_SSO_MAX_SECONDS,
    MAX_IDLE_MINUTES,
    MAX_WARNING_SECONDS,
    MIN_IDLE_MINUTES,
    MIN_WARNING_SECONDS,
    validateSessionSettings,
  } from '@/utils/sessionPolicy';
  import BaseInput from '@/components/common/BaseInput.vue';
  import BaseButton from '@/components/common/BaseButton.vue';
  import BaseAlert from '@/components/common/BaseAlert.vue';
  import type { SessionSettings } from '@/types';

  const ssoIdleMinutes = KEYCLOAK_SSO_IDLE_SECONDS / 60;
  const ssoMaxHours = KEYCLOAK_SSO_MAX_SECONDS / 3600;

  const notification = useNotificationStore();
  const session = useSessionStore();

  const loading = ref(true);
  const loadError = ref('');
  const saving = ref(false);
  const saveError = ref('');
  const saved = ref<SessionSettings>({ ...DEFAULT_SESSION_SETTINGS });
  // Los inputs emiten texto: se guarda tal cual y se convierte a número para validar.
  const form = reactive<Record<keyof SessionSettings, string | number>>({
    ...DEFAULT_SESSION_SETTINGS,
  });

  const toNumber = (value: string | number) => Number(value === '' ? NaN : value);
  const values = computed<SessionSettings>(() => ({
    idleTimeoutMinutes: toNumber(form.idleTimeoutMinutes),
    warningSeconds: toNumber(form.warningSeconds),
  }));
  const errors = computed(() => validateSessionSettings(values.value));
  const isValid = computed(() => Object.keys(errors.value).length === 0);
  const isDirty = computed(
    () =>
      values.value.idleTimeoutMinutes !== saved.value.idleTimeoutMinutes ||
      values.value.warningSeconds !== saved.value.warningSeconds,
  );
  const exceedsKeycloak = computed(() => values.value.idleTimeoutMinutes > ssoIdleMinutes);

  function apply(data: SessionSettings) {
    saved.value = { ...data };
    Object.assign(form, data);
  }

  function discard() {
    apply(saved.value);
    saveError.value = '';
  }

  onMounted(async () => {
    try {
      const { data } = await sessionSettingsService.get();
      apply(data);
    } catch (err) {
      // Sin los valores vigentes no se muestra el formulario: guardar pisaría con los iniciales.
      loadError.value = getErrorMessage(err, 'No se pudo cargar la configuración de sesión');
    } finally {
      loading.value = false;
    }
  });

  async function handleSubmit() {
    if (!isValid.value || !isDirty.value) return;
    saving.value = true;
    saveError.value = '';
    try {
      const { data } = await sessionSettingsService.update({ ...values.value });
      apply(data);
      session.applySettings(data);
      notification.success('Configuración de sesión guardada');
    } catch (err) {
      saveError.value = getErrorMessage(err, 'No se pudo guardar la configuración de sesión');
    } finally {
      saving.value = false;
    }
  }
</script>
