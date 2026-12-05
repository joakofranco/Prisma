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
        <h1 class="text-2xl font-bold text-slate-900 dark:text-white">
          {{ evaluation?.name ? `Auditoría — ${evaluation.name}` : 'Auditoría' }}
        </h1>
        <p class="text-sm text-slate-500 dark:text-slate-400 mt-1">
          <template v-if="evaluation">
            {{ evaluation.organizationName }} — Catálogo {{ evaluation.catalogVersion }}
          </template>
          <template v-else> Revisión y observaciones de la evaluación </template>
        </p>
      </div>
      <router-link
        :to="`/improvement/${evaluationId}`"
        class="inline-flex items-center gap-2 px-4 py-2 bg-emerald-700 text-white text-sm font-medium rounded-lg hover:bg-emerald-800"
      >
        <ArrowTrendingUpIcon class="w-4 h-4" /> Plan de Mejora
      </router-link>
    </div>

    <div v-if="loading" class="flex items-center justify-center py-12">
      <div class="animate-spin rounded-full h-8 w-8 border-b-2 border-blue-600" />
    </div>

    <template v-else>
      <EvaluationLifecycleStepper v-if="evaluation" :status="evaluation.status" />
      <BaseAlert v-if="auditConflict" variant="warning" data-testid="audit-conflict">
        <strong>{{ AUDIT_CONFLICT_REASON }}</strong> La auditoría la tiene que hacer otra persona.
        Lo que corresponde a la organización se consulta desde el detalle de la evaluación.
      </BaseAlert>
      <div
        v-if="!auditConflict"
        class="bg-white dark:bg-slate-800 rounded-xl border border-slate-200 dark:border-slate-700 p-6"
      >
        <div class="flex items-center gap-2 mb-1">
          <SparklesIcon class="w-5 h-5 text-indigo-600 dark:text-indigo-400" />
          <h3 class="text-lg font-semibold text-slate-900 dark:text-white">
            Asistente de IA — Evidencias por control
          </h3>
        </div>
        <p class="text-sm text-slate-500 dark:text-slate-400 mb-4">
          Busca en la evidencia cargada por esta organización los fragmentos que podrían respaldar
          cada control (documento, página y texto exacto), con su puntaje de relevancia.
          <strong>Aceptar una cita</strong> indica que el fragmento es relevante y respalda el
          control: lo pasa a «Validado» (podés cambiarlo en el dictamen). Si el fragmento sirve pero
          no alcanza, no lo rechaces: usá <strong>Registrar como observación</strong> y agregá tus
          notas. Rechazar una cita no cambia el dictamen.
        </p>

        <div
          v-if="globalEvidences.length > 0"
          class="mb-4 p-3 rounded-lg bg-indigo-50 border border-indigo-100 dark:bg-indigo-950 dark:border-indigo-900"
          data-testid="global-evidence"
        >
          <p class="text-sm font-medium text-indigo-900 dark:text-indigo-200">
            Evidencia sin control asignado
          </p>
          <p class="text-xs text-indigo-800 dark:text-indigo-300 mt-1">
            Sus fragmentos entran en las citas de <strong>cualquier</strong> control, marcados «Sin
            control asignado». La IA sugiere a qué controles podría pertenecer: aceptar una
            sugerencia <strong>no asigna</strong> el archivo, solo suma ese control a la lista para
            buscar sus citas.
          </p>
          <ul class="mt-2 space-y-2">
            <li
              v-for="ev in globalEvidences"
              :key="ev.id"
              class="text-xs text-slate-700 dark:text-slate-200"
              data-testid="global-evidence-item"
            >
              <span class="font-medium">{{ ev.fileName }}</span>
              <span class="text-slate-500 dark:text-slate-400"> · {{ indexLabel(ev) }}</span>
              <button
                v-if="canRetryClassification(ev)"
                type="button"
                class="ml-2 font-medium px-2 py-0.5 rounded border text-indigo-700 border-indigo-300 hover:bg-indigo-100 dark:text-indigo-300 dark:border-indigo-700 dark:hover:bg-indigo-900"
                title="Si la IA no llegó a sugerir controles (por ejemplo por un corte), pedila de nuevo"
                data-testid="retry-classification"
                @click="retryClassification(ev)"
              >
                Reintentar sugerencias
              </button>
              <div
                v-for="sug in visibleSuggestions(ev.id)"
                :key="sug.id"
                class="mt-1 ml-3 flex flex-wrap items-center gap-2"
                data-testid="suggestion"
              >
                <span>
                  Podría pertenecer a <strong>{{ sug.controlCode }}</strong> (confianza
                  {{ formatScore(sug.score) }})
                </span>
                <span
                  v-if="sug.calibrated !== true"
                  class="text-[11px] font-medium px-1.5 py-0.5 rounded bg-amber-100 text-amber-800 dark:bg-amber-950 dark:text-amber-300"
                  title="Todavía no hay un umbral calibrado con datos reales: el puntaje orienta, pero no garantiza que el control sea el correcto. Revisá el contenido antes de aceptar."
                  data-testid="suggestion-uncalibrated"
                >
                  Sin confianza calibrada
                </span>
                <template v-if="sug.status === 'PENDING' && canWriteObservations">
                  <button
                    type="button"
                    class="font-medium px-2 py-0.5 rounded border text-green-700 border-green-300 hover:bg-green-50 dark:text-green-400 dark:border-green-700 dark:hover:bg-green-950"
                    data-testid="accept-suggestion"
                    @click="decideSuggestion(sug, 'ACCEPTED')"
                  >
                    Aceptar
                  </button>
                  <button
                    type="button"
                    class="font-medium px-2 py-0.5 rounded border text-red-700 border-red-300 hover:bg-red-50 dark:text-red-400 dark:border-red-700 dark:hover:bg-red-950"
                    data-testid="reject-suggestion"
                    @click="decideSuggestion(sug, 'REJECTED')"
                  >
                    Rechazar
                  </button>
                </template>
                <span
                  v-else-if="sug.status === 'ACCEPTED'"
                  class="text-green-700 dark:text-green-400"
                  data-testid="suggestion-accepted"
                >
                  Aceptada: buscá sus citas abajo
                </span>
              </div>
            </li>
          </ul>
        </div>

        <div
          v-if="citationControls.length === 0 && globalEvidences.length === 0"
          class="text-center py-6 text-slate-500 dark:text-slate-400 text-sm"
        >
          Aún no hay evidencia cargada para esta evaluación.
        </div>

        <div v-else class="space-y-3">
          <div
            v-for="c in citationControls"
            :key="c.controlId"
            class="border border-slate-200 dark:border-slate-700 rounded-lg p-4"
          >
            <div class="flex items-center justify-between gap-3">
              <div class="min-w-0">
                <p class="text-sm font-medium text-slate-900 dark:text-white">{{ c.code }}</p>
                <p class="text-xs text-slate-500 dark:text-slate-400 truncate">
                  {{ c.description }}
                </p>
              </div>
              <BaseButton
                variant="secondary"
                :loading="searchingControlId === c.controlId"
                :disabled="!canWriteObservations"
                :title="
                  canWriteObservations
                    ? undefined
                    : 'La búsqueda de citas solo está disponible con la evaluación en auditoría'
                "
                data-testid="search-citations"
                @click="searchCitations(c)"
              >
                {{ citationsByControl[c.controlId] ? 'Actualizar' : 'Buscar citas' }}
              </BaseButton>
            </div>

            <p
              v-if="citationsError[c.controlId]"
              class="mt-3 text-xs text-amber-700 dark:text-amber-400"
              role="alert"
              data-testid="citations-ai-unavailable"
            >
              {{ citationsError[c.controlId] }}
            </p>

            <div v-if="citationsByControl[c.controlId]" class="mt-3 space-y-2">
              <p
                v-if="citationsByControl[c.controlId].length === 0"
                class="text-xs text-slate-500 dark:text-slate-400"
              >
                No se encontraron fragmentos relevantes en la evidencia cargada.
              </p>
              <div
                v-for="(cit, i) in citationsByControl[c.controlId]"
                :key="i"
                class="p-3 rounded-lg bg-slate-50 dark:bg-slate-900 border border-slate-100 dark:border-slate-700"
              >
                <div class="flex items-center justify-between gap-2">
                  <p class="text-xs font-medium text-slate-700 dark:text-slate-200 truncate">
                    {{ cit.fileName }} <span v-if="cit.location">· {{ cit.location }}</span>
                  </p>
                  <span class="flex items-center gap-2 shrink-0">
                    <span
                      v-if="cit.unassigned"
                      class="text-[11px] font-medium px-1.5 py-0.5 rounded bg-slate-200 text-slate-700 dark:bg-slate-700 dark:text-slate-200"
                      title="Viene de evidencia sin control asignado"
                      data-testid="citation-unassigned"
                    >
                      Sin control asignado
                    </span>
                    <span
                      v-if="isBestCitation(c.controlId, i)"
                      class="text-[11px] font-medium px-1.5 py-0.5 rounded bg-indigo-100 text-indigo-800 dark:bg-indigo-950 dark:text-indigo-300"
                      data-testid="best-citation"
                    >
                      Mejor coincidencia
                    </span>
                    <span
                      class="text-[11px] text-slate-500 dark:text-slate-400"
                      data-testid="citation-score"
                      title="Puntaje de relevancia de la búsqueda"
                    >
                      Relevancia {{ formatScore(cit.score) }}
                    </span>
                  </span>
                  <button
                    v-if="canViewDocument"
                    class="text-xs text-blue-600 hover:underline shrink-0 dark:text-blue-400"
                    @click="openDocument(cit)"
                  >
                    Ver documento
                  </button>
                </div>
                <p class="text-xs text-slate-600 dark:text-slate-300 mt-1">{{ cit.snippet }}</p>
                <div v-if="canWriteObservations" class="mt-2 flex flex-wrap items-center gap-3">
                  <button
                    type="button"
                    class="text-xs font-medium px-2 py-1 rounded border"
                    :class="
                      decisionOf(c, cit, i) === 'ACCEPTED'
                        ? 'bg-green-600 text-white border-green-600'
                        : 'text-green-700 border-green-300 hover:bg-green-50 dark:text-green-400 dark:border-green-700 dark:hover:bg-green-950'
                    "
                    :aria-pressed="decisionOf(c, cit, i) === 'ACCEPTED'"
                    title="El fragmento es relevante y respalda el control: lo pasa a Validado"
                    data-testid="accept-citation"
                    @click="decideCitation(c, cit, i, 'ACCEPTED')"
                  >
                    Aceptar cita
                  </button>
                  <button
                    type="button"
                    class="text-xs font-medium px-2 py-1 rounded border"
                    :class="
                      decisionOf(c, cit, i) === 'REJECTED'
                        ? 'bg-red-600 text-white border-red-600'
                        : 'text-red-700 border-red-300 hover:bg-red-50 dark:text-red-400 dark:border-red-700 dark:hover:bg-red-950'
                    "
                    :aria-pressed="decisionOf(c, cit, i) === 'REJECTED'"
                    title="El fragmento no sirve: no cambia el dictamen del control"
                    data-testid="reject-citation"
                    @click="decideCitation(c, cit, i, 'REJECTED')"
                  >
                    Rechazar cita
                  </button>
                  <button
                    type="button"
                    class="text-xs font-medium text-indigo-600 hover:underline dark:text-indigo-400"
                    title="Crea una observación de auditoría con el texto de la cita; no dictamina el control"
                    data-testid="register-observation"
                    @click="openObservationForCitation(c, cit)"
                  >
                    Registrar como observación
                  </button>
                </div>
                <div v-if="cit.citationId" class="mt-2">
                  <AiTraceButton
                    :load="
                      () =>
                        aiTraceService.getCitationTrace(evaluationId, c.controlId, cit.citationId!)
                    "
                  />
                </div>
              </div>
            </div>
          </div>
        </div>
      </div>

      <div
        v-if="flaggedAuditControls.length > 0"
        class="bg-amber-50 dark:bg-amber-950 rounded-xl border border-amber-200 dark:border-amber-800 p-6"
        data-testid="flagged-controls"
      >
        <h3 class="text-lg font-semibold text-amber-900 dark:text-amber-200 mb-1">
          Controles marcados para revisar ({{ flaggedAuditControls.length }})
        </h3>
        <p class="text-sm text-amber-800 dark:text-amber-300 mb-3">
          Los marcó el equipo que respondió la evaluación (o el propio auditor) para una segunda
          mirada.
        </p>
        <ul class="space-y-1.5">
          <li
            v-for="c in flaggedAuditControls"
            :key="c.id"
            class="text-sm text-amber-900 dark:text-amber-200"
            data-testid="flagged-control"
          >
            <span class="font-medium">{{ c.code }}</span> — {{ c.description }}
            <span v-if="flagAuthors[c.id]" class="text-xs text-amber-700 dark:text-amber-400">
              · marcado por {{ flagAuthors[c.id] }}
            </span>
          </li>
        </ul>
      </div>

      <AuditEvaluatorNotes
        v-if="!auditConflict"
        :model="evaluatorNotes"
        :catalog="verdictCatalog"
        :catalog-version="evaluation?.catalogVersion"
      />

      <AuditOrgComments
        v-if="!auditConflict"
        :model="orgComments"
        :catalog="verdictCatalog"
        :catalog-version="evaluation?.catalogVersion"
      />

      <div
        v-if="!auditConflict"
        class="bg-white dark:bg-slate-800 rounded-xl border border-slate-200 dark:border-slate-700 p-6"
        data-testid="verdict-section"
      >
        <h3 class="text-lg font-semibold text-slate-900 dark:text-white mb-1">
          Dictamen por control
        </h3>
        <p class="text-sm text-slate-500 dark:text-slate-400 mb-4">
          Marque cada control como Validado, No validado o Requiere más evidencia. Es el resultado
          de la revisión del control; las observaciones siguen siendo el registro de hallazgos.
          <span v-if="!canSetVerdict" class="block mt-1 text-amber-700 dark:text-amber-400">
            El dictamen se puede registrar solo mientras la evaluación está en auditoría.
          </span>
        </p>

        <div class="flex flex-wrap gap-2 mb-4 text-xs" data-testid="verdict-summary">
          <span class="px-2 py-1 rounded-full bg-emerald-100 text-emerald-700"
            >Validados: {{ verdictCounts.VALIDATED }}</span
          >
          <span class="px-2 py-1 rounded-full bg-red-100 text-red-700"
            >No validados: {{ verdictCounts.NOT_VALIDATED }}</span
          >
          <span class="px-2 py-1 rounded-full bg-amber-100 text-amber-700"
            >Requieren más evidencia: {{ verdictCounts.NEEDS_MORE_EVIDENCE }}</span
          >
          <span class="px-2 py-1 rounded-full bg-slate-100 text-slate-600"
            >Sin dictamen: {{ verdictCounts.NONE }}</span
          >
        </div>

        <div class="grid grid-cols-1 sm:grid-cols-2 gap-3 mb-4">
          <input
            v-model="verdictSearch"
            type="text"
            placeholder="Buscar por código o descripción"
            aria-label="Buscar control"
            class="w-full px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-500 text-sm bg-white dark:bg-slate-700 text-slate-900 dark:text-white"
          />
          <select
            v-model="verdictFilter"
            aria-label="Filtrar por dictamen"
            class="w-full px-3 py-2 rounded-lg border border-slate-300 dark:border-slate-500 text-sm bg-white dark:bg-slate-700 text-slate-900 dark:text-white"
          >
            <option v-for="o in verdictFilterOptions" :key="o.value" :value="o.value">
              {{ o.label }}
            </option>
          </select>
        </div>

        <div
          v-if="filteredVerdictControls.length === 0"
          class="text-center py-6 text-slate-500 dark:text-slate-400 text-sm"
        >
          No hay controles que coincidan.
        </div>
        <div v-else class="space-y-2">
          <div
            v-for="c in visibleVerdictControls"
            :key="c.id"
            class="flex flex-wrap items-center justify-between gap-3 border border-slate-200 dark:border-slate-700 rounded-lg p-3"
            data-testid="verdict-row"
          >
            <div class="min-w-0 flex-1">
              <p class="text-sm font-medium text-slate-900 dark:text-white">{{ c.code }}</p>
              <p class="text-xs text-slate-500 dark:text-slate-400 truncate">
                {{ c.description }}
              </p>
              <p
                v-if="verdictSources[c.id]"
                class="flex items-center gap-2 text-xs text-green-700 dark:text-green-400"
              >
                <span class="truncate" data-testid="verdict-source"
                  >Validado por cita ({{ citationLabel(verdictSources[c.id]!) }})</span
                >
                <button
                  v-if="canSetVerdict"
                  type="button"
                  class="shrink-0 underline hover:no-underline"
                  title="Quita el dictamen y deja la cita sin decidir"
                  data-testid="undo-verdict"
                  @click="undoVerdict(c.id)"
                >
                  Deshacer
                </button>
              </p>
            </div>
            <select
              :value="verdicts[c.id] ?? ''"
              :disabled="!canSetVerdict || savingVerdictId === c.id"
              :aria-label="`Dictamen de ${c.code}`"
              class="shrink-0 px-2 py-1.5 rounded-lg border border-slate-300 dark:border-slate-500 text-sm bg-white dark:bg-slate-700 text-slate-900 dark:text-white disabled:opacity-60"
              @change="setVerdict(c.id, ($event.target as HTMLSelectElement).value)"
            >
              <option value="" disabled>Sin dictamen</option>
              <option v-for="o in VERDICT_OPTIONS" :key="o.value" :value="o.value">
                {{ o.label }}
              </option>
            </select>
            <details
              v-if="controlsWithEvaluatorNote.has(c.id)"
              class="min-w-0 basis-full"
              data-testid="verdict-evaluator-notes"
            >
              <summary class="cursor-pointer text-xs font-medium text-blue-700 dark:text-blue-300">
                Observación del Evaluador
                <span class="sr-only">sobre {{ c.code }}</span>
              </summary>
              <div class="max-h-64 overflow-y-auto">
                <EvaluatorNoteList :notes="evaluatorNotes.of({ controlId: c.id })" />
              </div>
            </details>
            <details
              v-if="commentsPerControl.get(c.id)"
              class="min-w-0 basis-full"
              data-testid="verdict-org-comments"
            >
              <summary class="cursor-pointer text-xs font-medium text-blue-700 dark:text-blue-300">
                Comentarios del responsable ({{ commentsPerControl.get(c.id) }})
                <span class="sr-only">sobre {{ c.code }}</span>
              </summary>
              <div class="max-h-64 overflow-y-auto">
                <OrgCommentList
                  :model="orgComments"
                  :target="{ controlId: c.id }"
                  title=""
                  :can-write="false"
                  embedded
                />
              </div>
            </details>
          </div>
          <button
            v-if="visibleVerdictControls.length < filteredVerdictControls.length"
            class="text-xs font-medium text-blue-600 hover:underline dark:text-blue-400"
            @click="verdictLimit += 25"
          >
            Mostrar más ({{ filteredVerdictControls.length - visibleVerdictControls.length }}
            restantes)
          </button>
        </div>
      </div>

      <div
        v-if="!auditConflict"
        class="bg-white dark:bg-slate-800 rounded-xl border border-slate-200 dark:border-slate-700 p-6"
      >
        <div class="flex items-center justify-between mb-1 gap-3">
          <h3 class="text-lg font-semibold text-slate-900 dark:text-white">Observaciones</h3>
          <BaseButton v-if="canWriteObservations" variant="primary" @click="openCreateModal()">
            <PlusIcon class="w-4 h-4" />
            Nueva Observación
          </BaseButton>
        </div>
        <p
          v-if="evaluation && !canWriteObservations"
          class="mb-4 text-xs text-amber-700 dark:text-amber-400"
          data-testid="observations-locked"
        >
          Las observaciones solo se pueden registrar o modificar mientras la evaluación está en
          auditoría.
        </p>

        <!-- Estampa del auditor: quién trabajó esta auditoría, según los autores reales de las
        observaciones registradas (no "quién está habilitado para auditar" -- eso es la columna
        "Auditor asignado" de /evaluations, ver EvaluationDto.assignedAuditorNames). -->
        <div
          v-if="auditStampNames.length > 0"
          class="flex items-center gap-2 mb-4 text-xs text-slate-500 dark:text-slate-400"
        >
          <CheckBadgeIcon class="w-4 h-4 text-indigo-500 shrink-0" />
          <span>
            Auditoría realizada por
            <span class="font-medium text-slate-700 dark:text-slate-200">{{
              auditStampNames.join(', ')
            }}</span>
          </span>
        </div>

        <div
          v-if="observations.length === 0"
          class="text-center py-8 text-slate-500 dark:text-slate-400"
        >
          No hay observaciones registradas
        </div>

        <div v-else class="space-y-3">
          <div
            v-for="obs in observations"
            :key="obs.id"
            class="p-4 rounded-lg border"
            :class="obsTypeClass(obs.type)"
          >
            <div class="flex items-start justify-between">
              <div class="flex-1">
                <div class="flex items-center gap-2 mb-1">
                  <span :class="['text-xs font-semibold uppercase', obsTypeTextClass(obs.type)]">{{
                    obsTypeLabel(obs.type)
                  }}</span>
                  <span :class="['text-xs px-2 py-0.5 rounded-full', obsStatusClass(obs.status)]">{{
                    obsStatusLabel(obs.status)
                  }}</span>
                  <span
                    v-if="obs.subcategoryId && subcategoryById.get(obs.subcategoryId)"
                    class="text-xs px-2 py-0.5 rounded-full bg-slate-100 dark:bg-slate-700 text-slate-600 dark:text-slate-300"
                  >
                    {{ subcategoryById.get(obs.subcategoryId)!.code }}
                  </span>
                </div>
                <p class="text-sm text-slate-700 dark:text-slate-200">
                  {{ obs.description }}
                </p>
                <p
                  v-if="obs.evidenceId"
                  class="text-xs text-slate-600 mt-1 dark:text-slate-300"
                  data-testid="observation-evidence"
                >
                  Documento citado: {{ obs.evidenceFileName ?? 'evidencia' }}
                  <button
                    v-if="canViewDocument"
                    type="button"
                    class="ml-1 text-blue-600 hover:underline dark:text-blue-400"
                    data-testid="observation-open-document"
                    @click="
                      openDocument({ evidenceId: obs.evidenceId, location: observationPage(obs) })
                    "
                  >
                    Ver documento
                  </button>
                </p>
                <p class="text-xs text-slate-500 mt-2 dark:text-slate-400">
                  {{ formatDate(obs.createdAt) }}
                  <span v-if="obs.createdByName"> — Registrada por {{ obs.createdByName }}</span>
                </p>
                <div class="mt-2">
                  <AiTraceButton :load="() => aiTraceService.getObservationTrace(obs.id)" />
                </div>
              </div>
              <div v-if="canWriteObservations" class="flex gap-1 shrink-0">
                <button
                  class="p-1.5 rounded-lg hover:bg-slate-100 text-slate-500 hover:text-slate-700 dark:hover:bg-slate-700 dark:hover:text-slate-200 dark:text-slate-400"
                  title="Editar observación"
                  data-testid="edit-observation"
                  @click="openEditModal(obs)"
                >
                  <PencilIcon class="w-4 h-4" />
                </button>
                <button
                  v-if="obs.status === 'OPEN'"
                  class="p-1.5 rounded-lg hover:bg-blue-50 text-slate-500 hover:text-blue-600 dark:hover:bg-blue-950 dark:hover:text-blue-300 dark:text-slate-400"
                  title="Marcar en progreso"
                  @click="updateObservationStatus(obs.id, 'IN_PROGRESS')"
                >
                  <PlayIcon class="w-4 h-4" />
                </button>
                <button
                  v-if="obs.status === 'IN_PROGRESS'"
                  class="p-1.5 rounded-lg hover:bg-emerald-50 text-slate-500 hover:text-emerald-700 dark:hover:bg-emerald-950 dark:hover:text-emerald-300 dark:text-slate-400"
                  title="Marcar resuelta"
                  @click="updateObservationStatus(obs.id, 'RESOLVED')"
                >
                  <CheckIcon class="w-4 h-4" />
                </button>
              </div>
            </div>
          </div>
        </div>
      </div>
    </template>

    <BaseModal
      v-model="showCreateModal"
      :title="editingObservation ? 'Editar Observación' : 'Nueva Observación'"
      size="lg"
    >
      <form class="space-y-4" @submit.prevent="handleSubmitObservation">
        <BaseSelect v-model="newObs.type" label="Tipo" :options="obsTypeOptions" required />
        <BaseSelect
          v-if="!editingObservation && subcategoryOptions.length > 1"
          v-model="newObs.subcategoryId"
          label="Subcategoría"
          :options="subcategoryOptions"
        />
        <BaseTextarea
          v-model="newObs.description"
          label="Descripción"
          placeholder="Describa la observación"
          :rows="4"
          :error="obsError"
          required
        />
      </form>
      <template #footer>
        <BaseButton variant="secondary" @click="showCreateModal = false"> Cancelar </BaseButton>
        <BaseButton variant="primary" :loading="saving" @click="handleSubmitObservation">
          {{ editingObservation ? 'Guardar' : 'Crear' }}
        </BaseButton>
      </template>
    </BaseModal>

    <BaseModal v-model="showOverrideModal" title="Reemplazar el dictamen" size="sm">
      <p class="text-sm text-slate-700 dark:text-slate-200" data-testid="override-message">
        El control <strong>{{ pendingOverride?.control.code }}</strong> ya tiene el dictamen
        <strong>«{{ pendingOverride ? verdictLabel(pendingOverride.currentVerdict) : '' }}»</strong>
        puesto a mano. Aceptar esta cita lo reemplaza por <strong>«Validado»</strong>.
      </p>
      <template #footer>
        <BaseButton variant="secondary" data-testid="override-cancel" @click="cancelOverride">
          Cancelar
        </BaseButton>
        <BaseButton variant="primary" data-testid="override-confirm" @click="confirmOverride">
          Reemplazar por Validado
        </BaseButton>
      </template>
    </BaseModal>
  </div>
