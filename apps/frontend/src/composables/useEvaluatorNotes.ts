// Lo anotado por quien respondió el cuestionario (comentarios por subcategoría y observaciones por
// control), para leerlo al auditar. Es de solo lectura: acá no se escribe nada.
import { ref } from 'vue';
import { evaluationsService } from '@/services/resources';
import type { OrgCommentTarget } from '@/types';

export interface EvaluatorNote {
  id: string;
  controlId: string | null;
  subcategoryId: string | null;
  text: string;
  /** `null` cuando no se puede saber quién lo escribió. */
  authorName: string | null;
  writtenAt: string | null;
}

export function useEvaluatorNotes(evaluationId: string) {
  const notes = ref<EvaluatorNote[]>([]);
  const loadFailed = ref(false);
  /** Ya llegaron las dos listas: recién ahí «no hay anotaciones» es cierto. */
  const loaded = ref(false);

  async function load() {
    try {
      const [{ data: comments }, { data: observations }] = await Promise.all([
        evaluationsService.getSubcategoryComments(evaluationId),
        evaluationsService.getResponseObservations(evaluationId),
      ]);
      notes.value = [
        ...comments
          .filter((c) => c.comment?.trim())
          .map((c) => ({
            id: c.subcategoryId,
            controlId: null,
            subcategoryId: c.subcategoryId,
            text: c.comment!,
            authorName: c.updatedByName ?? null,
            writtenAt: c.updatedAt,
          })),
        ...observations.map((o) => ({
          id: o.controlId,
          controlId: o.controlId,
          subcategoryId: null,
          text: o.observations,
          authorName: o.authorName,
          writtenAt: o.writtenAt,
        })),
      ];
      loaded.value = true;
      loadFailed.value = false;
    } catch (err) {
      console.error(err);
      loadFailed.value = true;
    }
  }

  const of = (target: OrgCommentTarget): EvaluatorNote[] =>
    notes.value.filter((n) =>
      'controlId' in target
        ? n.controlId === target.controlId
        : n.subcategoryId === target.subcategoryId,
    );

  return { notes, loaded, loadFailed, load, of };
}

export type EvaluatorNotes = ReturnType<typeof useEvaluatorNotes>;
