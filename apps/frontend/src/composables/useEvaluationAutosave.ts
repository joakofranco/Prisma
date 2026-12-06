// Guardado de la autoevaluación: autoguardado agrupado, guardado manual, respaldo local y
// conflictos. La pantalla edita `responses` y `comments`; acá se sabe qué confirmó el servidor.
import { computed, onScopeDispose, reactive, ref, watch } from 'vue';
import type {
  EvaluationResponse,
  ResponseState,
  SaveConflict,
  SaveMode,
  SaveProgressRequest,
  SaveProgressResult,
  SubcategoryComment,
  SyncedResponse,
} from '@/types';
import {
  draftKey,
  emptyDraft,
  purgeExpiredDrafts,
  readDraft,
  writeDraft,
} from '@/utils/evaluationDraft';
import type { LocalResponse } from '@/utils/evaluationDraft';
import { isForcedExit, registerPendingSave } from '@/utils/pendingSaves';
import { getErrorMessage } from '@/utils/helpers';

/** Se guarda cuando pasa este tiempo sin cambios... */
export const AUTOSAVE_DELAY_MS = 3000;
/** ...o, si se sigue editando, a más tardar a este tiempo del primer cambio. */
export const AUTOSAVE_MAX_WAIT_MS = 15000;
/** Reintento cuando no hay conexión o el servidor falla. */
export const AUTOSAVE_RETRY_MS = 15000;
/** Intentos sin confirmar que se recuerdan por elemento. */
const MAX_ATTEMPTS = 20;

export type SaveStatus =
  'saved' | 'pending' | 'saving' | 'offline' | 'error' | 'conflict' | 'localOnly';

export type PendingConflict = {
  changedByName: string | null;
  changedAt: string | null;
} & (
  | {
      kind: 'response';
      id: string;
      mine: LocalResponse;
      theirs: ResponseState;
      expected: ResponseState[];
    }
  | { kind: 'comment'; id: string; mine: string; theirs: string; expected: string[] }
);

export interface FlushResult {
  ok: boolean;
  offline?: boolean;
  error?: unknown;
}

export interface AutosaveOptions {
  evaluationId: string;
  /** Sin usuario no hay respaldo local. */
  userId: () => string | undefined;
  responses: Record<string, LocalResponse>;
  comments: Record<string, string>;
  /**
   * Controles que quedan en «No cumple» por su Requisito. La marca la persiste el servidor al guardar
   * la respuesta que la provoca; `responses` conserva lo que respondió la persona.
   */
  autoFailedIds: () => string[];
  canEdit: () => boolean;
  send: (request: SaveProgressRequest) => Promise<SaveProgressResult>;
}

const ABSENT: ResponseState = { answered: false, compliant: false, observations: '' };

function sameState(a: ResponseState | undefined, b: ResponseState | undefined): boolean {
  if (!a?.answered || !b?.answered) return !a?.answered && !b?.answered;
  return a.compliant === b.compliant && (a.observations || '') === (b.observations || '');
}

/** Exactamente el mismo valor, también la observación de algo sin responder. */
function identical(a: ResponseState, b: ResponseState): boolean {
  return sameState(a, b) && (a.observations || '') === (b.observations || '');
}

/** La respuesta propia que tiene el servidor: la marca automática no es respuesta de nadie. */
function serverState(r: EvaluationResponse | null | undefined): ResponseState {
  if (!r) return { ...ABSENT };
  const observations = r.observations || '';
  if (!r.automatic) return { answered: true, compliant: r.compliant, observations };
  return r.ownCompliant == null
    ? { answered: false, compliant: false, observations }
    : { answered: true, compliant: r.ownCompliant, observations };
}

/** Un «Cumple» que el guardado dejó en «No cumple» automático sin que la pantalla lo muestre. */
export interface ReplacedAnswer {
  controlId: string;
  author: string | null;
}

const conflictKey = (kind: 'response' | 'comment', id: string) => `${kind}:${id}`;

/** Suma un intento sin repetirlo y sin pasar el máximo. */
function addAttempt<T>(list: T[] | undefined, value: T, same: (a: T, b: T) => boolean): T[] {
  return [...(list ?? []).filter((v) => !same(v, value)), value].slice(-MAX_ATTEMPTS);
}