</template>

<script setup lang="ts">
  import { ref, reactive, computed, onMounted } from 'vue';
  import { useRoute } from 'vue-router';
  import {
    auditService,
    evidenceService,
    evaluationsService,
    catalogService,
    aiTraceService,
  } from '@/services/resources';
  import { formatDate, getErrorMessage } from '@/utils/helpers';
  import { useNotification } from '@/composables/useUtils';
  import BaseAlert from '@/components/common/BaseAlert.vue';
  import BaseButton from '@/components/common/BaseButton.vue';
  import BaseModal from '@/components/common/BaseModal.vue';
  import AiTraceButton from '@/components/ai/AiTraceButton.vue';
  import BaseSelect from '@/components/common/BaseSelect.vue';
  import BaseTextarea from '@/components/common/BaseTextarea.vue';
  import { useAuthStore } from '@/stores/auth';
  import { AUDIT_CONFLICT_REASON } from '@/utils/auditConflict';
  import {
    VERDICT_OPTIONS,
    VERDICT_LABELS,
    flattenControls,
    filterControls,
    countByVerdict,
    type VerdictControl,
  } from '@/utils/auditVerdicts';
  import EvaluationLifecycleStepper from '@/components/evaluations/EvaluationLifecycleStepper.vue';
  import AuditEvaluatorNotes from '@/components/evaluations/AuditEvaluatorNotes.vue';
  import AuditOrgComments from '@/components/evaluations/AuditOrgComments.vue';
  import EvaluatorNoteList from '@/components/evaluations/EvaluatorNoteList.vue';
  import OrgCommentList from '@/components/evaluations/OrgCommentList.vue';
  import { useOrgComments } from '@/composables/useOrgComments';
  import { useEvaluatorNotes } from '@/composables/useEvaluatorNotes';
  import {
    ArrowLeftIcon,
    ArrowTrendingUpIcon,
    PlusIcon,
    PlayIcon,
    PencilIcon,
    CheckIcon,
    SparklesIcon,
    CheckBadgeIcon,
  } from '@heroicons/vue/24/outline';
  import type {
    AuditObservation,
    Evaluation,
    AuditVerdict,
    CitationFeedbackResult,
    Evidence,
    EvidenceCitation,
    EvidenceSuggestion,
    CitationSource,
    MaturityCatalog,
  } from '@/types';

  const route = useRoute();
  const notification = useNotification();
  const authStore = useAuthStore();

  const evaluationId = route.params.evaluationId as string;
  const loading = ref(true);
  const saving = ref(false);
  const showCreateModal = ref(false);
  const observations = ref<AuditObservation[]>([]);
  const evaluation = ref<Evaluation | null>(null);
  // Crear, editar y cambiar el estado de una observación solo se puede mientras la evaluación está
  // en auditoría (el backend lo exige igual y responde 409): fuera de eso quedan como registro.
  const canWriteObservations = computed(
    () => evaluation.value?.status === 'IN_AUDIT' && !auditConflict.value,
  );
  // Quien además es responsable de la organización no audita: el backend rechaza todo lo propio
  // del auditor, así que la pantalla muestra solo el motivo.
  const auditConflict = computed(() => evaluation.value?.auditConflict === true);
  const editingObservation = ref<AuditObservation | null>(null);
  const obsError = ref('');

  // Autores reales (no "asignados") de las observaciones registradas hasta ahora -- la estampa
  // de qué auditor(es) estuvieron trabajando esta auditoría en concreto.
  const auditStampNames = computed(() => [
    ...new Set(
      observations.value.map((o) => o.createdByName).filter((name): name is string => !!name),
    ),
  ]);

  const newObs = reactive({
    type: 'OBSERVATION' as AuditObservation['type'],
    description: '',
    controlId: undefined as string | undefined,
    subcategoryId: '',
    // Evidencia citada de la que sale la observación (RF-EVI-15): solo al registrarla desde una cita.
    evidenceId: undefined as string | undefined,
    // La cita y el texto precargado (C4b): al guardar, el servidor registra la diferencia.
    citation: undefined as CitationSource | undefined,
  });

  // RF-AUD-05: además de por control, el auditor puede atar una observación a una subcategoría
  // del catálogo -- lista plana armada a partir del mismo catálogo que ya se trae para resolver
  // los controles con evidencia (ver loadControlsWithEvidence).
  const subcategories = ref<{ id: string; code: string; name: string }[]>([]);
  const subcategoryById = computed(() => new Map(subcategories.value.map((s) => [s.id, s])));
  const subcategoryOptions = computed(() => [
    { value: '', label: 'Sin subcategoría' },
    ...subcategories.value.map((s) => ({
      value: s.id,
      label: s.code ? `${s.code} — ${s.name}` : s.name,
    })),
  ]);

  // ---------------- Asistente de IA — citas de evidencia por control ----------------

  interface ControlWithEvidence {
    controlId: string;
    code: string;
    description: string;
  }

  const evidences = ref<Evidence[]>([]);
  const controlsWithEvidence = ref<ControlWithEvidence[]>([]);

  // Evidencia sin control asignado (global) y las sugerencias de la IA sobre a qué controles podría
  // pertenecer (D7): solo sugerencias, aceptar una no asigna el archivo.
  const globalEvidences = computed(() =>
    evidences.value.filter((e) => !e.controls?.length && (e.scanStatus ?? 'CLEAN') === 'CLEAN'),
  );
  const suggestions = ref<EvidenceSuggestion[]>([]);

  function visibleSuggestions(evidenceId: string) {
    return suggestions.value
      .filter((s) => s.evidenceId === evidenceId && s.status !== 'REJECTED')
      .sort((a, b) => a.rank - b.rank);
  }

  function indexLabel(ev: Evidence) {
    const labels: Record<string, string> = {
      INDEXED: 'indexada',
      QUEUED: 'en cola para indexar',
      INDEXING: 'indexando…',
      ERROR: 'error al indexar',
      NOT_INDEXABLE: 'no se indexa',
    };
    return ev.indexStatus
      ? (labels[ev.indexStatus] ?? ev.indexStatus)
      : ev.aiIndexed
        ? 'indexada'
        : '—';
  }

  // Controles para buscar citas: los que tienen evidencia propia y los de sugerencias aceptadas
  // sobre evidencia global (la evidencia global ya entra en las citas de cualquier control).
  const citationControls = computed<ControlWithEvidence[]>(() => {
    const known = new Set(controlsWithEvidence.value.map((c) => c.controlId));
    const extra = suggestions.value
      .filter((s) => s.status === 'ACCEPTED' && !known.has(s.controlId))
      .filter((s, i, all) => all.findIndex((o) => o.controlId === s.controlId) === i)
      .map((s) => ({
        controlId: s.controlId,
        code: s.controlCode,
        description: s.controlDescription,
      }));
    return [...controlsWithEvidence.value, ...extra];
  });

  async function loadSuggestions() {
    if (!canWriteObservations.value || globalEvidences.value.length === 0) return;
    try {
      const { data } = await evidenceService.getSuggestions(evaluationId);
      suggestions.value = data;
    } catch {
      // sin sugerencias todavía (la IA las calcula en segundo plano): no es un error
    }
  }

  // Solo PRISMA_ADMIN, en auditoría, con la evidencia ya indexada y sin sugerencias (3.6).
  function canRetryClassification(ev: Evidence) {
    return (
      authStore.hasAnyRole('PRISMA_ADMIN') &&
      canWriteObservations.value &&
      (ev.indexStatus === 'INDEXED' || (!ev.indexStatus && ev.aiIndexed)) &&
      suggestions.value.every((s) => s.evidenceId !== ev.id)
    );
  }

  async function retryClassification(ev: Evidence) {
    try {
      const { data } = await evidenceService.retryClassification(ev.id);
      notification.success(
        data.queued
          ? 'Preclasificación en cola: las sugerencias aparecen en unos minutos'
          : 'La preclasificación ya está en curso',
      );
    } catch (err) {
      notification.error(getErrorMessage(err, 'No se pudo reintentar la preclasificación'));
    }
  }

  async function decideSuggestion(sug: EvidenceSuggestion, decision: 'ACCEPTED' | 'REJECTED') {
    try {
      const { data } = await evidenceService.decideSuggestion(sug.id, decision);
      const idx = suggestions.value.findIndex((s) => s.id === sug.id);
      if (idx !== -1)
        suggestions.value[idx] = { ...suggestions.value[idx], ...(data ?? {}), status: decision };
    } catch (err) {
      notification.error(
        getErrorMessage(err, 'No se pudo registrar la decisión sobre la sugerencia'),
      );
    }
  }
  const searchingControlId = ref<string | null>(null);
  const citationsByControl = reactive<Record<string, EvidenceCitation[]>>({});
  // «La IA no está disponible» es distinto de «sin resultados» (PRI-359).
  const citationsError = reactive<Record<string, string>>({});
  // Decisión del auditor sobre cada cita (aceptar/rechazar), por control y posición en la lista.
  const citationDecision = reactive<Record<string, 'ACCEPTED' | 'REJECTED'>>({});

  function citationKey(control: ControlWithEvidence, index: number) {
    return `${control.controlId}:${index}`;
  }

  // Decisión sobre una cita: lo que el auditor acaba de hacer o, si no, lo guardado en el servidor
  // (las citas guardadas llegan con su estado: la decisión sobrevive a recargar la pantalla).
  function decisionOf(
    control: ControlWithEvidence,
    citation: EvidenceCitation,
    index: number,
  ): 'ACCEPTED' | 'REJECTED' | undefined {
    const local = citationDecision[citationKey(control, index)];
    if (local) return local;
    return citation.status === 'ACCEPTED' || citation.status === 'REJECTED'
      ? citation.status
      : undefined;
  }

  // «Deshacer»: quita un dictamen que salió de aceptar una cita; esas citas vuelven a quedar sin
  // decidir. Uno fijado a mano no se deshace por acá (el servidor responde 409).
  async function undoVerdict(controlId: string) {
    try {
      await auditService.undoCitationVerdict(evaluationId, controlId);
      delete verdicts[controlId];
      delete verdictSources[controlId];
      Object.keys(citationDecision)
        .filter((k) => k.startsWith(`${controlId}:`))
        .forEach((k) => delete citationDecision[k]);
      for (const cit of citationsByControl[controlId] ?? []) {
        if (cit.status === 'ACCEPTED') cit.status = 'PENDING';
      }
    } catch (err) {
      notification.error(getErrorMessage(err, 'No se pudo deshacer el dictamen'));
    }
  }

  // Puntaje de relevancia con dos decimales; las citas viejas pueden no traerlo.
  function formatScore(score: number | null | undefined) {
    return typeof score === 'number' ? score.toFixed(2).replace('.', ',') : '—';
  }

  // «Mejor coincidencia»: la cita de mayor puntaje del control (solo si hay más de una).
  function isBestCitation(controlId: string, index: number) {
    const list = citationsByControl[controlId] ?? [];
    if (list.length < 2) return false;
    const scores = list.map((c) => (typeof c.score === 'number' ? c.score : -Infinity));
    return scores.indexOf(Math.max(...scores)) === index;
  }

  // Dictamen que salió de aceptar una cita: se muestra «Validado por cita (archivo, página)».
  interface VerdictSource {
    fileName?: string | null;
    location?: string | null;
  }
  const verdictSources = reactive<Record<string, VerdictSource | undefined>>({});

  function citationLabel(src: VerdictSource) {
    return [src.fileName, src.location].filter(Boolean).join(', ') || 'sin detalle';
  }

  function verdictLabel(verdict: string) {
    return VERDICT_LABELS[verdict as AuditVerdict] ?? verdict;
  }

  // Aceptar una cita valida el control (C4a). Si habría que pisar un dictamen puesto a mano, el
  // servidor pide confirmación (409 VERDICT_OVERRIDE_REQUIRED): se muestra un aviso y, si el
  // auditor confirma, se repite el pedido.
  const showOverrideModal = ref(false);
  const pendingOverride = ref<{
    control: ControlWithEvidence;
    citation: EvidenceCitation;
    index: number;
    currentVerdict: string;
  } | null>(null);

  function applyVerdictChanges(
    result: CitationFeedbackResult | undefined,
    citation: EvidenceCitation,
  ) {
    for (const change of result?.verdicts ?? []) {
      if (change.verdict === null) {
        // Se rechazó la única cita de respaldo: el dictamen vuelve a «Sin dictamen».
        delete verdicts[change.controlId];
        delete verdictSources[change.controlId];
        continue;
      }
      verdicts[change.controlId] = change.verdict;
      if (change.changed && change.source === 'CITATION') {
        verdictSources[change.controlId] = {
          fileName: citation.fileName,
          location: citation.location,
        };
      }
    }
  }

  async function sendDecision(
    control: ControlWithEvidence,
    citation: EvidenceCitation,
    index: number,
    decision: 'ACCEPTED' | 'REJECTED',
    confirmOverride: boolean,
  ) {
    const key = citationKey(control, index);
    try {
      const { data } = await evidenceService.sendCitationFeedback(
        evaluationId,
        [
          {
            controlId: control.controlId,
            fileName: citation.fileName,
            location: citation.location,
            snippet: citation.snippet,
            score: citation.score ?? null,
            decision,
            evidenceId: citation.evidenceId ?? null,
            citationId: citation.citationId ?? null,
          },
        ],
        confirmOverride,
      );
      citationDecision[key] = decision;
      citation.status = decision;
      applyVerdictChanges(data, citation);
    } catch (err) {
      const response = (
        err as {
          response?: {
            status?: number;
            data?: { code?: string; details?: Record<string, string[]> };
          };
        }
      ).response;
      if (response?.status === 409 && response.data?.code === 'VERDICT_OVERRIDE_REQUIRED') {
        pendingOverride.value = {
          control,
          citation,
          index,
          currentVerdict: response.data.details?.currentVerdict?.[0] ?? '',
        };
        showOverrideModal.value = true;
        return;
      }
      notification.error(getErrorMessage(err, 'No se pudo registrar la decisión sobre la cita'));
    }
  }

  async function decideCitation(
    control: ControlWithEvidence,
    citation: EvidenceCitation,
    index: number,
    decision: 'ACCEPTED' | 'REJECTED',
  ) {
    if (decisionOf(control, citation, index) === decision) return;
    await sendDecision(control, citation, index, decision, false);
  }

  async function confirmOverride() {
    const pending = pendingOverride.value;
    showOverrideModal.value = false;
    pendingOverride.value = null;
    if (pending) {
      await sendDecision(pending.control, pending.citation, pending.index, 'ACCEPTED', true);
    }
  }

  function cancelOverride() {
    showOverrideModal.value = false;
    pendingOverride.value = null;
  }

  async function loadControlsWithEvidence() {
    try {
      const [{ data: evidenceData }, { data: evaluationData }] = await Promise.all([
        evidenceService.getByEvaluation(evaluationId),
        evaluationsService.getById(evaluationId),
      ]);
      evidences.value = evidenceData;
      evaluation.value = evaluationData;

      // Los vínculos de un archivo en cuarentena o rechazado no respaldan el control.
      const controlIds = [
        ...new Set(
          evidenceData
            .filter((e) => (e.scanStatus ?? 'CLEAN') === 'CLEAN')
            .flatMap((e) => (e.controls ?? []).map((c) => c.id)),
        ),
      ];
      if (controlIds.length === 0) {
        controlsWithEvidence.value = [];
        return;
      }

      const { data } = await catalogService.getByVersion(evaluationData.catalogVersion);
      const catalog = data as MaturityCatalog;
      const controlById = new Map<string, { code: string; description: string }>();
      const flatSubcategories: { id: string; code: string; name: string }[] = [];
      for (const fn of catalog.functions ?? []) {
        for (const category of fn.categories ?? []) {
          for (const subcategory of category.subcategories ?? []) {
            flatSubcategories.push({
              id: subcategory.id,
              code: subcategory.code ?? '',
              name: subcategory.name,
            });
            for (const requirement of subcategory.requirements ?? []) {
              for (const control of requirement.controls ?? []) {
                controlById.set(control.id, {
                  code: control.code,
                  description: control.description,
                });
              }
            }
          }
        }
      }
      subcategories.value = flatSubcategories;

      controlsWithEvidence.value = controlIds
        .filter((id) => controlById.has(id))
        .map((id) => ({ controlId: id, ...controlById.get(id)! }));
    } catch (err) {
      console.error(err);
    }
  }

  // Al abrir la evaluación en auditoría las citas ya están calculadas y guardadas, con sus
  // decisiones: se muestran sin buscar. Si no hay (o la evaluación no está en auditoría) no pasa nada.
  async function loadSavedCitations() {
    if (!canWriteObservations.value) return;
    try {
      const { data } = await evidenceService.getSavedCitations(evaluationId);
      const grouped: Record<string, EvidenceCitation[]> = {};
      for (const cit of data) {
        if (!cit.controlId) continue;
        (grouped[cit.controlId] ??= []).push(cit);
      }
      for (const [controlId, list] of Object.entries(grouped)) {
        citationsByControl[controlId] = list.sort((a, b) => (a.position ?? 0) - (b.position ?? 0));
      }
    } catch {
      // sin citas guardadas: el auditor las busca con «Buscar citas»
    }
  }

  async function searchCitations(control: ControlWithEvidence) {
    searchingControlId.value = control.controlId;
    delete citationsError[control.controlId];
    try {
      // Con citas ya cargadas es «Actualizar» (busca de nuevo y conserva las decisiones de los
      // fragmentos que siguen apareciendo); la primera vez es la búsqueda (o lo guardado).
      const { data } = citationsByControl[control.controlId]
        ? await evidenceService.refreshCitations(evaluationId, control.controlId)
        : await evidenceService.getCitations(evaluationId, control.controlId);
      citationsByControl[control.controlId] = data;
      // Una búsqueda nueva trae otra lista: las decisiones anteriores ya no corresponden.
      Object.keys(citationDecision)
        .filter((k) => k.startsWith(`${control.controlId}:`))
        .forEach((k) => delete citationDecision[k]);
    } catch (err) {
      if ((err as { response?: { status?: number } }).response?.status === 503) {
        delete citationsByControl[control.controlId];
        citationsError[control.controlId] =
          'El asistente de IA no está disponible en este momento. Probá de nuevo más tarde.';
      } else {
        notification.error(getErrorMessage(err, 'No se pudieron obtener citas de evidencia'));
      }
      console.error(err);
    } finally {
      searchingControlId.value = null;
    }
  }

  // Pueden bajar archivos PRISMA_ADMIN, ORG_RESPONSIBLE y AUDITOR (PRI-286): para el resto el botón no
  // aparece y se trabaja con el fragmento citado.
  const canViewDocument = authStore.hasAnyRole('PRISMA_ADMIN', 'ORG_RESPONSIBLE', 'AUDITOR');

  // La ubicación («Página N») de la cita viaja en la descripción de la observación (el vínculo
  // estructurado es solo con la evidencia): se recupera de ahí para abrir el documento en esa
  // página.
  function observationPage(obs: AuditObservation): string | null {
    const match = obs.description.match(/\(Página \d+\)/);
    return match ? match[0].slice(1, -1) : null;
  }

  async function openDocument(citation: Pick<EvidenceCitation, 'evidenceId' | 'location'>) {
    if (!citation.evidenceId) return;
    try {
      const { data } = await evidenceService.download(citation.evidenceId);
      const pageMatch = citation.location?.match(/Página (\d+)/);
      const url = URL.createObjectURL(data);
      window.open(pageMatch ? `${url}#page=${pageMatch[1]}` : url, '_blank');
    } catch (err) {
      notification.error(getErrorMessage(err, 'No se pudo abrir el documento'));
    }
  }

  function openObservationForCitation(control: ControlWithEvidence, citation: EvidenceCitation) {
    editingObservation.value = null;
    obsError.value = '';
    newObs.type = 'OBSERVATION';
    newObs.controlId = control.controlId;
    newObs.subcategoryId = '';
    newObs.evidenceId = citation.evidenceId ?? undefined;
    newObs.description =
      `Revisión de evidencia para ${control.code} — "${citation.fileName ?? 'evidencia'}"` +
      `${citation.location ? ` (${citation.location})` : ''}: ${citation.snippet}`;
    // El texto precargado queda guardado: al guardar la observación el servidor registra si el
    // auditor lo conservó o lo reescribió (C4b). Si cierra el formulario sin guardar, no se envía.
    newObs.citation = {
      fileName: citation.fileName,
      location: citation.location,
      snippet: citation.snippet,
      score: citation.score ?? null,
      prefillText: newObs.description,
      ...(citation.citationId ? { citationId: citation.citationId } : {}),
    };
    showCreateModal.value = true;
  }

  function openCreateModal() {
    // Sin esto, después de editar una observación «Nueva observación» seguía en modo edición.
    editingObservation.value = null;
    obsError.value = '';
    newObs.type = 'OBSERVATION';
    newObs.controlId = undefined;
    newObs.subcategoryId = '';
    newObs.evidenceId = undefined;
    newObs.citation = undefined;
    newObs.description = '';
    showCreateModal.value = true;
  }

  const obsTypeOptions = [
    { value: 'OBSERVATION', label: 'Observación' },
    { value: 'NON_CONFORMITY', label: 'No Conformidad' },
    { value: 'RECOMMENDATION', label: 'Recomendación' },
  ];

  function obsTypeLabel(type: string) {
    return (
      {
        OBSERVATION: 'Observación',
        NON_CONFORMITY: 'No Conformidad',
        RECOMMENDATION: 'Recomendación',
      }[type] || type
    );
  }

  function obsTypeClass(type: string) {
    return (
      {
        OBSERVATION: 'bg-blue-50 border-blue-200 dark:bg-blue-950 dark:border-blue-800',
        NON_CONFORMITY: 'bg-red-50 border-red-200 dark:bg-red-950 dark:border-red-800',
        RECOMMENDATION: 'bg-amber-50 border-amber-200 dark:bg-amber-950 dark:border-amber-800',
      }[type] || 'bg-slate-50 dark:bg-slate-900 border-slate-200 dark:border-slate-700'
    );
  }

  function obsTypeTextClass(type: string) {
    return (
      {
        OBSERVATION: 'text-blue-700 dark:text-blue-400',
        NON_CONFORMITY: 'text-red-700 dark:text-red-400',
        RECOMMENDATION: 'text-amber-700 dark:text-amber-400',
      }[type] || 'text-slate-700 dark:text-slate-200'
    );
  }

  function obsStatusLabel(status: string) {
    return (
      { OPEN: 'Abierta', IN_PROGRESS: 'En Progreso', RESOLVED: 'Resuelta', CLOSED: 'Cerrada' }[
        status
      ] || status
    );
  }

  function obsStatusClass(status: string) {
    return (
      {
        OPEN: 'bg-slate-100 dark:bg-slate-700 text-slate-600 dark:text-slate-300',
        IN_PROGRESS: 'bg-blue-100 text-blue-700 dark:bg-blue-900 dark:text-blue-300',
        RESOLVED: 'bg-emerald-100 text-emerald-700 dark:bg-emerald-900 dark:text-emerald-300',
        CLOSED: 'bg-slate-100 dark:bg-slate-700 text-slate-600 dark:text-slate-300',
      }[status] || 'bg-slate-100 dark:bg-slate-700 text-slate-600 dark:text-slate-300'
    );
  }

  async function fetchObservations() {
    loading.value = true;
    try {
      const { data } = await auditService.getObservations(evaluationId);
      observations.value = data;
    } catch (err) {
      console.error(err);
    } finally {
      loading.value = false;
    }
  }

  function openEditModal(obs: AuditObservation) {
    editingObservation.value = obs;
    obsError.value = '';
    newObs.type = obs.type;
    newObs.description = obs.description;
    newObs.citation = undefined;
    showCreateModal.value = true;
  }

  async function handleSubmitObservation() {
    obsError.value = '';
    if (!newObs.description.trim()) {
      obsError.value = 'La descripción es obligatoria';
      return;
    }
    if (editingObservation.value) {
      await handleEditObservation(editingObservation.value.id);
    } else {
      await handleCreateObservation();
    }
  }

  // Edición de tipo y descripción (PRI-354). Los errores se muestran: antes un fallo se tragaba en
  // silencio y el auditor no sabía por qué no pasaba nada.
  async function handleEditObservation(id: string) {
    saving.value = true;
    try {
      await auditService.updateObservation(id, {
        type: newObs.type,
        description: newObs.description,
      });
      notification.success('Observación actualizada');
      showCreateModal.value = false;
      await fetchObservations();
    } catch (err) {
      notification.error(getErrorMessage(err, 'No se pudo actualizar la observación'));
    } finally {
      saving.value = false;
    }
  }

  async function handleCreateObservation() {
    saving.value = true;
    try {
      await auditService.createObservation({
        evaluationId,
        controlId: newObs.controlId,
        subcategoryId: newObs.subcategoryId || undefined,
        evidenceId: newObs.evidenceId,
        type: newObs.type,
        description: newObs.description,
        ...(newObs.citation ? { citation: newObs.citation } : {}),
      });
      notification.success('Observación creada');
      showCreateModal.value = false;
      newObs.type = 'OBSERVATION';
      newObs.controlId = undefined;
      newObs.subcategoryId = '';
      newObs.evidenceId = undefined;
      newObs.citation = undefined;
      newObs.description = '';
      await fetchObservations();
    } catch (err) {
      notification.error(getErrorMessage(err, 'Error al crear la observación'));
    } finally {
      saving.value = false;
    }
  }

  // Cambiar el estado fallaba en silencio (solo un console.error): el auditor veía que el botón no
  // hacía nada. Ahora se avisa con el mensaje del backend, o uno genérico.
  async function updateObservationStatus(id: string, status: AuditObservation['status']) {
    try {
      await auditService.updateObservation(id, { status });
      await fetchObservations();
    } catch (err) {
      console.error(err);
      notification.error(getErrorMessage(err, 'No se pudo cambiar el estado de la observación'));
    }
  }

  // ---------------- Dictamen por control (RF-AUD-06) ----------------

  // Comentarios propios del Responsable de Organización: acá solo se leen (sin usuario no hay
  // respaldo local, y ninguna lista se monta con escritura).
  const orgComments = useOrgComments(evaluationId, () => undefined);
  const commentsPerControl = computed(() => {
    const counts = new Map<string, number>();
    for (const { controlId } of orgComments.comments.value) {
      if (controlId) counts.set(controlId, (counts.get(controlId) ?? 0) + 1);
    }
    return counts;
  });
  const verdictCatalog = ref<MaturityCatalog | null>(null);
  // Lo anotado por quien respondió el cuestionario, también de solo lectura.
  const evaluatorNotes = useEvaluatorNotes(evaluationId);
  const controlsWithEvaluatorNote = computed(
    () => new Set(evaluatorNotes.notes.value.map((n) => n.controlId)),
  );

  const verdictControls = ref<VerdictControl[]>([]);
  const flaggedIds = ref<Set<string>>(new Set());
  const flagAuthors = reactive<Record<string, string>>({});
  const flaggedAuditControls = computed(() =>
    verdictControls.value.filter((c) => flaggedIds.value.has(c.id)),
  );
  const verdicts = reactive<Record<string, AuditVerdict>>({});
  const verdictSearch = ref('');
  const verdictFilter = ref<'ALL' | 'NONE' | AuditVerdict>('ALL');
  const verdictLimit = ref(25);
  const savingVerdictId = ref<string | null>(null);

  const verdictFilterOptions = [
    { value: 'ALL', label: 'Todos los controles' },
    { value: 'NONE', label: 'Sin dictamen' },
    ...Object.entries(VERDICT_LABELS).map(([value, label]) => ({ value, label })),
  ];

  // El backend solo acepta el dictamen con la evaluación en auditoría.
  const canSetVerdict = computed(() => evaluation.value?.status === 'IN_AUDIT');
  const verdictCounts = computed(() => countByVerdict(verdictControls.value, verdicts));
  const filteredVerdictControls = computed(() =>
    filterControls(verdictControls.value, verdicts, verdictSearch.value, verdictFilter.value),
  );
  const visibleVerdictControls = computed(() =>
    filteredVerdictControls.value.slice(0, verdictLimit.value),
  );

  async function loadVerdicts() {
    try {
      const { data: evaluationData } = await evaluationsService.getById(evaluationId);
      evaluation.value = evaluationData;
      if (evaluationData.auditConflict) return;
      // Sin esperar: si falla otra de las cargas, los comentarios y anotaciones se ven igual.
      void orgComments.load(false);
      void evaluatorNotes.load();
      const [{ data: catalog }, { data: saved }, { data: flags }] = await Promise.all([
        catalogService.getByVersion(
          evaluationData.catalogVersion,
          evaluationData.communityProfileId,
        ),
        auditService.getVerdicts(evaluationId),
        evaluationsService.getFlags(evaluationId),
      ]);
      flaggedIds.value = new Set(flags.map((fl) => fl.controlId));
      for (const fl of flags) {
        if (fl.flaggedByName) flagAuthors[fl.controlId] = fl.flaggedByName;
      }
      verdictCatalog.value = catalog as MaturityCatalog;
      verdictControls.value = flattenControls(catalog as MaturityCatalog);
      for (const v of saved) {
        verdicts[v.controlId] = v.verdict;
        if (v.source === 'CITATION') {
          verdictSources[v.controlId] = {
            fileName: v.sourceRef?.fileName,
            location: v.sourceRef?.location,
          };
        }
      }
    } catch (err) {
      console.error(err);
    }
  }

  async function setVerdict(controlId: string, value: string) {
    const previous = verdicts[controlId];
    verdicts[controlId] = value as AuditVerdict;
    savingVerdictId.value = controlId;
    try {
      await auditService.setVerdict(evaluationId, controlId, value as AuditVerdict);
      // Lo fijó el auditor a mano: ya no es un dictamen «por cita».
      delete verdictSources[controlId];
    } catch (err) {
      if (previous) verdicts[controlId] = previous;
      else delete verdicts[controlId];
      notification.error(getErrorMessage(err, 'No se pudo guardar el dictamen'));
    } finally {
      savingVerdictId.value = null;
    }
  }

  onMounted(() => {
    fetchObservations();
    loadControlsWithEvidence().then(() => Promise.all([loadSavedCitations(), loadSuggestions()]));
    loadVerdicts();
  });
</script>
