// Respaldo local de lo que el servidor todavía no confirmó, por usuario y evaluación. Vence a los
// 30 días del último cambio escrito en él.
import type { ResponseState } from '@/types';

export interface LocalResponse {
  compliant: boolean;
  answered: boolean;
  observations: string;
}

export interface DraftEntry<V, E> {
  value: V;
  /** Valores del servidor sobre los que se escribió (el conocido y los enviados sin confirmar). */
  expected: E[];
}

export interface EvaluationDraft {
  responses: Record<string, DraftEntry<LocalResponse, ResponseState>>;
  comments: Record<string, DraftEntry<string, string>>;
}

export const emptyDraft = (): EvaluationDraft => ({ responses: {}, comments: {} });

const PREFIX = 'prisma:evaluation-draft:';
export const DRAFT_TTL_MS = 30 * 24 * 60 * 60 * 1000;

type StoredDraft = EvaluationDraft & { savedAt: number };

export function draftKey(userId: string, evaluationId: string): string {
  return `${PREFIX}${userId}:${evaluationId}`;
}

/** El respaldo guardado, si existe, se entiende y no venció. */
function stored(key: string): StoredDraft | null {
  try {
    const parsed = JSON.parse(window.localStorage.getItem(key) ?? 'null');
    if (!parsed || !(Date.now() - parsed.savedAt <= DRAFT_TTL_MS)) return null;
    return { ...emptyDraft(), ...parsed };
  } catch {
    return null;
  }
}

/** Borra los respaldos vencidos (o ilegibles) de cualquier usuario y evaluación del navegador. */
export function purgeExpiredDrafts(): void {
  try {
    const storage = window.localStorage;
    const keys = Array.from({ length: storage.length }, (_, i) => storage.key(i));
    for (const key of keys) {
      if (key?.startsWith(PREFIX) && !stored(key)) storage.removeItem(key);
    }
  } catch {
    // Sin acceso al almacenamiento no hay nada que limpiar.
  }
}

export function readDraft(key: string): EvaluationDraft {
  const draft = stored(key);
  return draft ? { responses: draft.responses, comments: draft.comments } : emptyDraft();
}

/** ¿Hay en `next` algún valor que no estaba en `previous`? Quitar entradas no cuenta. */
function hasNewValues(next: EvaluationDraft, previous: EvaluationDraft): boolean {
  return (['responses', 'comments'] as const).some((kind) =>
    Object.entries(next[kind]).some(
      ([id, entry]) => JSON.stringify(entry.value) !== JSON.stringify(previous[kind][id]?.value),
    ),
  );
}

/** Borra la clave si no queda nada. Devuelve false si el navegador no permitió escribir. */
export function writeDraft(key: string, draft: EvaluationDraft): boolean {
  try {
    if (!Object.keys(draft.responses).length && !Object.keys(draft.comments).length) {
      window.localStorage.removeItem(key);
    } else {
      const previous = stored(key);
      const savedAt = previous && !hasNewValues(draft, previous) ? previous.savedAt : Date.now();
      window.localStorage.setItem(key, JSON.stringify({ ...draft, savedAt }));
    }
    return true;
  } catch {
    return false;
  }
}
