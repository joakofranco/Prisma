<template>
  <section
    class="bg-white dark:bg-slate-800 rounded-xl border border-slate-200 dark:border-slate-700 p-6"
    aria-labelledby="control-evidence-title"
    data-testid="control-evidence"
  >
    <h3
      id="control-evidence-title"
      class="text-sm font-semibold text-slate-800 dark:text-slate-100"
    >
      Evidencia del control {{ controlCode }}
    </h3>

    <p v-if="loadFailed" class="mt-2 text-sm text-red-700 dark:text-red-400" role="alert">
      No se pudieron cargar las evidencias.
      <button type="button" class="font-semibold underline" @click="load">Reintentar</button>
    </p>
    <p v-else-if="loading" class="mt-2 text-sm text-slate-500 dark:text-slate-400">Cargando…</p>
    <ul v-else-if="linked.length > 0" class="mt-3 space-y-2">
      <li
        v-for="ev in linked"
        :key="ev.id"
        class="flex items-center justify-between gap-3 rounded-lg border border-slate-200 px-3 py-2 dark:border-slate-700"
        data-testid="linked-evidence"
      >
        <span class="min-w-0">
          <span class="block break-all text-sm font-medium text-slate-800 dark:text-slate-100">{{
            ev.fileName
          }}</span>
          <span class="block text-xs" :class="scanInfo(ev).classes" data-testid="evidence-scan">
            {{ scanInfo(ev).label }}
          </span>
          <span
            class="block text-xs text-slate-500 dark:text-slate-400"
            :title="ev.indexError ?? undefined"
            data-testid="evidence-index"
          >
            {{ indexLabel(ev) }}
          </span>
        </span>
        <BaseButton
          v-if="editable"
          variant="secondary"
          :disabled="busy"
          :aria-label="`Quitar el vínculo de ${ev.fileName} con este control`"
          data-testid="unlink-evidence"
          @click="unlink(ev)"
        >
          Quitar vínculo
        </BaseButton>
      </li>
    </ul>
    <p v-else class="mt-2 text-sm text-slate-500 dark:text-slate-400">
      Este control no tiene evidencias vinculadas.
    </p>

    <p
      v-if="editable && !compliant"
      class="mt-3 text-sm text-slate-600 dark:text-slate-300"
      data-testid="evidence-needs-compliant"
    >
      Para adjuntar evidencia, el control tiene que estar en «Cumple» y la respuesta guardada.
      <span v-if="linked.length > 0">Los vínculos que ya tiene se conservan.</span>
    </p>

    <div v-else-if="editable" class="mt-4 space-y-4">
      <div class="space-y-2">
        <label
          class="block text-sm font-medium text-slate-700 dark:text-slate-200"
          for="control-evidence-file"
          >Subir un archivo</label
        >
        <input
          id="control-evidence-file"
          ref="fileInput"
          type="file"
          :accept="accept"
          class="w-full text-sm text-slate-600 dark:text-slate-300 file:mr-4 file:py-2 file:px-4 file:rounded-lg file:border-0 file:text-sm file:font-medium file:bg-blue-50 file:text-blue-700 hover:file:bg-blue-100"
          @change="validateFile"
        />
        <p v-if="rulesHint" class="text-xs text-slate-500 dark:text-slate-400">{{ rulesHint }}</p>
        <p v-if="fileError" class="text-xs text-red-600 dark:text-red-400" role="alert">
          {{ fileError }}
        </p>
        <BaseTextarea v-model="description" label="Descripción (opcional)" :rows="2" />
        <p v-if="uploading" class="text-sm text-blue-800 dark:text-blue-200" role="status">
          Analizando el archivo con el antivirus…
        </p>
        <p
          v-if="malware"
          class="text-sm text-red-800 dark:text-red-200"
          role="alert"
          data-testid="evidence-malware"
        >
          <strong>{{ malware.message }}</strong>
          <span v-if="malware.signature"> Amenaza detectada: {{ malware.signature }}.</span>
          No se guardó.
        </p>
        <p
          v-if="unconfirmed"
          class="text-sm text-amber-800 dark:text-amber-300"
          role="alert"
          data-testid="evidence-unconfirmed"
        >
          {{ unconfirmed }}
        </p>
        <BaseButton
          variant="primary"
          :loading="uploading"
          :disabled="busy"
          data-testid="upload-to-control"
          @click="upload"
        >
          Subir evidencia
        </BaseButton>
      </div>

      <div v-if="reusable.length > 0" class="flex items-end gap-3">
        <div class="flex-1 min-w-0">
          <BaseSelect
            v-model="toReuse"
            label="Reutilizar una evidencia ya cargada"
            :options="reusable"
            placeholder="Buscar por nombre de archivo"
            clearable
          />
        </div>
        <BaseButton
          variant="secondary"
          :disabled="busy || !toReuse"
          data-testid="reuse-evidence"
          @click="reuse"
        >
          Vincular
        </BaseButton>
      </div>
      <p v-else-if="!loading" class="text-xs text-slate-500 dark:text-slate-400">
        No hay otras evidencias de la evaluación, analizadas por el antivirus, para reutilizar.
      </p>
    </div>
  </section>
