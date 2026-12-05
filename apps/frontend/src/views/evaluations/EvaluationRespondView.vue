<template>
  <!-- El margen inferior deja lugar al contador de inactividad, fijo en la esquina. -->
  <div class="space-y-4 pb-10">
    <div class="flex items-center justify-between gap-3">
      <div class="flex items-center gap-3 min-w-0">
        <router-link
          :to="`/evaluations/${evaluationId}`"
          class="p-2 rounded-lg hover:bg-slate-100 dark:hover:bg-slate-700 text-slate-500 dark:text-slate-400 shrink-0"
          title="Volver a la evaluación"
        >
          <ArrowLeftIcon class="w-5 h-5" />
        </router-link>
        <div class="min-w-0">
          <h1 class="text-xl font-bold text-slate-900 dark:text-white truncate">
            {{ evaluation?.name || 'Responder Evaluación' }}
          </h1>
          <p class="text-xs text-slate-500 truncate dark:text-slate-400">
            {{ evaluation?.organizationName }} · Catálogo MCU {{ evaluation?.catalogVersion }}
            <span v-if="evaluation?.communityProfileName">
              · Perfil {{ evaluation.communityProfileName }}</span
            >
          </p>
        </div>
      </div>
      <div class="flex items-center gap-3 shrink-0">
        <span
          v-if="canEdit && !loading"
          class="text-xs text-right"
          :class="SAVE_STATUS[autosave.status.value].classes"
          role="status"
          data-testid="save-status"
        >
          {{ SAVE_STATUS[autosave.status.value].label }}
          <span v-if="autosave.errorMessage.value" class="block">{{
            autosave.errorMessage.value
          }}</span>
        </span>
        <BaseButton
          v-if="!answersReadOnly"
          variant="secondary"
          :loading="saving"
          :disabled="!canEdit"
          :title="canEdit ? undefined : lockedReason"
          data-testid="save-progress"
          @click="saveProgress"
        >
          Guardar progreso
        </BaseButton>
      </div>
    </div>

    <div
      v-if="autosave.recovered.value > 0"
      class="px-4 py-3 rounded-lg bg-blue-50 border border-blue-200 text-sm text-blue-800 dark:bg-blue-950 dark:border-blue-800 dark:text-blue-200"
      role="status"
      data-testid="draft-recovered"
    >
      Se recuperaron {{ autosave.recovered.value }} cambios guardados en este navegador que el
      servidor no había confirmado.
    </div>
    <div
      v-if="autosave.localBackupFailed.value"
      class="px-4 py-3 rounded-lg bg-amber-50 border border-amber-200 text-sm text-amber-800 dark:bg-amber-950 dark:border-amber-800 dark:text-amber-200"
      role="alert"
    >
      Este navegador no permite guardar un respaldo local. No salgas de la pantalla hasta ver el
      estado «Guardado».
    </div>
    <div
      v-if="autosave.stranded.value > 0"
      class="px-4 py-3 rounded-lg bg-amber-50 border border-amber-200 text-sm text-amber-800 dark:bg-amber-950 dark:border-amber-800 dark:text-amber-200"
      role="alert"
      data-testid="draft-stranded"
    >
      En este navegador hay {{ autosave.stranded.value }} cambios sin confirmar que no se pueden
      guardar porque la evaluación ya no admite edición. Se conservan por si vuelve a admitirla.
      <button type="button" class="ml-2 font-semibold underline" @click="autosave.discardStranded">
        Descartarlos
      </button>
    </div>
    <div
      v-if="autosave.replaced.value.length > 0"
      class="px-4 py-3 rounded-lg bg-amber-50 border border-amber-200 text-sm text-amber-800 dark:bg-amber-950 dark:border-amber-800 dark:text-amber-200"
      role="alert"
      data-testid="replaced-answers"
    >
      <p v-for="r in autosave.replaced.value" :key="r.controlId">
        El «Cumple» {{ r.author ? `de ${r.author} ` : '' }}en el control
        {{ controlCode(r.controlId) }} quedó como «No cumple» automático porque su Requisito tiene
        un nivel inferior incumplido. Se conserva y vuelve si eso se corrige.
      </p>
    </div>
    <section
      v-if="autosave.conflicts.value.length > 0"
      class="px-4 py-3 rounded-lg bg-red-50 border border-red-200 text-sm text-red-800 dark:bg-red-950 dark:border-red-800 dark:text-red-200"
      role="alert"
      data-testid="save-conflicts"
    >
      <h2 class="font-semibold">
        Hay cambios que no se guardaron porque en el servidor hay uno posterior
      </h2>
      <ul class="mt-2 space-y-3">
        <li v-for="c in autosave.conflicts.value" :key="c.kind + c.id" data-testid="save-conflict">
          <button type="button" class="font-medium underline" @click="goToConflict(c)">
            {{ conflictTitle(c) }}
          </button>
          <p>
            En el servidor: {{ describeValue(c, 'theirs') }}
            <span v-if="c.changedByName || c.changedAt"
              >({{
                [c.changedByName, formatDateTime(c.changedAt ?? '')].filter(Boolean).join(', ')
              }})</span
            >
          </p>
          <p>El tuyo: {{ describeValue(c, 'mine') }}</p>
          <div class="mt-1 flex gap-3">
            <button
              type="button"
              class="font-semibold underline"
              data-testid="conflict-mine"
              @click="autosave.resolveConflict(c, 'mine')"
            >
              Usar el mío
            </button>
            <button
              type="button"
              class="font-semibold underline"
              data-testid="conflict-theirs"
              @click="autosave.resolveConflict(c, 'theirs')"
            >
              Mantener el del servidor
            </button>
          </div>
        </li>
      </ul>
    </section>

    <!-- Si se llega acá (enlace guardado, historial) con la evaluación ya enviada a auditoría,
    aprobada o archivada, las respuestas son de solo lectura: el backend las rechazaría. -->
    <div
      v-if="answersReadOnly"
      class="px-4 py-3 rounded-lg bg-slate-100 border border-slate-200 text-sm text-slate-700 dark:bg-slate-800 dark:border-slate-700 dark:text-slate-300"
      role="status"
      data-testid="respond-read-only"
    >
      Las respuestas y los comentarios del evaluador están en <strong>solo lectura</strong>.
      <template v-if="stateEditable">
        Podés adjuntar evidencia a los controles en «Cumple», marcar controles para revisar y
        agregar tus propios comentarios.
      </template>
      <template v-else>{{ lockedReason }}</template>
    </div>
    <div
      v-else-if="!canEdit"
      class="px-4 py-3 rounded-lg bg-slate-100 border border-slate-200 text-sm text-slate-700 dark:bg-slate-800 dark:border-slate-700 dark:text-slate-300"
      role="status"
      data-testid="respond-locked"
    >
      Las respuestas están en <strong>solo lectura</strong>. {{ lockedReason }} Se pueden editar
      cuando la evaluación esté en Borrador, En curso o Devuelta.
    </div>

    <div v-if="loading" class="flex items-center justify-center py-12">
      <div class="animate-spin rounded-full h-8 w-8 border-b-2 border-blue-600" />
    </div>

    <div
      v-else-if="flatQuestions.length === 0"
      class="bg-white dark:bg-slate-800 rounded-xl border border-slate-200 dark:border-slate-700 p-8 text-center"
    >
      <p class="text-slate-500 dark:text-slate-400">
        Este catálogo{{ evaluation?.communityProfileName ? ' / perfil comunitario' : '' }} no tiene
        controles para responder.
      </p>
    </div>

    <div v-else class="grid grid-cols-1 lg:grid-cols-[280px_1fr] gap-6 items-start">
      <!-- Navegador del catálogo -->
      <aside
        class="bg-white dark:bg-slate-800 rounded-xl border border-slate-200 dark:border-slate-700 p-4 lg:sticky lg:top-20 max-h-[calc(100vh-6rem)] overflow-y-auto"
      >
        <h2
          class="text-xs font-semibold text-slate-500 uppercase tracking-wide mb-3 dark:text-slate-400"
        >
          Estructura MCU {{ evaluation?.catalogVersion }}
        </h2>
        <div
          v-if="flaggedQuestions.length > 0"
          class="mb-4 rounded-lg border border-amber-200 bg-amber-50 p-3 dark:border-amber-800 dark:bg-amber-950"
          data-testid="flagged-panel"
        >
          <h3 class="text-xs font-semibold text-amber-800 dark:text-amber-300 mb-2">
            Marcadas para revisar ({{ flaggedQuestions.length }})
          </h3>
          <ul class="space-y-1">
            <li v-for="q in flaggedQuestions" :key="q.control.id">
              <button
                class="w-full text-left text-xs rounded px-1.5 py-1 hover:bg-amber-100 dark:hover:bg-amber-900 text-amber-900 dark:text-amber-200"
                :class="q.control.id === currentQuestion?.control.id ? 'font-semibold' : ''"
                data-testid="flagged-item"
                @click="goToControl(q.control.id)"
              >
                <span class="font-medium">{{ q.control.code }}</span>
                <span class="block truncate text-amber-700 dark:text-amber-400">{{
                  q.control.description
                }}</span>
              </button>
            </li>
          </ul>
        </div>
        <nav class="space-y-1">
          <div v-for="(func, fi) in catalogFunctions" :key="func.id">
            <button
              class="w-full flex items-center justify-between py-2 text-left gap-2"
              @click="toggleFunction(func.id)"
            >
              <span class="text-sm font-semibold text-slate-800 dark:text-slate-100 truncate"
                >{{ fi + 1 }}. {{ func.name }}</span
              >
              <span class="flex items-center gap-1.5 shrink-0">
                <span class="text-xs font-medium text-slate-500 dark:text-slate-400">{{
                  functionProgressLabel(func.id)
                }}</span>
                <ChevronDownIcon
                  :class="[
                    'w-4 h-4 text-slate-500 transition-transform shrink-0 dark:text-slate-400',
                    expandedFunctions.has(func.id) ? 'rotate-180' : '',
                  ]"
                />
              </span>
            </button>

            <div
              v-if="expandedFunctions.has(func.id)"
              class="pl-2 ml-1 border-l border-slate-100 space-y-2 pb-2 dark:border-slate-700"
            >
              <div v-for="(cat, ci) in func.categories" :key="cat.id">
                <p class="text-xs font-medium text-slate-500 dark:text-slate-400 px-2 mt-2 mb-1">
                  {{ fi + 1 }}.{{ ci + 1 }} {{ cat.name }}
                </p>
                <button
                  v-for="(sub, si) in cat.subcategories"
                  :key="sub.id"
                  class="w-full flex items-center gap-2 px-2 py-1.5 rounded-lg text-left text-sm transition-colors"
                  :class="
                    isCurrentSubcategory(sub.id)
                      ? 'bg-blue-50 text-blue-700 font-medium dark:bg-blue-950 dark:text-blue-300'
                      : 'text-slate-600 dark:text-slate-300 hover:bg-slate-50 dark:hover:bg-slate-700'
                  "
                  @click="goToSubcategory(sub.id)"
                >
                  <span class="w-2 h-2 rounded-full shrink-0" :class="dotClass(sub)" />
                  <span class="truncate"
                    >{{ fi + 1 }}.{{ ci + 1 }}.{{ si + 1 }} {{ sub.name }}</span
                  >
                </button>
              </div>
            </div>
          </div>
        </nav>
      </aside>

      <!-- Panel de pregunta -->
      <div class="space-y-4 min-w-0">
        <div
          class="bg-white dark:bg-slate-800 rounded-xl border border-slate-200 dark:border-slate-700 p-5"
        >
          <div class="flex items-center justify-between mb-2">
            <span class="text-sm font-medium text-slate-700 dark:text-slate-200"
              >Progreso general del plan</span
            >
            <span class="text-lg font-bold text-slate-900 dark:text-white">{{ progressPct }}%</span>
          </div>
          <div class="w-full h-2.5 bg-slate-100 dark:bg-slate-700 rounded-full overflow-hidden">
            <div
              class="h-full bg-blue-600 rounded-full transition-all duration-300"
              :style="{ width: progressPct + '%' }"
            />
          </div>
          <p class="text-xs text-slate-500 dark:text-slate-400 mt-1.5">
            {{ answeredCount }} de {{ totalQuestions }} preguntas respondidas
            <span v-if="remainingCount > 0">· faltan {{ remainingCount }}</span>
          </p>
          <div class="flex items-center justify-between gap-3 mt-3">
            <div class="flex items-center gap-1 text-xs min-w-0 overflow-hidden">
              <span class="text-slate-500 truncate dark:text-slate-400">{{
                currentQuestion.func.name
              }}</span>
              <ChevronRightIcon class="w-3 h-3 text-slate-300 shrink-0" />
              <span class="text-slate-500 truncate dark:text-slate-400">{{
                currentQuestion.category.name
              }}</span>
              <ChevronRightIcon class="w-3 h-3 text-slate-300 shrink-0" />
              <span class="text-slate-700 dark:text-slate-200 font-medium truncate">{{
                currentQuestion.subcategory.name
              }}</span>
            </div>
            <span class="text-xs text-slate-500 dark:text-slate-400 shrink-0">
              Pregunta {{ posInSubcategory }} de {{ totalInSubcategory }}
            </span>
          </div>
        </div>

        <div
          class="bg-white dark:bg-slate-800 rounded-xl border border-slate-200 dark:border-slate-700 p-6"
        >
          <div class="flex items-start justify-between gap-3 mb-1">
            <div class="flex items-center gap-2">
              <span
                class="shrink-0 text-xs font-semibold px-2 py-0.5 rounded-full"
                :class="LEVEL_BADGE[currentQuestion.control.targetLevel]"
              >
                Nivel {{ currentQuestion.control.targetLevel }}
              </span>
              <span class="text-xs text-slate-500 dark:text-slate-400">{{
                currentQuestion.control.code
              }}</span>
            </div>
            <button
              class="shrink-0 flex items-center gap-1.5 px-3 py-1.5 rounded-lg border text-xs font-medium transition-colors disabled:opacity-50 disabled:cursor-not-allowed"
              :class="
                isFlagged
                  ? 'bg-amber-50 border-amber-300 text-amber-700 dark:bg-amber-950 dark:text-amber-300 dark:border-amber-700'
                  : 'bg-white dark:bg-slate-800 border-slate-300 dark:border-slate-600 text-slate-600 dark:text-slate-300 hover:bg-slate-50 dark:hover:bg-slate-700'
              "
              :disabled="!canFlag"
              :title="canFlag ? undefined : lockedReason"
              data-testid="flag-control"
              @click="toggleFlag"
            >
              <BookmarkIconSolid v-if="isFlagged" class="w-4 h-4" />
              <BookmarkIcon v-else class="w-4 h-4" />
              Marcar para revisar
            </button>
          </div>
          <p
            v-if="isFlagged && currentFlagAuthor"
            class="text-xs text-amber-700 dark:text-amber-400 mt-1"
            data-testid="flag-author"
          >
            Marcada para revisar por {{ currentFlagAuthor }}
          </p>
          <h3 class="text-lg font-bold text-slate-900 dark:text-white mt-2">
            {{ currentQuestion.control.description }}
          </h3>
          <div v-if="currentQuestion.control.guide" class="mt-3 flex justify-end">
            <button
              type="button"
              class="group inline-flex items-center gap-3 rounded-xl border border-blue-200 bg-blue-50 px-3 py-2 text-left transition-colors hover:bg-blue-100 focus:outline-none focus:ring-2 focus:ring-blue-500 focus:ring-offset-2 dark:border-blue-900 dark:bg-blue-950/40 dark:hover:bg-blue-950"
              data-testid="open-control-guide"
              @click="guideOpen = true"
            >
              <span
                class="flex h-8 w-8 shrink-0 items-center justify-center rounded-full bg-blue-100 text-blue-600 dark:bg-blue-900 dark:text-blue-300"
              >
                <LightBulbIcon class="w-4 h-4" />
              </span>
              <span>
                <span class="block text-sm font-semibold text-blue-700 dark:text-blue-300">
                  Guía del control
                </span>
                <span class="block text-xs text-blue-600/80 dark:text-blue-400/80">
                  Interpretación, ejemplo y evidencia
                </span>
              </span>
              <ChevronRightIcon
                class="h-4 w-4 text-blue-400 transition-transform group-hover:translate-x-0.5"
              />
            </button>
          </div>
          <ControlGuideModal
            v-if="currentQuestion.control.guide"
            v-model="guideOpen"
            :code="currentQuestion.control.code"
            :description="currentQuestion.control.description"
            :guide="currentQuestion.control.guide"
          />
          <p
            v-if="currentQuestion.requirement.description"
            class="text-sm text-slate-500 dark:text-slate-400 mt-1 mb-5"
          >
            Requisito {{ currentQuestion.requirement.code }} —
            {{ currentQuestion.requirement.description }}
          </p>
          <p v-else class="mb-5" />

          <div
            v-if="isAutoFailed(currentQuestion)"
            class="rounded-xl border border-amber-200 bg-amber-50 p-4 text-sm text-amber-800 dark:bg-amber-950 dark:text-amber-300 dark:border-amber-800"
          >
            No se pregunta: el Requisito {{ currentQuestion.requirement.code }} ya no puede alcanzar
            el nivel {{ currentQuestion.control.targetLevel }} porque no cumplió un control de nivel
            {{ requirementFailedLevel.get(currentQuestion.requirement.id) }}. Queda registrado como
            "No cumple" automáticamente.
          </div>
          <div v-else class="grid grid-cols-1 sm:grid-cols-2 gap-3">
            <button
              role="radio"
              :aria-checked="currentAnswer === true"
              :disabled="!canAnswer"
              class="flex items-center gap-3 p-4 rounded-xl border-2 text-left transition-colors disabled:cursor-not-allowed disabled:opacity-60"
              :class="
                currentAnswer === true
                  ? 'bg-emerald-50 border-emerald-500 ring-2 ring-emerald-300 dark:bg-emerald-950'
                  : 'bg-white dark:bg-slate-800 border-slate-200 dark:border-slate-700 hover:border-emerald-300'
              "
              @click="selectCompliant(true)"
            >
              <CheckCircleIcon
                class="w-6 h-6 shrink-0"
                :class="
                  currentAnswer === true
                    ? 'text-emerald-700 dark:text-emerald-400'
                    : 'text-slate-300'
                "
              />
              <span class="font-semibold text-slate-900 dark:text-white">Cumple</span>
            </button>
            <button
              role="radio"
              :aria-checked="currentAnswer === false"
              :disabled="!canAnswer"
              class="flex items-center gap-3 p-4 rounded-xl border-2 text-left transition-colors disabled:cursor-not-allowed disabled:opacity-60"
              :class="
                currentAnswer === false
                  ? 'bg-red-50 border-red-500 ring-2 ring-red-300 dark:bg-red-950'
                  : 'bg-white dark:bg-slate-800 border-slate-200 dark:border-slate-700 hover:border-red-300'
              "
              @click="selectCompliant(false)"
            >
              <XCircleIcon
                class="w-6 h-6 shrink-0"
                :class="
                  currentAnswer === false ? 'text-red-600 dark:text-red-400' : 'text-slate-300'
                "
              />
              <span class="font-semibold text-slate-900 dark:text-white">No cumple</span>
            </button>
          </div>

          <div class="mt-4">
            <p
              v-if="answersReadOnly && !currentObservations"
              class="text-xs text-slate-500 dark:text-slate-400"
            >
              El evaluador no dejó observaciones en este control.
            </p>
            <button
              v-else-if="!showObservations && !currentObservations"
              :disabled="!canAnswer"
              class="text-xs font-medium text-blue-600 hover:underline dark:text-blue-400 disabled:opacity-50 disabled:cursor-not-allowed disabled:no-underline"
              @click="showObservations = true"
            >
              + Agregar observación
            </button>
            <BaseTextarea
              v-else
              v-model="currentObservations"
              :label="answersReadOnly ? 'Observaciones del evaluador' : 'Observaciones (opcional)'"
              placeholder="Notas, evidencia disponible o contexto adicional"
              :rows="2"
              :disabled="!canAnswer"
            />
          </div>
          <OrgCommentList
            :model="orgComments"
            :target="{ controlId: currentQuestion.control.id }"
            :can-write="canWriteOrgComments"
            title="Comentarios del responsable sobre el control"
          />
        </div>

        <ControlEvidencePanel
          v-if="canManageEvidence"
          :evaluation-id="evaluationId"
          :control-id="currentQuestion.control.id"
          :control-code="currentQuestion.control.code"
          :compliant="canAttachEvidence"
          :editable="stateEditable"
        />

        <div
          class="bg-white dark:bg-slate-800 rounded-xl border border-slate-200 dark:border-slate-700 p-6"
          data-testid="subcategory-comment"
        >
          <BaseTextarea
            v-model="currentSubcategoryComment"
            :label="`Comentario de la subcategoría: ${currentQuestion.subcategory.name}`"
            placeholder="Comentario general sobre esta subcategoría (opcional)"
            :rows="3"
            :disabled="!canComment"
          />
          <OrgCommentList
            :model="orgComments"
            :target="{ subcategoryId: currentQuestion.subcategory.id }"
            :can-write="canWriteOrgComments"
            title="Comentarios del responsable sobre la subcategoría"
          />
        </div>

        <div class="flex items-center justify-between gap-3">
          <BaseButton variant="outline" :disabled="isFirst" @click="goPrev"> Anterior </BaseButton>
          <BaseButton
            variant="primary"
            :loading="saving"
            data-testid="next-or-finish"
            @click="isLast ? (canEdit ? finish() : backToEvaluation()) : goNext()"
          >
            {{
              isLast ? (canEdit ? 'Guardar y Finalizar' : 'Volver a la evaluación') : 'Siguiente'
            }}
          </BaseButton>
        </div>
      </div>
    </div>
    <!-- Último hijo: así `space-y` no le agrega margen y queda pegado a la esquina. -->
    <IdleCountdown />
  </div>