export function useEvaluationAutosave(options: AutosaveOptions) {
  const { responses, comments } = options;
  const savedResponses = reactive<Record<string, ResponseState>>({});
  const savedComments = reactive<Record<string, string>>({});
  const attemptedResponses: Record<string, ResponseState[]> = {};
  const attemptedComments: Record<string, string[]> = {};
  const conflictMap = reactive<Record<string, PendingConflict>>({});

  const started = ref(false);
  const saving = ref(false);
  const offline = ref(false);
  const errorMessage = ref('');
  /** Cambios del respaldo local aplicados al entrar. */
  const recovered = ref(0);
  /** Cambios del respaldo local que no se pueden aplicar porque la evaluación no admite edición. */
  const stranded = ref(0);
  const localBackupFailed = ref(false);
  const replacedMap = reactive<Record<string, ReplacedAnswer>>({});

  let key: string | null = null;
  // Entradas del respaldo que maneja esta pestaña: las de otra no se tocan.
  const ownedResponses = new Set<string>();
  const ownedComments = new Set<string>();
  let timer: ReturnType<typeof setTimeout> | undefined;
  let firstPendingAt: number | null = null;
  let queue: Promise<unknown> = Promise.resolve();
  let disposed = false;

  const autoFailed = computed(() => new Set(options.autoFailedIds()));
  const conflicts = computed(() => Object.values(conflictMap));

  const hasConflict = (kind: 'response' | 'comment', id: string) =>
    !!conflictMap[conflictKey(kind, id)];

  // ---- Qué está sin confirmar y qué se envía ----

  function isResponseUnconfirmed(id: string): boolean {
    const local = responses[id];
    if (!local || hasConflict('response', id)) return false;
    const saved = savedResponses[id];
    if (local.answered) return !sameState(local, saved);
    const note = local.observations || '';
    // En un control marcado automáticamente la observación se puede guardar sin respuesta.
    if (autoFailed.value.has(id)) return note !== (saved?.observations || '');
    // Si no, la observación escrita sin haber respondido todavía no se puede guardar.
    return !saved?.answered && !!note && note !== saved?.observations;
  }

  function isCommentUnconfirmed(id: string): boolean {
    return !hasConflict('comment', id) && (comments[id] ?? '') !== (savedComments[id] ?? '');
  }

  function responseToSend(id: string): ResponseState | null {
    if (!isResponseUnconfirmed(id)) return null;
    const local = responses[id];
    const observations = local.observations || '';
    if (local.answered) return { answered: true, compliant: local.compliant, observations };
    return autoFailed.value.has(id) ? { answered: false, compliant: false, observations } : null;
  }

  const unconfirmedResponses = computed(() => Object.keys(responses).filter(isResponseUnconfirmed));
  const unconfirmedComments = computed(() => Object.keys(comments).filter(isCommentUnconfirmed));
  const hasAutoPending = computed(
    () =>
      unconfirmedResponses.value.some((id) => responseToSend(id)) ||
      unconfirmedComments.value.length > 0,
  );
  const hasUnconfirmed = computed(
    () =>
      started.value &&
      options.canEdit() &&
      unconfirmedResponses.value.length +
        unconfirmedComments.value.length +
        conflicts.value.length >
        0,
  );

  const status = computed<SaveStatus>(() => {
    if (saving.value) return 'saving';
    if (offline.value) return 'offline';
    if (errorMessage.value) return 'error';
    if (conflicts.value.length) return 'conflict';
    if (hasAutoPending.value) return 'pending';
    return unconfirmedResponses.value.length ? 'localOnly' : 'saved';
  });

  // ---- Respaldo local ----

  const expectedResponse = (id: string): ResponseState[] => [
    savedResponses[id] ?? ABSENT,
    ...(attemptedResponses[id] ?? []),
  ];
  const expectedComment = (id: string): string[] => [
    savedComments[id] ?? '',
    ...(attemptedComments[id] ?? []),
  ];

  function persist() {
    if (!started.value || !key || !options.canEdit()) return;
    const draft = readDraft(key);
    ownedResponses.forEach((id) => delete draft.responses[id]);
    ownedComments.forEach((id) => delete draft.comments[id]);
    ownedResponses.clear();
    ownedComments.clear();
    for (const id of unconfirmedResponses.value) {
      draft.responses[id] = { value: { ...responses[id] }, expected: expectedResponse(id) };
      ownedResponses.add(id);
    }
    for (const id of unconfirmedComments.value) {
      draft.comments[id] = { value: comments[id], expected: expectedComment(id) };
      ownedComments.add(id);
    }
    for (const c of conflicts.value) {
      if (c.kind === 'response') {
        draft.responses[c.id] = { value: { ...c.mine }, expected: c.expected };
        ownedResponses.add(c.id);
      } else {
        draft.comments[c.id] = { value: c.mine, expected: c.expected };
        ownedComments.add(c.id);
      }
    }
    localBackupFailed.value = !writeDraft(key, draft);
  }

  function recover(knownControls: Set<string>, knownSubcategories: Set<string>) {
    if (!key) return;
    const draft = readDraft(key);
    const editable = options.canEdit();
    const kept = emptyDraft();
    for (const [id, entry] of Object.entries(draft.responses)) {
      if (!knownControls.has(id)) {
        ownedResponses.add(id);
        continue;
      }
      const current = savedResponses[id] ?? ABSENT;
      const mine = entry.value;
      const onlyNote = !mine.answered;
      const confirmed = onlyNote
        ? mine.observations === current.observations
        : sameState(mine, current);
      ownedResponses.add(id);
      if (confirmed) continue;
      if (!editable) {
        kept.responses[id] = entry;
      } else if (entry.expected.some((e) => sameState(e, current))) {
        // Una observación sin respuesta se suma a lo que haya, sin quitar la respuesta.
        responses[id] =
          onlyNote && current.answered
            ? { ...current, observations: mine.observations }
            : { ...mine };
        attemptedResponses[id] = entry.expected.filter((e) => !sameState(e, current));
        recovered.value++;
      } else {
        conflictMap[conflictKey('response', id)] = {
          kind: 'response',
          id,
          mine,
          theirs: current,
          expected: entry.expected,
          changedByName: null,
          changedAt: null,
        };
      }
    }
    for (const [id, entry] of Object.entries(draft.comments)) {
      ownedComments.add(id);
      const current = savedComments[id] ?? '';
      if (!knownSubcategories.has(id) || entry.value.trim() === current.trim()) continue;
      if (!editable) {
        kept.comments[id] = entry;
      } else if (entry.expected.some((e) => e.trim() === current.trim())) {
        comments[id] = entry.value;
        attemptedComments[id] = entry.expected.filter((e) => e !== current);
        recovered.value++;
      } else {
        conflictMap[conflictKey('comment', id)] = {
          kind: 'comment',
          id,
          mine: entry.value,
          theirs: current,
          expected: entry.expected,
          changedByName: null,
          changedAt: null,
        };
      }
    }
    if (!editable) {
      stranded.value = Object.keys(kept.responses).length + Object.keys(kept.comments).length;
      writeDraft(key, kept);
    }
  }

  /** Carga lo que tiene el servidor y recupera el respaldo local. Antes de esto no se guarda nada. */
  function start(
    serverResponses: EvaluationResponse[],
    serverComments: SubcategoryComment[],
    knownControls: Set<string>,
    knownSubcategories: Set<string>,
  ) {
    purgeExpiredDrafts();
    for (const r of serverResponses) {
      savedResponses[r.controlId] = serverState(r);
      responses[r.controlId] = { ...serverState(r) };
    }
    for (const c of serverComments) {
      savedComments[c.subcategoryId] = c.comment || '';
      comments[c.subcategoryId] = c.comment || '';
    }
    const userId = options.userId();
    key = userId ? draftKey(userId, options.evaluationId) : null;
    recover(knownControls, knownSubcategories);
    started.value = true;
    offline.value = navigator.onLine === false;
    persist();
    schedule();
  }

  function discardStranded() {
    if (key) writeDraft(key, emptyDraft());
    stranded.value = 0;
  }

  // ---- Envío ----

  function clearTimer() {
    clearTimeout(timer);
    timer = undefined;
  }

  function schedule() {
    if (disposed || !started.value || !options.canEdit() || !hasAutoPending.value) return;
    const now = Date.now();
    firstPendingAt ??= now;
    clearTimer();
    const wait = Math.min(AUTOSAVE_DELAY_MS, firstPendingAt + AUTOSAVE_MAX_WAIT_MS - now);
    timer = setTimeout(() => void flush('AUTO'), Math.max(0, wait));
  }

  function retryLater() {
    if (disposed) return;
    clearTimer();
    timer = setTimeout(() => void flush('AUTO'), AUTOSAVE_RETRY_MS);
  }

  function applyConflict(
    conflict: SaveConflict,
    sentResponses: Map<string, { state: ResponseState; expected: ResponseState[] }>,
    sentComments: Map<string, { value: string; expected: string[] }>,
  ) {
    const meta = { changedByName: conflict.changedByName, changedAt: conflict.changedAt };
    if (conflict.controlId) {
      const id = conflict.controlId;
      const sent = sentResponses.get(id);
      if (!sent) return;
      const theirs = serverState(conflict.response);
      const mine = { ...(responses[id] ?? sent.state) };
      delete attemptedResponses[id];
      if (theirs.answered) {
        savedResponses[id] = theirs;
        responses[id] = { ...theirs };
      } else {
        delete savedResponses[id];
        delete responses[id];
      }
      if (!sameState(mine, theirs)) {
        conflictMap[conflictKey('response', id)] = {
          kind: 'response',
          id,
          mine,
          theirs,
          expected: sent.expected,
          ...meta,
        };
      }
      sentResponses.delete(id);
    } else if (conflict.subcategoryId) {
      const id = conflict.subcategoryId;
      const sent = sentComments.get(id);
      if (!sent) return;
      const theirs = conflict.comment ?? '';
      const mine = comments[id] ?? sent.value;
      delete attemptedComments[id];
      savedComments[id] = theirs;
      comments[id] = theirs;
      if (mine.trim() !== theirs.trim()) {
        conflictMap[conflictKey('comment', id)] = {
          kind: 'comment',
          id,
          mine,
          theirs,
          expected: sent.expected,
          ...meta,
        };
      }
      sentComments.delete(id);
    }
  }

  /** Adopta cómo dejó el servidor un control alcanzado por la marca automática. */
  function applySynced(
    { controlId: id, response, replacedAnswerOf }: SyncedResponse,
    clean: boolean,
  ) {
    if (hasConflict('response', id)) return;
    const local = responses[id];
    delete attemptedResponses[id];
    if (response) {
      const theirs = serverState(response);
      savedResponses[id] = theirs;
      if (clean) responses[id] = { ...theirs };
    } else {
      delete savedResponses[id];
      // La observación se conserva en el navegador hasta que haya una respuesta.
      if (clean && local) {
        responses[id] = { answered: false, compliant: false, observations: local.observations };
      }
    }
    const hidden = response?.automatic && response.ownCompliant && !autoFailed.value.has(id);
    if (replacedAnswerOf || hidden) {
      replacedMap[id] = { controlId: id, author: replacedAnswerOf };
    } else if (!response?.automatic) {
      delete replacedMap[id];
    }
  }

  async function save(mode: SaveMode): Promise<FlushResult> {
    if (!started.value || !options.canEdit()) return { ok: false };
    clearTimer();
    firstPendingAt = null;

    const sentResponses = new Map<string, { state: ResponseState; expected: ResponseState[] }>();
    for (const id of Object.keys(responses)) {
      const state = responseToSend(id);
      if (state) sentResponses.set(id, { state, expected: expectedResponse(id) });
    }
    const sentComments = new Map<string, { value: string; expected: string[] }>();
    for (const id of unconfirmedComments.value) {
      sentComments.set(id, { value: comments[id], expected: expectedComment(id) });
    }
    // El guardado manual se envía aunque no haya nada nuevo: el servidor registra en la bitácora lo
    // que ya había persistido el autoguardado.
    if (mode === 'AUTO' && !sentResponses.size && !sentComments.size) return { ok: true };

    // Si la respuesta se pierde, el servidor puede haber quedado con lo enviado: no es un conflicto.
    sentResponses.forEach(({ state }, id) => {
      attemptedResponses[id] = addAttempt(attemptedResponses[id], state, identical);
    });
    sentComments.forEach(({ value }, id) => {
      attemptedComments[id] = addAttempt(attemptedComments[id], value, (a, b) => a === b);
    });
    persist();

    saving.value = true;
    try {
      const result = await options.send({
        mode,
        responses: [...sentResponses].map(([controlId, { state, expected }]) => ({
          controlId,
          compliant: state.compliant,
          observations: state.observations,
          expected,
          ...(state.answered ? {} : { noteOnly: true }),
        })),
        subcategoryComments: [...sentComments].map(([subcategoryId, { value, expected }]) => ({
          subcategoryId,
          comment: value,
          expected,
        })),
      });
      offline.value = false;
      errorMessage.value = '';
      (result?.conflicts ?? []).forEach((c) => applyConflict(c, sentResponses, sentComments));
      const clean = new Set(
        (result?.synced ?? []).map((s) => s.controlId).filter((id) => !isResponseUnconfirmed(id)),
      );
      sentResponses.forEach(({ state }, id) => {
        // Lo que no se editó mientras tanto queda confirmado.
        if (responses[id] && identical(responses[id], state)) clean.add(id);
        savedResponses[id] = state;
        delete attemptedResponses[id];
      });
      sentComments.forEach(({ value }, id) => {
        savedComments[id] = value;
        delete attemptedComments[id];
      });
      (result?.synced ?? []).forEach((s) => applySynced(s, clean.has(s.controlId)));
      persist();
      return { ok: true };
    } catch (err) {
      const httpStatus = (err as { response?: { status?: number } })?.response?.status;
      offline.value = httpStatus === undefined;
      errorMessage.value = offline.value ? '' : getErrorMessage(err, 'Error al guardar');
      persist();
      // Un rechazo (4xx) no se arregla reintentando; el próximo cambio vuelve a probar.
      if (httpStatus === undefined || httpStatus >= 500) retryLater();
      return { ok: false, offline: offline.value, error: err };
    } finally {
      saving.value = false;
    }
  }

  /** Los guardados salen de a uno y en orden. */
  function flush(mode: SaveMode): Promise<FlushResult> {
    const run = queue.then(() => save(mode));
    queue = run.catch(() => undefined);
    return run;
  }

  function resolveConflict(conflict: PendingConflict, choice: 'mine' | 'theirs') {
    delete conflictMap[conflictKey(conflict.kind, conflict.id)];
    if (choice === 'mine') {
      if (conflict.kind === 'comment') {
        comments[conflict.id] = conflict.mine;
      } else if (conflict.mine.answered || !conflict.theirs.answered) {
        responses[conflict.id] = { ...conflict.mine };
      } else {
        // Solo había una observación propia: se conserva sobre la respuesta del servidor.
        responses[conflict.id] = { ...conflict.theirs, observations: conflict.mine.observations };
      }
    }
    persist();
    schedule();
  }

  /** Antes de salir de la pantalla: intenta guardar y, si no alcanza, pregunta. */
  async function confirmLeave(): Promise<boolean> {
    if (!hasUnconfirmed.value) return true;
    if (!offline.value) await flush('AUTO');
    if (!hasUnconfirmed.value) return true;
    persist();
    return window.confirm(
      'Hay cambios que el servidor todavía no confirmó. Quedan guardados en este navegador y se' +
        ' recuperan al volver a la evaluación. ¿Salir de todos modos?',
    );
  }

  watch(
    [responses, comments],
    () => {
      if (!started.value) return;
      errorMessage.value = '';
      persist();
      schedule();
    },
    { deep: true },
  );

  function onBeforeUnload(event: BeforeUnloadEvent) {
    if (!hasUnconfirmed.value) return;
    persist();
    // En un cierre de sesión no se pregunta, salvo que no haya respaldo local donde dejar lo escrito.
    if (isForcedExit() && !localBackupFailed.value) return;
    event.preventDefault();
    event.returnValue = '';
  }
  function onOnline() {
    offline.value = false;
    void flush('AUTO');
  }
  function onOffline() {
    offline.value = true;
  }
  window.addEventListener('beforeunload', onBeforeUnload);
  window.addEventListener('online', onOnline);
  window.addEventListener('offline', onOffline);
  const unregister = registerPendingSave(async () => {
    await flush('AUTO');
    return !hasUnconfirmed.value;
  });

  onScopeDispose(() => {
    disposed = true;
    clearTimer();
    unregister();
    window.removeEventListener('beforeunload', onBeforeUnload);
    window.removeEventListener('online', onOnline);
    window.removeEventListener('offline', onOffline);
  });

  /** El servidor confirmó que el control está en «Cumple» (la respuesta propia). */
  const isSavedCompliant = (id: string) =>
    !!savedResponses[id]?.answered && savedResponses[id].compliant;

  return {
    start,
    isSavedCompliant,
    flush,
    confirmLeave,
    resolveConflict,
    discardStranded,
    hasConflict,
    hasUnconfirmed,
    conflicts,
    status,
    errorMessage,
    replaced: computed(() => Object.values(replacedMap)),
    recovered,
    stranded,
    localBackupFailed,
  };
}
