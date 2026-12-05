<template>
  <div class="space-y-6">
    <div class="flex items-center gap-3">
      <router-link
        :to="`/evaluations/${evaluationId}`"
        class="p-2 rounded-lg hover:bg-slate-100 dark:hover:bg-slate-700 text-slate-500 dark:text-slate-400"
        title="Volver a la evaluación"
      >
        <ArrowLeftIcon class="w-5 h-5" />
      </router-link>
      <div class="flex-1">
        <h1 class="text-2xl font-bold text-slate-900 dark:text-white">Evidencias</h1>
        <p class="text-sm text-slate-500 dark:text-slate-400 mt-1">
          Gestión de evidencias documentales de respaldo
        </p>
      </div>
      <BaseButton
        variant="primary"
        :disabled="!canModify"
        :title="canModify ? undefined : lockedReason"
        data-testid="upload-evidence"
        @click="showUploadModal = true"
      >
        <CloudArrowUpIcon class="w-4 h-4" />
        Subir Evidencia
      </BaseButton>
    </div>

    <!-- Desde que se envía a auditoría la organización no puede cambiar la evidencia (el backend lo
    rechaza): se avisa y se deshabilitan subir, analizar con IA y eliminar. Descargar y ver siguen. -->
    <div
      v-if="!canModify"
      class="px-4 py-3 rounded-lg bg-slate-100 border border-slate-200 text-sm text-slate-700 dark:bg-slate-800 dark:border-slate-700 dark:text-slate-300"
      role="status"
      data-testid="evidence-locked"
    >
      Las evidencias están en <strong>solo lectura</strong>. {{ lockedReason }} Se pueden volver a
      cargar cuando la evaluación esté en Borrador, En curso o Devuelta.
    </div>

    <div v-if="loading" class="flex items-center justify-center py-12">
      <div class="animate-spin rounded-full h-8 w-8 border-b-2 border-blue-600" />
    </div>

    <div
      v-else-if="evidences.length === 0"
      class="bg-white dark:bg-slate-800 rounded-xl border border-slate-200 dark:border-slate-700 p-12 text-center"
    >
      <DocumentIcon class="w-12 h-12 text-slate-300 mx-auto mb-3" />
      <p class="text-slate-500 dark:text-slate-400">
        No hay evidencias cargadas para esta evaluación
      </p>
    </div>

    <div v-else class="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-3 gap-4">
      <div
        v-for="ev in evidences"
        :key="ev.id"
        class="bg-white dark:bg-slate-800 rounded-xl border border-slate-200 dark:border-slate-700 p-4 hover:shadow-md transition-shadow"
      >
        <div class="flex items-start gap-3">
          <div class="p-2 bg-blue-50 rounded-lg dark:bg-blue-950">
            <DocumentIcon class="w-6 h-6 text-blue-600 dark:text-blue-400" />
          </div>
          <div class="flex-1 min-w-0">
            <p class="text-sm font-medium text-slate-900 dark:text-white truncate">
              {{ ev.fileName }}
            </p>
            <p class="text-xs text-slate-500 dark:text-slate-400 mt-1">
              {{ formatFileSize(ev.fileSize) }} — {{ ev.fileType }}
            </p>
            <p
              v-if="ev.fileHash"
              class="text-xs text-slate-500 mt-1 font-mono truncate dark:text-slate-400"
              :title="`SHA-256: ${ev.fileHash}`"
            >
              SHA-256: {{ ev.fileHash.slice(0, 16) }}…
            </p>
            <p
              v-if="ev.description"
              class="text-xs text-slate-500 mt-1 truncate dark:text-slate-400"
            >
              {{ ev.description }}
            </p>
            <p
              v-if="ev.scanStatus === 'QUARANTINED'"
              class="mt-2 inline-block text-[11px] font-semibold px-2 py-0.5 rounded-full bg-amber-100 text-amber-800 dark:bg-amber-900 dark:text-amber-300"
              :title="quarantineTitle(ev)"
              data-test="quarantine-badge"
            >
              En cuarentena: {{ quarantineLabel(ev) }}
            </p>
            <p
              v-if="ev.notAnalyzable"
              class="mt-1 text-xs text-amber-800 dark:text-amber-300"
              data-test="quarantine-not-analyzable"
            >
              El antivirus no puede revisar el archivo entero porque
              {{ notAnalyzableText(ev.notAnalyzableCause).why }}. No se puede descargar ni usar.
              {{ notAnalyzableAdvice(ev) }}
            </p>
            <p
              v-else-if="isStuck(ev)"
              class="mt-1 text-xs text-amber-800 dark:text-amber-300"
              data-test="quarantine-stuck"
            >
              Se subió {{ formatRelativeTime(ev.uploadedAt) }} y el antivirus todavía no pudo
              analizarla. Se sigue reintentando. {{ stuckAdvice }}
            </p>
            <p
              v-else-if="ev.scanStatus === 'INFECTED'"
              class="mt-2 inline-block text-[11px] font-semibold px-2 py-0.5 rounded-full bg-red-100 text-red-800 dark:bg-red-900 dark:text-red-300"
              title="El análisis posterior detectó contenido malicioso y el archivo fue eliminado"
              data-test="infected-badge"
            >
              Rechazada: contenido malicioso
            </p>
          </div>
        </div>
        <div class="mt-3 flex flex-wrap items-center gap-1.5" data-testid="evidence-controls">
          <span
            v-for="c in ev.controls ?? []"
            :key="c.id"
            class="text-[11px] font-medium px-1.5 py-0.5 rounded"
            :class="
              isUsable(ev)
                ? 'bg-slate-100 text-slate-700 dark:bg-slate-700 dark:text-slate-200'
                : 'border border-dashed border-amber-500 text-amber-800 dark:text-amber-300'
            "
            :title="c.description"
            data-testid="evidence-control"
          >
            {{ c.code }}{{ linkStateSuffix(ev) }}
          </span>
          <span v-if="!ev.controls?.length" class="text-xs text-slate-500 dark:text-slate-400">
            Sin control asignado
          </span>
          <button
            v-if="canManageLinks"
            type="button"
            class="text-xs font-medium text-blue-700 hover:underline disabled:opacity-50 disabled:cursor-not-allowed disabled:no-underline dark:text-blue-300"
            :disabled="!canModify"
            :title="canModify ? 'Vincular o quitar controles' : lockedReason"
            data-testid="manage-controls"
            @click="openControlsModal(ev)"
          >
            Gestionar controles
          </button>
        </div>
        <div
          class="flex items-center justify-between mt-3 pt-3 border-t border-slate-100 dark:border-slate-700"
        >
          <span
            v-if="indexStatus(ev) === 'INDEXED'"
            class="inline-flex items-center gap-1 text-xs text-emerald-700 dark:text-emerald-400"
            title="El asistente de IA extrajo el contenido y puede citarlo para el auditor"
          >
            <SparklesIcon class="w-3.5 h-3.5" /> Indexado
          </span>
          <span
            v-else-if="indexStatus(ev) === 'QUEUED'"
            class="inline-flex items-center gap-1 text-xs text-amber-700 dark:text-amber-400"
            title="Está en la cola: se indexa en unos instantes"
            data-testid="index-queued"
          >
            <SparklesIcon class="w-3.5 h-3.5" /> En cola para indexar
          </span>
          <span
            v-else-if="indexStatus(ev) === 'INDEXING'"
            class="inline-flex items-center gap-1 text-xs text-blue-700 dark:text-blue-300"
            title="El asistente de IA está leyendo el archivo"
            data-testid="index-indexing"
          >
            <SparklesIcon class="w-3.5 h-3.5" /> Indexando…
          </span>
          <span
            v-else-if="indexStatus(ev) === 'ERROR' && isUsable(ev) && isAiAnalyzable(ev.fileType)"
            class="inline-flex items-center gap-2"
          >
            <span
              class="text-xs font-medium text-red-700 dark:text-red-400"
              :title="ev.indexError ?? undefined"
              data-testid="index-error"
            >
              Error al indexar
            </span>
            <button
              class="inline-flex items-center gap-1 text-xs text-slate-500 hover:text-blue-600 disabled:opacity-50 disabled:cursor-not-allowed dark:hover:text-blue-300 dark:text-slate-400"
              :disabled="reindexingId === ev.id || !canModify"
              :title="canModify ? 'Volver a intentar indexarla' : lockedReason"
              data-testid="reindex-evidence"
              @click="reindexEvidence(ev)"
            >
              <SparklesIcon class="w-3.5 h-3.5" />
              {{ reindexingId === ev.id ? 'Reintentando…' : 'Reintentar' }}
            </button>
          </span>
          <button
            v-else-if="
              isUsable(ev) && isAiAnalyzable(ev.fileType) && indexStatus(ev) !== 'NOT_INDEXABLE'
            "
            class="inline-flex items-center gap-1 text-xs text-slate-500 hover:text-blue-600 disabled:opacity-50 disabled:cursor-not-allowed dark:hover:text-blue-300 dark:text-slate-400"
            :disabled="reindexingId === ev.id || !canModify"
            :title="canModify ? undefined : lockedReason"
            data-testid="reindex-evidence"
            @click="reindexEvidence(ev)"
          >
            <SparklesIcon class="w-3.5 h-3.5" />
            {{ reindexingId === ev.id ? 'Analizando…' : 'Analizar con IA' }}
          </button>
          <span
            v-else
            class="text-xs text-slate-500 dark:text-slate-400"
            :title="ev.indexError || 'El asistente de IA solo lee PDF, DOCX, TXT y Markdown'"
          >
            Sin análisis de IA
          </span>
          <div class="flex gap-1">
            <button
              v-if="canDownload && isUsable(ev) && previewKind(ev.fileType)"
              class="p-1.5 rounded-lg hover:bg-slate-100 dark:hover:bg-slate-700 text-slate-500 hover:text-blue-600 dark:hover:text-blue-300 dark:text-slate-400"
              title="Ver evidencia"
              @click="openPreview(ev)"
            >
              <EyeIcon class="w-4 h-4" />
            </button>
            <button
              v-if="canDownload && isUsable(ev)"
              class="p-1.5 rounded-lg hover:bg-slate-100 dark:hover:bg-slate-700 text-slate-500 hover:text-blue-600 dark:hover:text-blue-300 dark:text-slate-400"
              title="Descargar evidencia"
              @click="downloadEvidence(ev)"
            >
              <ArrowDownTrayIcon class="w-4 h-4" />
            </button>
            <button
              class="p-1.5 rounded-lg hover:bg-red-50 text-slate-500 hover:text-red-600 dark:hover:bg-red-950 dark:hover:text-red-300 dark:text-slate-400 disabled:opacity-40 disabled:cursor-not-allowed disabled:hover:bg-transparent"
              :title="canModify ? 'Eliminar evidencia' : lockedReason"
              :disabled="!canModify"
              data-testid="delete-evidence"
              @click="confirmDeleteEvidence(ev)"
            >
              <TrashIcon class="w-4 h-4" />
            </button>
          </div>
        </div>
        <p class="text-xs text-slate-500 mt-2 dark:text-slate-400">
          {{ formatDate(ev.uploadedAt) }}
        </p>
      </div>
    </div>

    <BaseModal v-model="previewOpen" :title="previewEvidence?.fileName ?? 'Vista previa'" size="xl">
      <div class="flex items-center justify-center min-h-[60vh]">
        <div
          v-if="previewLoading"
          class="animate-spin rounded-full h-8 w-8 border-b-2 border-blue-600"
          role="status"
          aria-label="Cargando vista previa"
        />
        <p v-else-if="previewError" class="text-sm text-red-600 dark:text-red-400" role="alert">
          {{ previewError }}
        </p>
        <iframe
          v-else-if="previewUrl && previewType === 'pdf'"
          :src="previewUrl"
          :title="`Vista previa de ${previewEvidence?.fileName}`"
          class="w-full h-[75vh] rounded-lg border border-slate-200 dark:border-slate-700"
        />
        <img
          v-else-if="previewUrl && previewType === 'image'"
          :src="previewUrl"
          :alt="`Vista previa de ${previewEvidence?.fileName}`"
          class="max-w-full max-h-[75vh] object-contain"
        />
      </div>
      <template #footer>
        <BaseButton
          v-if="previewEvidence"
          variant="secondary"
          @click="downloadEvidence(previewEvidence)"
        >
          <ArrowDownTrayIcon class="w-4 h-4" />
          Descargar
        </BaseButton>
        <BaseButton variant="primary" @click="previewOpen = false"> Cerrar </BaseButton>
      </template>
    </BaseModal>

    <BaseModal v-model="controlsOpen" title="Controles de la evidencia" size="lg">
      <div v-if="controlsEvidence" class="space-y-4">
        <p class="text-sm text-slate-600 dark:text-slate-300">
          <span class="font-medium break-all">{{ controlsEvidence.fileName }}</span>
          se guarda una sola vez y puede respaldar varios controles. Quitar un vínculo no borra el
          archivo.
        </p>
        <ul v-if="controlsEvidence.controls?.length" class="space-y-2">
          <li
            v-for="c in controlsEvidence.controls"
            :key="c.id"
            class="flex items-center justify-between gap-3 rounded-lg border border-slate-200 dark:border-slate-700 px-3 py-2"
            data-testid="linked-control"
          >
            <span class="min-w-0 text-sm text-slate-700 dark:text-slate-200">
              <strong>{{ c.code }}</strong> — {{ c.description }}
            </span>
            <BaseButton
              variant="secondary"
              :disabled="linking || !canModify"
              :aria-label="`Quitar vínculo con ${c.code}`"
              data-testid="unlink-control"
              @click="unlinkControl(c.id)"
            >
              Quitar vínculo
            </BaseButton>
          </li>
        </ul>
        <p v-else class="text-sm text-slate-500 dark:text-slate-400">
          Sin control asignado: el asistente de IA puede citarla en cualquier control.
        </p>
        <p
          v-if="linkBlockedReason"
          id="link-blocked-reason"
          class="text-sm text-amber-800 dark:text-amber-300"
          data-testid="link-blocked"
        >
          {{ linkBlockedReason }}
        </p>
        <div v-if="linkOptions.length > 0 || linkBlockedReason" class="flex items-end gap-3">
          <div class="flex-1 min-w-0">
            <BaseSelect
              v-model="controlToLink"
              label="Vincular otro control"
              :options="linkOptions"
              placeholder="Buscar por código o nombre del control"
              :disabled="!!linkBlockedReason"
              clearable
            />
          </div>
          <BaseButton
            variant="primary"
            :loading="linking"
            :disabled="!controlToLink || !canModify || !!linkBlockedReason"
            :aria-describedby="linkBlockedReason ? 'link-blocked-reason' : undefined"
            data-testid="link-control"
            @click="linkControl"
          >
            Vincular
          </BaseButton>
        </div>
        <p v-else class="text-sm text-slate-500 dark:text-slate-400">
          No quedan controles marcados como "Cumple" para vincular.
        </p>
      </div>
      <template #footer>
        <BaseButton variant="secondary" @click="controlsOpen = false"> Cerrar </BaseButton>
      </template>
    </BaseModal>

    <BaseModal v-model="showUploadModal" title="Subir Evidencia" size="lg">
      <form class="space-y-4" @submit.prevent="handleUpload">
        <BaseSelect
          v-if="controlOptions.length > 0"
          v-model="uploadForm.controlId"
          label="Control Asociado (opcional)"
          :options="controlOptions"
          placeholder="Buscar por código o nombre del control"
          clearable
        />
        <p v-else class="text-sm text-slate-500 dark:text-slate-400">
          No hay controles marcados como "Cumple" todavía en esta evaluación. Puede subir la
          evidencia sin asociarla a un control y asociarla más adelante.
        </p>
        <BaseTextarea
          v-model="uploadForm.description"
          label="Descripción"
          placeholder="Describa brevemente la evidencia"
        />
        <div>
          <label class="block text-sm font-medium text-slate-700 dark:text-slate-200 mb-1"
            >Archivo</label
          >
          <input
            ref="fileInput"
            type="file"
            :accept="acceptAttr"
            class="w-full text-sm text-slate-600 dark:text-slate-300 file:mr-4 file:py-2 file:px-4 file:rounded-lg file:border-0 file:text-sm file:font-medium file:bg-blue-50 file:text-blue-700 hover:file:bg-blue-100"
            @change="validateSelectedFile"
          />
          <p v-if="rulesHint" class="mt-1 text-xs text-slate-500 dark:text-slate-400">
            {{ rulesHint }}
          </p>
          <p v-if="uploadErrors.file" class="mt-1 text-xs text-red-600 dark:text-red-400">
            {{ uploadErrors.file }}
          </p>
        </div>
        <div
          v-if="uploading"
          class="flex items-center gap-3 rounded-lg border border-blue-200 dark:border-blue-900 bg-blue-50 dark:bg-blue-950 px-4 py-3 text-sm text-blue-800 dark:text-blue-200"
          role="status"
          data-test="scan-progress"
        >
          <div class="animate-spin rounded-full h-4 w-4 border-b-2 border-blue-600" />
          Analizando el archivo con el antivirus…
        </div>
        <div
          v-if="malware"
          class="rounded-lg border border-red-200 dark:border-red-900 bg-red-50 dark:bg-red-950 px-4 py-3 text-sm text-red-800 dark:text-red-200"
          role="alert"
          data-test="malware-alert"
        >
          <p class="font-semibold">{{ malware.message }}</p>
          <p class="mt-1 text-xs">
            <template v-if="malware.signature"
              >Amenaza detectada: <span class="font-mono">{{ malware.signature }}</span
              >.
            </template>
            No se guardó. Revise el archivo o suba otro.
          </p>
        </div>
      </form>
      <template #footer>
        <BaseButton variant="secondary" @click="showUploadModal = false"> Cancelar </BaseButton>
        <BaseButton variant="primary" :loading="uploading" @click="handleUpload">
          Subir
        </BaseButton>
      </template>
    </BaseModal>
  </div>
