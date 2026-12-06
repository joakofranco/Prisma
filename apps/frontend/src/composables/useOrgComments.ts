// Comentarios propios del Responsable de Organización en el cuestionario. Se publican solo cuando la
// persona lo pide; lo escrito y todavía no publicado se respalda en el navegador para no perderlo si
// la sesión se cierra por inactividad. Nada de esto se envía solo al servidor.
import { reactive, ref, watch } from 'vue';
import { evaluationsService } from '@/services/resources';
import { DRAFT_TTL_MS } from '@/utils/evaluationDraft';
import { getErrorMessage } from '@/utils/helpers';
import { useNotification } from '@/composables/useUtils';
import type { OrgComment, OrgCommentTarget } from '@/types';

const PREFIX = 'prisma:org-comment-draft:';

export const targetId = (target: OrgCommentTarget): string =>
  'controlId' in target ? target.controlId : target.subcategoryId;

export function useOrgComments(evaluationId: string, userId: () => string | undefined) {
  const notification = useNotification();
  const comments = ref<OrgComment[]>([]);
  const loadFailed = ref(false);
  /** Ya llegó la lista del servidor: recién ahí «no hay comentarios» es cierto. */
  const loaded = ref(false);
  const busy = ref(false);
  /** Texto sin publicar, por control o subcategoría. */
  const drafts = reactive<Record<string, string>>({});
  /** Ediciones en curso de comentarios propios, por id del comentario. */
  const edits = reactive<Record<string, string>>({});
  let key: string | null = null;

  function restore(storageKey: string) {
    try {
      const stored = JSON.parse(window.localStorage.getItem(storageKey) ?? 'null');
      if (!stored || !(Date.now() - stored.savedAt <= DRAFT_TTL_MS)) {
        window.localStorage.removeItem(storageKey);
        return;
      }
      Object.assign(drafts, stored.drafts);
      Object.assign(edits, stored.edits);
    } catch {
      // Sin acceso al almacenamiento no hay respaldo que recuperar.
    }
  }

  watch(
    [drafts, edits],
    () => {
      if (!key) return;
      try {
        const written = Object.fromEntries(Object.entries(drafts).filter(([, text]) => text));
        if (!Object.keys(written).length && !Object.keys(edits).length) {
          window.localStorage.removeItem(key);
        } else {
          window.localStorage.setItem(
            key,
            JSON.stringify({ savedAt: Date.now(), drafts: written, edits }),
          );
        }
      } catch {
        // Sin respaldo, lo escrito vive mientras siga abierta la pantalla.
      }
    },
    { deep: true },
  );

  /** @param canWrite solo quien escribe tiene respaldo local */
  async function load(canWrite: boolean) {
    const user = userId();
    if (canWrite && user) {
      key = `${PREFIX}${user}:${evaluationId}`;
      restore(key);
    }
    try {
      const { data } = await evaluationsService.getOrgComments(evaluationId);
      comments.value = data;
      loaded.value = true;
      loadFailed.value = false;
    } catch (err) {
      console.error(err);
      loadFailed.value = true;
    }
  }

  const setDraft = (id: string, text: string) => {
    drafts[id] = text;
  };
  const setEdit = (commentId: string, text: string) => {
    edits[commentId] = text;
  };
  const cancelEdit = (commentId: string) => {
    delete edits[commentId];
  };

  const of = (target: OrgCommentTarget): OrgComment[] =>
    comments.value.filter((c) =>
      'controlId' in target
        ? c.controlId === target.controlId
        : c.subcategoryId === target.subcategoryId,
    );

  async function run(action: () => Promise<void>, failure: string) {
    if (busy.value) return;
    busy.value = true;
    try {
      await action();
    } catch (err) {
      notification.error(getErrorMessage(err, failure));
    } finally {
      busy.value = false;
    }
  }

  async function add(target: OrgCommentTarget) {
    const id = targetId(target);
    const text = (drafts[id] ?? '').trim();
    if (!text) return;
    await run(async () => {
      const { data } = await evaluationsService.createOrgComment(evaluationId, target, text);
      comments.value.push(data);
      delete drafts[id];
    }, 'No se pudo agregar el comentario');
  }

  async function update(commentId: string) {
    const text = (edits[commentId] ?? '').trim();
    if (!text) return;
    await run(async () => {
      const { data } = await evaluationsService.updateOrgComment(evaluationId, commentId, text);
      comments.value = comments.value.map((c) => (c.id === commentId ? data : c));
      delete edits[commentId];
    }, 'No se pudo guardar el comentario');
  }

  async function remove(commentId: string) {
    await run(async () => {
      await evaluationsService.deleteOrgComment(evaluationId, commentId);
      comments.value = comments.value.filter((c) => c.id !== commentId);
      delete edits[commentId];
    }, 'No se pudo eliminar el comentario');
  }

  return {
    comments,
    loadFailed,
    loaded,
    busy,
    drafts,
    edits,
    setDraft,
    setEdit,
    cancelEdit,
    load,
    of,
    add,
    update,
    remove,
  };
}

export type OrgComments = ReturnType<typeof useOrgComments>;