</template>

<script setup lang="ts">
  import { ref, reactive, computed, onMounted } from 'vue';
  import { useRoute, useRouter, onBeforeRouteLeave } from 'vue-router';
  import { useEvaluationsStore } from '@/stores/evaluations';
  import { useAuthStore } from '@/stores/auth';
  import { useEvaluationAutosave } from '@/composables/useEvaluationAutosave';
  import type { PendingConflict, SaveStatus } from '@/composables/useEvaluationAutosave';
  import type { LocalResponse } from '@/utils/evaluationDraft';
  import { catalogService } from '@/services/resources';
  import { useNotification } from '@/composables/useUtils';
  import { getErrorMessage, formatDateTime } from '@/utils/helpers';
  import {
    canFlagControls,
    hasReadOnlyAnswers,
    isSelfAssessmentEditable,
    selfAssessmentLockedReason,
  } from '@/utils/evaluationRules';
  import { pickEntryIndex } from '@/utils/evaluationNav';
  import BaseButton from '@/components/common/BaseButton.vue';
  import BaseTextarea from '@/components/common/BaseTextarea.vue';
  import ControlGuideModal from '@/components/evaluations/ControlGuideModal.vue';
  import IdleCountdown from '@/components/session/IdleCountdown.vue';
  import ControlEvidencePanel from '@/components/evaluations/ControlEvidencePanel.vue';
  import OrgCommentList from '@/components/evaluations/OrgCommentList.vue';
  import { useOrgComments } from '@/composables/useOrgComments';
  import {
    ArrowLeftIcon,
    ChevronDownIcon,
    ChevronRightIcon,
    BookmarkIcon,
    LightBulbIcon,
    CheckCircleIcon,
    XCircleIcon,
  } from '@heroicons/vue/24/outline';
  import { BookmarkIcon as BookmarkIconSolid } from '@heroicons/vue/24/solid';
  import type {
    Evaluation,
    MaturityFunction,
    MaturityCategory,
    MaturitySubcategory,
    MaturityRequirement,
    MaturityControl,
    MaturityCatalog,
    ResponseState,
  } from '@/types';

  interface FlatQuestion {
    func: MaturityFunction;
    category: MaturityCategory;
    subcategory: MaturitySubcategory;
    requirement: MaturityRequirement;
    control: MaturityControl;
  }

  // Cada control es un ítem de checklist (cumple / no cumple) dentro de un Requisito graduado
  // por nivel 1-4 -- el badge sólo indica a qué nivel pertenece, no se autoevalúa 1-5 por
  // control (ver EvaluationService.calculateMaturity en el backend para el cálculo acumulativo).
  const LEVEL_BADGE: Record<number, string> = {
    1: 'bg-red-100 text-red-700 dark:bg-red-900 dark:text-red-300',
    2: 'bg-orange-100 text-orange-700 dark:bg-orange-900 dark:text-orange-300',
    3: 'bg-yellow-100 text-yellow-700 dark:bg-yellow-900 dark:text-yellow-300',
    4: 'bg-emerald-100 text-emerald-700 dark:bg-emerald-900 dark:text-emerald-300',
  };

  const SAVE_STATUS: Record<SaveStatus, { label: string; classes: string }> = {
    saved: { label: 'Guardado', classes: 'text-emerald-700 dark:text-emerald-400' },
    pending: { label: 'Cambios sin guardar', classes: 'text-slate-600 dark:text-slate-300' },
    saving: { label: 'Guardando…', classes: 'text-slate-600 dark:text-slate-300' },
    offline: {
      label: 'Sin conexión: los cambios quedan en este navegador',
      classes: 'text-amber-700 dark:text-amber-400',
    },
    error: { label: 'No se pudo guardar', classes: 'text-red-700 dark:text-red-400' },
    conflict: { label: 'Hay conflictos por resolver', classes: 'text-red-700 dark:text-red-400' },
    localOnly: {
      label: 'Hay observaciones sin respuesta, solo en este navegador',
      classes: 'text-amber-700 dark:text-amber-400',
    },
  };

  const route = useRoute();
  const router = useRouter();
  const store = useEvaluationsStore();
  const notification = useNotification();

  const evaluationId = route.params.id as string;
  const loading = ref(true);
  const saving = ref(false);
  const evaluation = ref<Evaluation | null>(null);
  const catalogFunctions = ref<MaturityFunction[]>([]);
  const expandedFunctions = ref<Set<string>>(new Set());
  const currentIndex = ref(0);
  const flaggedControls = ref<Set<string>>(new Set());
  // Quien puso cada marca (la ven el resto de los roles de la evaluación, no solo quien la puso).
  const flagAuthors = reactive<Record<string, string>>({});
  const showObservations = ref(false);

  const responseMap = reactive<Record<string, LocalResponse>>({});

  // Un Requisito (y sus Controles) puede pertenecer a varias Subcategorias -- aparece una vez por
  // cada una en el arbol del catalogo, pero cada Control se pregunta una sola vez en la secuencia
  // (se responde una unica vez sin importar cuantas Subcategorias comparten ese Requisito).
  const flatQuestions = computed<FlatQuestion[]>(() => {
    const out: FlatQuestion[] = [];
    const seenControlIds = new Set<string>();
    for (const func of catalogFunctions.value) {
      for (const category of func.categories) {
        for (const subcategory of category.subcategories) {
          for (const requirement of subcategory.requirements) {
            for (const control of requirement.controls) {
              if (seenControlIds.has(control.id)) continue;
              seenControlIds.add(control.id);
              out.push({ func, category, subcategory, requirement, control });
            }
          }
        }
      }
    }
    return out;
  });

  const guideOpen = ref(false);

  const currentQuestion = computed(
    () => flatQuestions.value[currentIndex.value] ?? flatQuestions.value[0],
  );

  // Modelo acumulativo (ver EvaluationService.calculateMaturity en el backend): un Requisito no
  // puede alcanzar ningún nivel superior al primero que tenga un control marcado "No cumple". Se
  // calcula por Requisito, no por Subcategoría -- un mismo Requisito puede pertenecer a varias.
  const requirementFailedLevel = computed(() => {
    const map = new Map<string, number>();
    for (const q of flatQuestions.value) {
      const r = responseMap[q.control.id];
      if (r?.answered && r.compliant === false) {
        const current = map.get(q.requirement.id);
        if (current === undefined || q.control.targetLevel < current) {
          map.set(q.requirement.id, q.control.targetLevel);
        }
      }
    }
    return map;
  });

  // Los controles de nivel SUPERIOR al primero incumplido de su Requisito ya no pueden aportar
  // nada al cálculo (el backend corta ahí igual): se saltean en el cuestionario y quedan en
  // "No cumple" automáticamente sin volver a preguntarlos. Los del MISMO nivel que el que falló sí
  // se siguen preguntando -- el nivel ya está perdido, pero completan el detalle del Requisito.
  function isControlAutoFailed(requirementId: string, targetLevel: number): boolean {
    const failedLevel = requirementFailedLevel.value.get(requirementId);
    return failedLevel !== undefined && targetLevel > failedLevel;
  }

  function isAutoFailed(q: FlatQuestion | undefined): boolean {
    if (!q) return false;
    return isControlAutoFailed(q.requirement.id, q.control.targetLevel);
  }

  function isEffectivelyAnswered(q: FlatQuestion): boolean {
    return !!responseMap[q.control.id]?.answered || isAutoFailed(q);
  }

  const isFirst = computed(() => {
    for (let i = currentIndex.value - 1; i >= 0; i--) {
      if (!isAutoFailed(flatQuestions.value[i])) return false;
    }
    return true;
  });
  const isLast = computed(() => {
    for (let i = currentIndex.value + 1; i < flatQuestions.value.length; i++) {
      if (!isAutoFailed(flatQuestions.value[i])) return false;
    }
    return true;
  });

  // null = todavía sin responder; true/false = Cumple / No cumple.
  const currentAnswer = computed<boolean | null>(() => {
    const r = responseMap[currentQuestion.value?.control.id];
    return r?.answered ? r.compliant : null;
  });
  const isFlagged = computed(() => flaggedControls.value.has(currentQuestion.value?.control.id));
  const currentFlagAuthor = computed(() => flagAuthors[currentQuestion.value?.control.id] ?? '');
  // Conjunto de preguntas marcadas, en el orden del catálogo, para el panel lateral.
  const flaggedQuestions = computed(() =>
    flatQuestions.value.filter((q) => flaggedControls.value.has(q.control.id)),
  );

  // Comentario por subcategoria (RF-EVA-06).
  const subcategoryComments = reactive<Record<string, string>>({});
  const currentSubcategoryComment = computed({
    get: () => subcategoryComments[currentQuestion.value?.subcategory.id] || '',
    set: (value: string) => {
      subcategoryComments[currentQuestion.value.subcategory.id] = value;
    },
  });

  const currentObservations = computed({
    get: () => responseMap[currentQuestion.value?.control.id]?.observations || '',
    set: (value: string) => {
      const id = currentQuestion.value.control.id;
      if (!responseMap[id])
        responseMap[id] = { compliant: false, answered: false, observations: '' };
      responseMap[id].observations = value;
    },
  });

  const answeredCount = computed(
    () => flatQuestions.value.filter((q) => isEffectivelyAnswered(q)).length,
  );
  const totalQuestions = computed(() => flatQuestions.value.length);
  const remainingCount = computed(() => totalQuestions.value - answeredCount.value);

  const progressPct = computed(() => {
    if (totalQuestions.value === 0) return 0;
    return Math.round((answeredCount.value / totalQuestions.value) * 100);
  });

  // Avance por funcion (no solo el del plan completo de arriba): cuantas de sus preguntas ya
  // tienen respuesta, para mostrar junto al nombre de cada funcion en el navegador lateral.
  const progressByFunction = computed(() => {
    const byFunction = new Map<string, { answered: number; total: number }>();
    for (const q of flatQuestions.value) {
      const entry = byFunction.get(q.func.id) ?? { answered: 0, total: 0 };
      entry.total += 1;
      if (isEffectivelyAnswered(q)) entry.answered += 1;
      byFunction.set(q.func.id, entry);
    }
    return byFunction;
  });

  const questionsInCurrentSubcategory = computed(() =>
    flatQuestions.value.filter((q) => q.subcategory.id === currentQuestion.value?.subcategory.id),
  );
  const posInSubcategory = computed(
    () =>
      questionsInCurrentSubcategory.value.findIndex(
        (q) => q.control.id === currentQuestion.value?.control.id,
      ) + 1,
  );
  const totalInSubcategory = computed(() => questionsInCurrentSubcategory.value.length);

  function isCurrentSubcategory(subcategoryId: string): boolean {
    return currentQuestion.value?.subcategory.id === subcategoryId;
  }

  function isSubcategoryComplete(subcategory: MaturitySubcategory): boolean {
    return subcategory.requirements.every((req) =>
      req.controls.every(
        (c) => !!responseMap[c.id]?.answered || isControlAutoFailed(req.id, c.targetLevel),
      ),
    );
  }

  function dotClass(subcategory: MaturitySubcategory): string {
    if (isCurrentSubcategory(subcategory.id)) return 'bg-blue-600';
    if (isSubcategoryComplete(subcategory)) return 'bg-emerald-500';
    return 'bg-white dark:bg-slate-800 border border-slate-300 dark:border-slate-600';
  }

  function functionProgressLabel(functionId: string): string {
    const entry = progressByFunction.value.get(functionId);
    if (!entry) return '';
    return `${entry.answered}/${entry.total}`;
  }

  function toggleFunction(id: string) {
    const next = new Set(expandedFunctions.value);
    if (next.has(id)) next.delete(id);
    else next.add(id);
    expandedFunctions.value = next;
  }

  function findSubcategoryById(subcategoryId: string): MaturitySubcategory | undefined {
    for (const func of catalogFunctions.value) {
      for (const category of func.categories) {
        const found = category.subcategories.find((s) => s.id === subcategoryId);
        if (found) return found;
      }
    }
    return undefined;
  }

  function goToSubcategory(subcategoryId: string) {
    // Si esta Subcategoria comparte TODOS sus controles con otra (mismo Requisito enlazado a
    // varias Subcategorias), esos controles ya aparecen en flatQuestions con la etiqueta de la
    // OTRA Subcategoria (la primera que los recorrio) -- buscar por control.id en vez de por
    // subcategory.id evita que el click quede "muerto" en ese caso.
    const subcategory = findSubcategoryById(subcategoryId);
    if (!subcategory) return;
    const controlIds = new Set(
      subcategory.requirements.flatMap((req) => req.controls.map((c) => c.id)),
    );
    // Va al primer control sin responder (punto blanco); si ya están todos respondidos (punto
    // verde), al primero de la Subcategoría -- ver pickEntryIndex.
    const candidates = flatQuestions.value.filter((q) => controlIds.has(q.control.id));
    const pick = pickEntryIndex(candidates, isEffectivelyAnswered, isAutoFailed);
    const idx = pick >= 0 ? flatQuestions.value.indexOf(candidates[pick]) : -1;
    if (idx >= 0) {
      currentIndex.value = idx;
      showObservations.value = false;
    }
  }

  // Responder, comentar y guardar solo se admiten mientras se está respondiendo (Borrador, En curso,
  // Devuelta); marcar controles también durante la auditoría. Mismas reglas que el backend. Mientras
  // la evaluación no cargó no se bloquea nada.
  const authStore = useAuthStore();
  const answersReadOnly = computed(() => hasReadOnlyAnswers(authStore.roles));
  const stateEditable = computed(() => isSelfAssessmentEditable(evaluation.value?.status));
  // Respuestas y comentarios del evaluador: además del estado, depende del rol.
  const canEdit = computed(() => !answersReadOnly.value && stateEditable.value);
  const canFlag = computed(() => canFlagControls(evaluation.value?.status));
  const lockedReason = computed(() => selfAssessmentLockedReason(evaluation.value?.status));

  // Guardado: automático y manual, respaldo local y conflictos (ver useEvaluationAutosave).
  const autosave = useEvaluationAutosave({
    evaluationId,
    // Con las respuestas en solo lectura no hay respaldo local ni nada que enviar.
    userId: () => (answersReadOnly.value ? undefined : authStore.user?.id || undefined),
    responses: responseMap,
    comments: subcategoryComments,
    autoFailedIds: () => flatQuestions.value.filter(isAutoFailed).map((q) => q.control.id),
    canEdit: () => canEdit.value,
    send: (request) => store.saveProgress(evaluationId, request),
  });
  onBeforeRouteLeave(() => autosave.confirmLeave());

  // Lo que está en conflicto no se edita hasta elegir qué versión queda.
  const canAnswer = computed(
    () => canEdit.value && !autosave.hasConflict('response', currentQuestion.value?.control.id),
  );
  const canComment = computed(
    () => canEdit.value && !autosave.hasConflict('comment', currentQuestion.value?.subcategory.id),
  );

  // Comentarios propios del Responsable de Organización: los ve cualquiera de la evaluación.
  const orgComments = useOrgComments(evaluationId, () => authStore.user?.id || undefined);
  const canWriteOrgComments = computed(
    () => authStore.hasRole('ORG_RESPONSIBLE') && stateEditable.value,
  );

  // Mismos roles que la carga de evidencias en EvidenceController.
  const canManageEvidence = computed(() =>
    authStore.hasAnyRole('PRISMA_ADMIN', 'INTERNAL_EVALUATOR', 'ORG_RESPONSIBLE'),
  );
  const canAttachEvidence = computed(
    () =>
      currentAnswer.value === true &&
      !isAutoFailed(currentQuestion.value) &&
      autosave.isSavedCompliant(currentQuestion.value.control.id),
  );

  function controlCode(controlId: string): string {
    return flatQuestions.value.find((x) => x.control.id === controlId)?.control.code ?? '';
  }

  function conflictTitle(c: PendingConflict): string {
    if (c.kind === 'response') return `Control ${controlCode(c.id)}`;
    return `Comentario de la subcategoría ${findSubcategoryById(c.id)?.name ?? ''}`;
  }

  function describeValue(c: PendingConflict, side: 'mine' | 'theirs'): string {
    if (c.kind === 'comment') return c[side] || 'sin comentario';
    const value: ResponseState = c[side];
    const answer = !value.answered ? 'sin respuesta' : value.compliant ? 'Cumple' : 'No cumple';
    return value.observations ? `${answer}, con la observación «${value.observations}»` : answer;
  }

  function goToConflict(c: PendingConflict) {
    if (c.kind === 'response') goToControl(c.id);
    else goToSubcategory(c.id);
  }

  function backToEvaluation() {
    router.push(`/evaluations/${evaluationId}`);
  }

  function selectCompliant(value: boolean) {
    if (!canAnswer.value) return;
    const id = currentQuestion.value.control.id;
    if (!responseMap[id]) responseMap[id] = { compliant: false, answered: false, observations: '' };
    responseMap[id].compliant = value;
    responseMap[id].answered = true;
  }

  // La marca se guarda en el momento: antes vivía solo en memoria y se perdía al recargar.
  async function toggleFlag() {
    if (!canFlag.value) return;
    const id = currentQuestion.value.control.id;
    const wasFlagged = flaggedControls.value.has(id);
    setFlagLocal(id, !wasFlagged);
    try {
      await store.setFlag(evaluationId, id, !wasFlagged);
    } catch (err) {
      setFlagLocal(id, wasFlagged);
      notification.error(getErrorMessage(err, 'No se pudo guardar la marca'));
    }
  }

  function setFlagLocal(controlId: string, flagged: boolean) {
    const next = new Set(flaggedControls.value);
    if (flagged) next.add(controlId);
    else {
      next.delete(controlId);
      delete flagAuthors[controlId];
    }
    flaggedControls.value = next;
  }

  // Salta directo a una pregunta (desde el panel de marcadas), sin pasar por la navegación
  // secuencial.
  function goToControl(controlId: string) {
    const idx = flatQuestions.value.findIndex((q) => q.control.id === controlId);
    if (idx < 0) return;
    currentIndex.value = idx;
    expandedFunctions.value.add(flatQuestions.value[idx].func.id);
    showObservations.value = false;
  }

  function goPrev() {
    let prev = currentIndex.value - 1;
    while (prev >= 0 && isAutoFailed(flatQuestions.value[prev])) {
      prev--;
    }
    if (prev >= 0) {
      currentIndex.value = prev;
      showObservations.value = false;
    }
  }

  function goNext() {
    let next = currentIndex.value + 1;
    while (next < flatQuestions.value.length && isAutoFailed(flatQuestions.value[next])) {
      next++;
    }
    if (next < flatQuestions.value.length) {
      currentIndex.value = next;
      showObservations.value = false;
    }
  }

  // «Guardar progreso»: envía lo pendiente y deja en la bitácora una entrada con todo lo cambiado
  // desde el guardado manual anterior. Devuelve true si no quedó nada sin guardar.
  async function persistProgress(): Promise<boolean> {
    saving.value = true;
    try {
      const result = await autosave.flush('MANUAL');
      if (!result.ok) {
        notification.error(
          result.offline
            ? 'Sin conexión: los cambios quedan en este navegador y se envían al volver la conexión'
            : getErrorMessage(result.error, 'Error al guardar las respuestas'),
        );
        return false;
      }
      if (autosave.conflicts.value.length > 0) {
        notification.error('Quedan cambios sin guardar por conflicto: elegí qué versión conservar');
        return false;
      }
      return true;
    } finally {
      saving.value = false;
    }
  }

  async function saveProgress() {
    if (!canEdit.value || loading.value) return;
    const ok = await persistProgress();
    if (ok) notification.success('Progreso guardado correctamente');
  }

  async function finish() {
    if (!canEdit.value) return;
    const ok = await persistProgress();
    if (!ok) return;
    try {
      await store.calculateMaturity(evaluationId);
      notification.success('Respuestas guardadas y madurez calculada correctamente');
    } catch {
      // El calculo de madurez es best-effort acá: las respuestas ya se guardaron, así que no
      // bloqueamos la salida por esto -- se puede recalcular luego desde el detalle.
    }
    router.push(`/evaluations/${evaluationId}`);
  }

  onMounted(async () => {
    try {
      const [ev, responsesData, commentsData, flagsData] = await Promise.all([
        store.fetchEvaluation(evaluationId),
        store.fetchResponses(evaluationId),
        store.fetchSubcategoryComments(evaluationId),
        store.fetchFlags(evaluationId),
      ]);
      evaluation.value = ev;
      void orgComments.load(canWriteOrgComments.value);

      flaggedControls.value = new Set(flagsData.map((fl) => fl.controlId));
      flagsData.forEach((fl) => {
        if (fl.flaggedByName) flagAuthors[fl.controlId] = fl.flaggedByName;
      });

      // Antes esto estaba hardcodeado a la versión "5.0" sin importar qué versión tuviera la
      // evaluación en sí. Además, si la evaluación tiene un perfil comunitario asignado, el
      // árbol viene podado a solo esos controles -- el resto del catálogo no se responde.
      const { data: catalogData } = await catalogService.getByVersion(
        ev.catalogVersion || '5.0',
        ev.communityProfileId,
      );
      catalogFunctions.value = (catalogData as MaturityCatalog).functions || [];
      // Carga lo del servidor y, encima, lo que había quedado sin confirmar en este navegador.
      autosave.start(
        responsesData,
        commentsData,
        new Set(flatQuestions.value.map((q) => q.control.id)),
        new Set(
          catalogFunctions.value.flatMap((f) =>
            f.categories.flatMap((c) => c.subcategories.map((s) => s.id)),
          ),
        ),
      );
      if (catalogFunctions.value.length > 0) {
        expandedFunctions.value.add(catalogFunctions.value[0].id);
      }

      // Retomar en la primera pregunta sin responder, si existe alguna ya respondida.
      const firstUnanswered = flatQuestions.value.findIndex((q) => !isEffectivelyAnswered(q));
      if (firstUnanswered > 0) {
        currentIndex.value = firstUnanswered;
        const func = flatQuestions.value[firstUnanswered].func;
        expandedFunctions.value.add(func.id);
      }
    } catch (err) {
      console.error(err);
    } finally {
      loading.value = false;
    }
  });
</script>