</template>

<script setup lang="ts">
  import { ref, reactive, computed, watch, onBeforeUnmount, onMounted } from 'vue';
  import { useRoute } from 'vue-router';
  import { evidenceService, evaluationsService, catalogService } from '@/services/resources';
  import { formatDate, formatFileSize, formatRelativeTime, getErrorMessage } from '@/utils/helpers';
  import { useNotification } from '@/composables/useUtils';
  import { useAuthStore } from '@/stores/auth';
  import { saveBlob } from '@/utils/files';
  import {
    acceptAttribute,
    isAiAnalyzable,
    isAllowedExtension,
    tooLargeMessage,
    unsupportedFormatMessage,
  } from '@/utils/evidenceFormats';
  import BaseButton from '@/components/common/BaseButton.vue';
  import BaseModal from '@/components/common/BaseModal.vue';
  import BaseSelect from '@/components/common/BaseSelect.vue';
  import BaseTextarea from '@/components/common/BaseTextarea.vue';
  import { previewKind, type PreviewKind } from '@/utils/evidencePreview';
  import {
    ArrowLeftIcon,
    CloudArrowUpIcon,
    DocumentIcon,
    ArrowDownTrayIcon,
    EyeIcon,
    TrashIcon,
    SparklesIcon,
  } from '@heroicons/vue/24/outline';
  import { isSelfAssessmentEditable, selfAssessmentLockedReason } from '@/utils/evaluationRules';
  import type { Evidence, IndexStatus, MaturityCatalog, NotAnalyzableCause } from '@/types';

  const route = useRoute();
  const notification = useNotification();
  const authStore = useAuthStore();

  const evaluationId = route.params.evaluationId as string;
  const loading = ref(true);
  const uploading = ref(false);
  const showUploadModal = ref(false);
  const evidences = ref<Evidence[]>([]);
  const fileInput = ref<HTMLInputElement | null>(null);
  const reindexingId = ref<string | null>(null);

  // Estado de la evaluación: subir, borrar y reindexar solo se admiten mientras se está
  // respondiendo (mismas reglas que EvidenceService). Si no se pudo cargar no se bloquea nada y
  // el backend sigue validando.
  const evaluationStatus = ref<string | null>(null);
  const canModify = computed(() => isSelfAssessmentEditable(evaluationStatus.value));
  const lockedReason = computed(() => selfAssessmentLockedReason(evaluationStatus.value));

  const uploadForm = reactive({
    controlId: '',
    description: '',
  });

  const uploadErrors = reactive({
    file: '',
  });

  const malware = ref<{ message: string; signature: string } | null>(null);

  const controlOptions = ref<{ value: string; label: string }[]>([]);

  // Formatos permitidos, tal como los define el backend. Si no se pudieron cargar queda vacía: no se
  // restringe el selector ni se verifica antes de enviar, y decide el servidor.
  const allowedExtensions = ref<string[]>([]);
  const maxSizeBytes = ref(0);
  const acceptAttr = computed(() =>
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

  async function fetchAllowedFormats() {
    try {
      const { data } = await evidenceService.getAllowedFormats();
      allowedExtensions.value = data.allowedExtensions ?? [];
      maxSizeBytes.value = data.maxSizeBytes ?? 0;
    } catch (err) {
      console.error(err);
    }
  }

  // Verifica la extensión apenas se elige el archivo y otra vez al enviar: el filtro `accept` se
  // puede saltear con «todos los archivos», y así un archivo no permitido no viaja al servidor.
  // La extensión se mira antes que el tamaño: un .exe de cualquier peso tiene que decir que el tipo
  // no está permitido (PRI-355), no que es demasiado grande.
  function formatError(file: File | undefined): string {
    if (!file) return '';
    if (
      allowedExtensions.value.length > 0 &&
      !isAllowedExtension(file.name, allowedExtensions.value)
    ) {
      return unsupportedFormatMessage(allowedExtensions.value);
    }
    if (maxSizeBytes.value > 0 && file.size > maxSizeBytes.value) {
      return tooLargeMessage(maxSizeBytes.value);
    }
    return '';
  }

  // Estado de indexación (C7). Sin el campo (servidor viejo) se deduce de aiIndexed.
  function indexStatus(ev: Evidence): IndexStatus | undefined {
    return ev.indexStatus ?? (ev.aiIndexed ? 'INDEXED' : undefined);
  }

  // Mientras alguna evidencia esté en cola o indexándose se consulta la lista con espera creciente
  // (3 s hasta 10 s), sin el parpadeo de la carga inicial.
  let indexPollTimer: ReturnType<typeof setTimeout> | null = null;

  function stopIndexPolling() {
    if (indexPollTimer) clearTimeout(indexPollTimer);
    indexPollTimer = null;
  }

  function scheduleIndexPolling(attempt = 0) {
    stopIndexPolling();
    const pending = evidences.value.some(
      (e) => e.indexStatus === 'QUEUED' || e.indexStatus === 'INDEXING',
    );
    if (!pending) return;
    indexPollTimer = setTimeout(
      async () => {
        try {
          const { data } = await evidenceService.getByEvaluation(evaluationId);
          evidences.value = data;
        } catch (err) {
          console.error(err);
        }
        scheduleIndexPolling(attempt + 1);
      },
      Math.min(3000 * Math.pow(1.25, attempt), 10000),
    );
  }

  function isUsable(ev: Evidence) {
    return !ev.scanStatus || ev.scanStatus === 'CLEAN';
  }

  // Pasado este tiempo en cuarentena ya no es una espera normal (el reanálisis corre cada minuto):
  // o el antivirus está caído o no puede con ese archivo.
  const STUCK_QUARANTINE_MS = 60 * 60 * 1000;

  function isStuck(ev: Evidence) {
    return (
      ev.scanStatus === 'QUARANTINED' &&
      Date.now() - new Date(ev.uploadedAt).getTime() > STUCK_QUARANTINE_MS
    );
  }

  const stuckAdvice = computed(() =>
    canModify.value
      ? 'Puede eliminarla (quien la subió o el responsable de la organización) y volver a subir el archivo; si queda igual, avise al administrador.'
      : 'Avise al administrador.',
  );

  // Lo que se dice de una evidencia que el antivirus no puede revisar entera, según el motivo.
  const NOT_ANALYZABLE_TEXTS: Record<
    NotAnalyzableCause,
    { why: string; example: string; blocked: string; fix: string }
  > = {
    LIMITS: {
      why: 'supera sus límites',
      example:
        ' (por ejemplo, un comprimido que se expande demasiado, con demasiados archivos o muy anidado)',
      blocked: 'supera los límites del antivirus',
      fix: 'suba un archivo más chico o dividido en partes',
    },
    ENCRYPTED: {
      why: 'tiene contenido cifrado o protegido',
      example: ' (por ejemplo, un PDF o un documento de Office con contraseña, solo o en un ZIP)',
      blocked: 'tiene contenido cifrado o protegido',
      fix: 'suba una copia sin contraseña ni protección',
    },
    UNREADABLE: {
      why: 'tiene un comprimido que no puede abrir',
      example: ' (con un método de compresión no admitido, como LZMA, o dañado)',
      blocked: 'tiene un comprimido que el antivirus no puede abrir',
      fix: 'vuelva a comprimir los archivos con el método estándar de ZIP (Deflate) y súbalos',
    },
  };

  function notAnalyzableText(cause?: NotAnalyzableCause | null) {
    const text = NOT_ANALYZABLE_TEXTS[cause ?? 'LIMITS'];
    return { ...text, why: text.why + text.example, short: text.why };
  }

  // No se arregla esperando: se dice qué hacer desde el principio.
  function notAnalyzableAdvice(ev: Evidence) {
    return canModify.value
      ? `Elimínela (quien la subió o el responsable de la organización) y ${notAnalyzableText(ev.notAnalyzableCause).fix}.`
      : 'Avise al administrador.';
  }

  function quarantineLabel(ev: Evidence) {
    if (ev.notAnalyzable) return 'no se puede analizar entera';
    return isStuck(ev) ? 'sigue sin analizarse' : 'pendiente de análisis';
  }

  function quarantineTitle(ev: Evidence) {
    if (ev.notAnalyzable) return ev.indexError ?? undefined;
    return 'El antivirus todavía no pudo analizarla: se reintenta automáticamente y mientras tanto no se puede descargar ni usar';
  }

  function validateSelectedFile() {
    malware.value = null;
    uploadErrors.file = formatError(fileInput.value?.files?.[0]);
  }

  async function fetchEvidences() {
    loading.value = true;
    try {
      const { data } = await evidenceService.getByEvaluation(evaluationId);
      evidences.value = data;
      scheduleIndexPolling();
    } catch (err) {
      console.error(err);
    } finally {
      loading.value = false;
    }
  }

  async function fetchControlOptions() {
    try {
      const [{ data: evaluation }, { data: responses }] = await Promise.all([
        evaluationsService.getById(evaluationId),
        evaluationsService.getResponses(evaluationId),
      ]);
      evaluationStatus.value = evaluation.status ?? null;
      // Las evidencias solo se cargan para controles cuya respuesta fue "Cumple" -- no tiene
      // sentido pedir respaldo documental de algo que no se cumple, o que todavia no se respondió.
      const compliantControlIds = new Set(
        responses.filter((r) => r.compliant).map((r) => r.controlId),
      );
      const { data } = await catalogService.getByVersion(
        evaluation.catalogVersion,
        evaluation.communityProfileId,
      );
      const catalog = data as MaturityCatalog;
      const seenControlIds = new Set<string>();
      const options: { value: string; label: string }[] = [];
      for (const fn of catalog.functions ?? []) {
        for (const category of fn.categories ?? []) {
          for (const subcategory of category.subcategories ?? []) {
            for (const requirement of subcategory.requirements ?? []) {
              for (const control of requirement.controls ?? []) {
                // Un Requisito puede pertenecer a varias Subcategorias -- el mismo control puede
                // aparecer mas de una vez en el árbol, no listarlo repetido en el buscador.
                if (seenControlIds.has(control.id) || !compliantControlIds.has(control.id)) {
                  continue;
                }
                seenControlIds.add(control.id);
                options.push({
                  value: control.id,
                  label: `${control.code} — ${control.description}`,
                });
              }
            }
          }
        }
      }
      controlOptions.value = options;
    } catch (err) {
      console.error(err);
    }
  }

  async function reindexEvidence(ev: Evidence) {
    reindexingId.value = ev.id;
    try {
      const { data } = await evidenceService.reindex(ev.id);
      const idx = evidences.value.findIndex((e) => e.id === ev.id);
      if (idx !== -1) evidences.value[idx] = data;
      if (data.indexStatus === 'QUEUED' || data.indexStatus === 'INDEXING') {
        notification.success('La evidencia quedó en cola para indexar');
        scheduleIndexPolling();
      } else if (data.aiIndexed) {
        notification.success('Evidencia analizada: ya puede citarse al buscar evidencias');
      } else {
        notification.error('No se pudo extraer contenido de este archivo para el asistente de IA');
      }
    } catch (err) {
      notification.error(getErrorMessage(err, 'Error al analizar la evidencia'));
    } finally {
      reindexingId.value = null;
    }
  }

  // Un 413 que corta Nginx (por encima de su límite) llega sin el JSON del backend: sin esto el
  // usuario vería «Error al subir la evidencia» sin saber que el problema es el tamaño.
  function uploadErrorMessage(err: unknown): string {
    const response = (err as { response?: { status?: number; data?: { message?: string } } })
      ?.response;
    if (response?.status === 413 && !response.data?.message && maxSizeBytes.value > 0) {
      return tooLargeMessage(maxSizeBytes.value);
    }
    return getErrorMessage(err, 'Error al subir la evidencia');
  }

  interface UploadErrorBody {
    code?: string;
    message?: string;
    details?: Record<string, string[]>;
  }

  function uploadErrorBody(err: unknown): { status?: number; body?: UploadErrorBody } {
    const response = (err as { response?: { status?: number; data?: UploadErrorBody } })?.response;
    return { status: response?.status, body: response?.data };
  }

  async function handleUpload() {
    uploadErrors.file = '';
    malware.value = null;
    if (!fileInput.value?.files?.[0]) {
      uploadErrors.file = 'Seleccione un archivo';
      return;
    }
    const formatProblem = formatError(fileInput.value.files[0]);
    if (formatProblem) {
      uploadErrors.file = formatProblem;
      return;
    }

    uploading.value = true;
    try {
      const formData = new FormData();
      formData.append('evaluationId', evaluationId);
      // El control es opcional: sin control, la evidencia queda asociada solo a la evaluación.
      if (uploadForm.controlId) formData.append('controlId', uploadForm.controlId);
      formData.append('description', uploadForm.description);
      formData.append('file', fileInput.value.files[0]);

      const { data: uploaded } = await evidenceService.upload(formData);
      if (uploaded?.notAnalyzable) {
        const text = notAnalyzableText(uploaded.notAnalyzableCause);
        notification.warning(
          `Evidencia subida en cuarentena: el antivirus no puede revisar el archivo entero porque ${text.short}, así que no se podrá usar. Elimínela y ${text.fix}`,
        );
      } else if (uploaded?.scanStatus === 'QUARANTINED') {
        const pendingLink = uploadForm.controlId
          ? '. El vínculo con el control queda pendiente hasta que se libere'
          : '';
        notification.warning(
          `Evidencia subida en cuarentena: el antivirus no pudo analizarla y se volverá a intentar automáticamente${pendingLink}`,
        );
      } else {
        notification.success('Evidencia subida correctamente');
      }
      showUploadModal.value = false;
      uploadForm.controlId = '';
      uploadForm.description = '';
      await fetchEvidences();
    } catch (err) {
      const { status, body } = uploadErrorBody(err);
      if (status === 422 && body?.code === 'MALWARE_DETECTED') {
        malware.value = {
          message: body.message ?? 'El archivo fue rechazado: se detectó contenido malicioso.',
          signature: body.details?.signature?.[0] ?? '',
        };
      } else {
        notification.error(uploadErrorMessage(err));
      }
    } finally {
      uploading.value = false;
    }
  }

  // Descargan PRISMA_ADMIN, ORG_RESPONSIBLE y AUDITOR (el backend lo exige igual). El archivo se pide con
  // el JWT y se guarda desde un blob: no hay un enlace directo al almacenamiento.
  const canDownload = authStore.hasAnyRole('PRISMA_ADMIN', 'ORG_RESPONSIBLE', 'AUDITOR');

  async function downloadEvidence(ev: Evidence) {
    try {
      const { data } = await evidenceService.download(ev.id);
      saveBlob(data, ev.fileName);
    } catch (err) {
      notification.error(getErrorMessage(err, 'No se pudo descargar la evidencia'));
    }
  }

  // Vista previa (RF-EVI-11): PDF e imágenes, con el mismo endpoint y los mismos roles que la
  // descarga. El archivo se pide como blob (con el JWT) y se muestra desde una URL de objeto, que se
  // libera al cerrar el modal y al cambiar de evidencia para no dejar archivos en memoria.
  const previewOpen = ref(false);
  const previewEvidence = ref<Evidence | null>(null);
  const previewType = ref<PreviewKind | null>(null);
  const previewUrl = ref('');
  const previewLoading = ref(false);
  const previewError = ref('');

  function releasePreviewUrl() {
    if (previewUrl.value) {
      URL.revokeObjectURL(previewUrl.value);
      previewUrl.value = '';
    }
  }

  async function openPreview(ev: Evidence) {
    const kind = previewKind(ev.fileType);
    if (!kind) return;
    releasePreviewUrl();
    previewEvidence.value = ev;
    previewType.value = kind;
    previewError.value = '';
    previewLoading.value = true;
    previewOpen.value = true;
    try {
      const { data } = await evidenceService.download(ev.id);
      // Se fija el tipo conocido (el que validó el backend): el visor no depende de la cabecera.
      const url = URL.createObjectURL(new Blob([data], { type: ev.fileType }));
      // Si se cerró el modal, o se abrió otra evidencia, mientras bajaba: no queda nada que mostrar.
      if (!previewOpen.value || previewEvidence.value?.id !== ev.id) {
        URL.revokeObjectURL(url);
        return;
      }
      previewUrl.value = url;
    } catch (err) {
      previewError.value = getErrorMessage(err, 'No se pudo cargar la vista previa');
    } finally {
      previewLoading.value = false;
    }
  }

  watch(previewOpen, (open) => {
    if (!open) {
      releasePreviewUrl();
      previewEvidence.value = null;
      previewError.value = '';
    }
  });
  onBeforeUnmount(releasePreviewUrl);
  onBeforeUnmount(stopIndexPolling);

  // Vincular y quitar controles: los mismos roles del @PreAuthorize de EvidenceController.
  const canManageLinks = authStore.hasAnyRole(
    'PRISMA_ADMIN',
    'ORG_RESPONSIBLE',
    'INTERNAL_EVALUATOR',
  );

  const controlsOpen = ref(false);
  const controlsEvidenceId = ref<string | null>(null);
  const controlToLink = ref('');
  const linking = ref(false);
  // Se mira la lista (y no una copia) para que el modal refleje cada cambio y los refrescos.
  const controlsEvidence = computed(
    () => evidences.value.find((e) => e.id === controlsEvidenceId.value) ?? null,
  );
  // Igual que al subir: solo controles marcados «Cumple», sin repetir los ya vinculados.
  const linkOptions = computed(() => {
    const linked = new Set((controlsEvidence.value?.controls ?? []).map((c) => c.id));
    return controlOptions.value.filter((o) => !linked.has(o.value));
  });

  // Solo un archivo analizado y limpio se puede vincular (el backend lo rechaza igual).
  const linkBlockedReason = computed(() => {
    const status = controlsEvidence.value?.scanStatus;
    if (controlsEvidence.value?.notAnalyzable) {
      const { blocked } = notAnalyzableText(controlsEvidence.value.notAnalyzableCause);
      return `En cuarentena: ${blocked}, así que no se puede vincular. Los vínculos que ya tiene siguen pendientes, sin efecto.`;
    }
    if (status === 'QUARANTINED') {
      return 'En cuarentena: se podrá vincular cuando el antivirus libere el archivo. Los vínculos que ya tiene quedan pendientes hasta entonces.';
    }
    if (status === 'INFECTED') {
      return 'Rechazada por el antivirus: no se puede vincular y sus vínculos no tienen efecto.';
    }
    return '';
  });

  function linkStateSuffix(ev: Evidence) {
    if (ev.scanStatus === 'QUARANTINED') return ' (pendiente)';
    if (ev.scanStatus === 'INFECTED') return ' (sin efecto)';
    return '';
  }

  function openControlsModal(ev: Evidence) {
    controlsEvidenceId.value = ev.id;
    controlToLink.value = '';
    controlsOpen.value = true;
  }

  function replaceEvidence(updated: Evidence) {
    const idx = evidences.value.findIndex((e) => e.id === updated.id);
    if (idx !== -1) evidences.value[idx] = updated;
  }

  async function linkControl() {
    const id = controlsEvidenceId.value;
    if (!id || !controlToLink.value) return;
    linking.value = true;
    try {
      const { data } = await evidenceService.linkControl(id, controlToLink.value);
      replaceEvidence(data);
      controlToLink.value = '';
      notification.success('Control vinculado');
    } catch (err) {
      notification.error(getErrorMessage(err, 'No se pudo vincular el control'));
    } finally {
      linking.value = false;
    }
  }

  async function unlinkControl(controlId: string) {
    const id = controlsEvidenceId.value;
    if (!id) return;
    linking.value = true;
    try {
      const { data } = await evidenceService.unlinkControl(id, controlId);
      replaceEvidence(data);
      notification.success('Vínculo quitado: el archivo se conserva');
    } catch (err) {
      notification.error(getErrorMessage(err, 'No se pudo quitar el vínculo'));
    } finally {
      linking.value = false;
    }
  }

  // Eliminar borra el archivo para todos los controles: la confirmación dice en cuántos se usa.
  function deleteWarning(ev: Evidence) {
    const controls = ev.controls ?? [];
    const lines = [`¿Eliminar la evidencia "${ev.fileName}"?`];
    if (controls.length > 0 && !isUsable(ev)) {
      lines.push(
        `Tiene vínculos sin efecto por el antivirus${linkStateSuffix(ev)} con: ${controls.map((c) => c.code).join(', ')}.`,
        'Se borra el archivo y esos vínculos.',
      );
    } else if (controls.length > 0) {
      const usage = controls.length === 1 ? '1 control' : `${controls.length} controles`;
      lines.push(
        `Se usa en ${usage}: ${controls.map((c) => c.code).join(', ')}.`,
        'Se borra el archivo y deja de respaldarlos. Para sacarlo de un solo control, use «Gestionar controles».',
      );
    } else {
      lines.push('No está vinculada a ningún control. Se borra el archivo.');
    }
    return lines.join('\n\n');
  }

  function confirmDeleteEvidence(ev: Evidence) {
    if (confirm(deleteWarning(ev))) {
      deleteEvidence(ev.id);
    }
  }

  async function deleteEvidence(id: string) {
    try {
      await evidenceService.delete(id);
      notification.success('Evidencia eliminada');
      await fetchEvidences();
    } catch {
      notification.error('Error al eliminar la evidencia');
    }
  }

  onMounted(() => {
    fetchAllowedFormats();
    fetchEvidences();
    fetchControlOptions();
  });
</script>