</template>

<script setup lang="ts">
  // Evidencia de un control dentro del cuestionario: subir, reutilizar, listar y quitar el vínculo.
  // Desde acá nunca se borra, descarga ni previsualiza un archivo (para eso está «Evidencias», con
  // sus propios roles). El componente sigue montado al cambiar de control.
  import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue';
  import BaseButton from '@/components/common/BaseButton.vue';
  import BaseSelect from '@/components/common/BaseSelect.vue';
  import BaseTextarea from '@/components/common/BaseTextarea.vue';
  import { useNotification } from '@/composables/useUtils';
  import { evidenceService } from '@/services/resources';
  import { acceptAttribute } from '@/utils/evidenceFormats';
  import {
    evidenceFileProblem,
    malwareRejection,
    unconfirmedUploadMessage,
    uploadErrorMessage,
    type MalwareRejection,
  } from '@/utils/evidenceUpload';
  import { formatFileSize, getErrorMessage } from '@/utils/helpers';
  import { notAnalyzableText } from '@/utils/notAnalyzable';
  import { isUnconfirmedUpload } from '@/utils/uploadTimeout';
  import type { Evidence, IndexStatus } from '@/types';

  const props = defineProps<{
    evaluationId: string;
    controlId: string;
    controlCode: string;
    /** El control está en «Cumple» y el servidor ya lo tiene así. */
    compliant: boolean;
    /** El estado de la evaluación admite cambios. */
    editable: boolean;
  }>();

  const INDEX_LABELS: Record<IndexStatus, string> = {
    QUEUED: 'En cola para indexar',
    INDEXING: 'Indexando…',
    INDEXED: 'Indexada para el asistente de IA',
    ERROR: 'Error al indexar',
    NOT_INDEXABLE: 'Sin análisis de IA',
  };

  const notification = useNotification();
  const evidences = ref<Evidence[]>([]);
  const loading = ref(true);
  const loadFailed = ref(false);
  const busy = ref(false);
  const uploading = ref(false);
  const fileInput = ref<HTMLInputElement | null>(null);
  const fileError = ref('');
  const description = ref('');
  const toReuse = ref('');
  const malware = ref<MalwareRejection | null>(null);
  const unconfirmed = ref('');
  const allowedExtensions = ref<string[]>([]);
  const maxSizeBytes = ref(0);

  const isLinked = (ev: Evidence) => (ev.controls ?? []).some((c) => c.id === props.controlId);
  const isClean = (ev: Evidence) => !ev.scanStatus || ev.scanStatus === 'CLEAN';

  const linked = computed(() => evidences.value.filter(isLinked));
  const reusable = computed(() =>
    evidences.value
      .filter((ev) => !isLinked(ev) && isClean(ev))
      .map((ev) => ({ value: ev.id, label: ev.fileName })),
  );
  const accept = computed(() =>
    allowedExtensions.value.length > 0 ? acceptAttribute(allowedExtensions.value) : undefined,
  );
  const rulesHint = computed(() => {
    const parts: string[] = [];
    if (allowedExtensions.value.length > 0) {
      parts.push(`Formatos aceptados: ${allowedExtensions.value.map((e) => `.${e}`).join(', ')}`);
    }
    if (maxSizeBytes.value > 0) {
      parts.push(`Tamaño máximo: ${formatFileSize(maxSizeBytes.value)}`);
    }
    return parts.join('. ');
  });

  function scanInfo(ev: Evidence) {
    if (ev.notAnalyzable) {
      return {
        label: `En cuarentena: ${notAnalyzableText(ev.notAnalyzableCause).blocked}, así que el vínculo no tendrá efecto`,
        classes: 'text-amber-800 dark:text-amber-300',
      };
    }
    if (ev.scanStatus === 'QUARANTINED') {
      return {
        label: 'En cuarentena: el vínculo queda pendiente hasta que el antivirus la libere',
        classes: 'text-amber-800 dark:text-amber-300',
      };
    }
    if (ev.scanStatus === 'INFECTED') {
      return {
        label: 'Rechazada por el antivirus: el vínculo no tiene efecto',
        classes: 'text-red-700 dark:text-red-400',
      };
    }
    return {
      label: 'Antivirus: analizada, sin amenazas',
      classes: 'text-emerald-700 dark:text-emerald-400',
    };
  }

  function indexLabel(ev: Evidence) {
    const status = ev.indexStatus ?? (ev.aiIndexed ? 'INDEXED' : undefined);
    return status ? INDEX_LABELS[status] : 'Sin indexar';
  }

  // Mientras alguna esté en cola o indexándose se vuelve a consultar, con espera creciente.
  let timer: ReturnType<typeof setTimeout> | undefined;
  let disposed = false;

  function schedulePolling(attempt = 0) {
    clearTimeout(timer);
    const pending = evidences.value.some(
      (e) => e.indexStatus === 'QUEUED' || e.indexStatus === 'INDEXING',
    );
    if (!pending || disposed) return;
    timer = setTimeout(
      async () => {
        await refresh();
        schedulePolling(attempt + 1);
      },
      Math.min(3000 * Math.pow(1.25, attempt), 10000),
    );
  }

  async function refresh() {
    try {
      const { data } = await evidenceService.getByEvaluation(props.evaluationId);
      evidences.value = data;
      loadFailed.value = false;
    } catch (err) {
      console.error(err);
      loadFailed.value = true;
    }
  }

  async function load() {
    loading.value = true;
    await refresh();
    loading.value = false;
    schedulePolling();
  }

  async function loadRules() {
    try {
      const { data } = await evidenceService.getAllowedFormats();
      allowedExtensions.value = data.allowedExtensions ?? [];
      maxSizeBytes.value = data.maxSizeBytes ?? 0;
    } catch (err) {
      console.error(err);
    }
  }

  const problemOf = (file: File | undefined) =>
    evidenceFileProblem(file, allowedExtensions.value, maxSizeBytes.value);

  function validateFile() {
    malware.value = null;
    unconfirmed.value = '';
    fileError.value = problemOf(fileInput.value?.files?.[0]);
  }

  function resetForm() {
    if (fileInput.value) fileInput.value.value = '';
    fileError.value = '';
    description.value = '';
    toReuse.value = '';
    malware.value = null;
    unconfirmed.value = '';
  }

  // El archivo elegido para un control no puede terminar adjunto a otro.
  watch(() => props.controlId, resetForm);

  async function upload() {
    if (busy.value || !props.editable || !props.compliant) return;
    malware.value = null;
    unconfirmed.value = '';
    const file = fileInput.value?.files?.[0];
    fileError.value = file ? problemOf(file) : 'Seleccione un archivo';
    if (!file || fileError.value) return;
    const form = new FormData();
    form.append('evaluationId', props.evaluationId);
    form.append('controlId', props.controlId);
    form.append('description', description.value);
    form.append('file', file);
    busy.value = true;
    uploading.value = true;
    try {
      const { data } = await evidenceService.upload(form);
      if (data?.notAnalyzable) {
        const text = notAnalyzableText(data.notAnalyzableCause);
        notification.warning(
          `Evidencia subida en cuarentena: el antivirus no puede revisar el archivo entero porque ${text.short}, así que no se podrá usar. Elimínela desde «Evidencias» y ${text.fix}`,
        );
      } else if (data?.scanStatus === 'QUARANTINED') {
        notification.warning(
          'Evidencia subida en cuarentena: se analizará automáticamente cuando el antivirus se restablezca. El vínculo con el control queda pendiente hasta que se libere',
        );
      } else {
        notification.success('Evidencia subida y vinculada al control');
      }
      resetForm();
      await refresh();
      schedulePolling();
    } catch (err) {
      malware.value = malwareRejection(err);
      if (isUnconfirmedUpload(err)) {
        unconfirmed.value = unconfirmedUploadMessage(file.name);
        notification.error(unconfirmed.value);
        await refresh();
        schedulePolling();
      } else if (!malware.value) {
        notification.error(uploadErrorMessage(err, maxSizeBytes.value));
      }
    } finally {
      uploading.value = false;
      busy.value = false;
    }
  }

  async function changeLink(
    request: () => Promise<{ data: Evidence }>,
    done: string,
    failure: string,
  ) {
    busy.value = true;
    try {
      const { data } = await request();
      evidences.value = evidences.value.map((e) => (e.id === data.id ? data : e));
      notification.success(done);
    } catch (err) {
      notification.error(getErrorMessage(err, failure));
    } finally {
      busy.value = false;
    }
  }

  async function reuse() {
    const id = toReuse.value;
    if (busy.value || !id || !props.editable || !props.compliant) return;
    const controlId = props.controlId;
    await changeLink(
      () => evidenceService.linkControl(id, controlId),
      'Evidencia vinculada al control',
      'No se pudo vincular la evidencia',
    );
    toReuse.value = '';
  }

  async function unlink(ev: Evidence) {
    if (busy.value || !props.editable) return;
    const controlId = props.controlId;
    await changeLink(
      () => evidenceService.unlinkControl(ev.id, controlId),
      'Vínculo quitado: el archivo se conserva',
      'No se pudo quitar el vínculo',
    );
  }

  onMounted(() => {
    void loadRules();
    void load();
  });
  onBeforeUnmount(() => {
    disposed = true;
    clearTimeout(timer);
  });
</script>
