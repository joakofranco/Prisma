<template>
  <section
    v-if="canWrite || items.length > 0 || model.loadFailed.value"
    :class="embedded ? 'min-w-0' : 'mt-4 border-t border-slate-100 pt-4 dark:border-slate-700'"
    :aria-label="embedded ? undefined : title"
    data-testid="org-comments"
  >
    <h4 v-if="title" class="break-words text-sm font-semibold text-slate-800 dark:text-slate-100">
      {{ title }}
    </h4>
    <p v-if="description" class="mt-0.5 break-words text-xs text-slate-500 dark:text-slate-400">
      {{ description }}
    </p>
    <p v-if="model.loadFailed.value" class="mt-1 text-xs text-red-700 dark:text-red-400">
      No se pudieron cargar los comentarios del responsable. Recargá la página para verlos.
    </p>
    <ul v-if="items.length > 0" class="mt-2 space-y-2">
      <li
        v-for="c in items"
        :key="c.id"
        class="rounded-lg border border-slate-200 px-3 py-2 dark:border-slate-700"
        data-testid="org-comment"
      >
        <p class="text-xs text-slate-500 dark:text-slate-400">
          <strong>{{ c.authorName }}</strong> · {{ formatDateTime(c.createdAt) }}
          <span v-if="c.updatedAt"> · editado el {{ formatDateTime(c.updatedAt) }}</span>
        </p>
        <template v-if="canWrite && c.mine && model.edits[c.id] !== undefined">
          <BaseTextarea
            :model-value="model.edits[c.id]"
            label="Editar comentario"
            :rows="2"
            @update:model-value="model.setEdit(c.id, String($event))"
          />
          <div class="mt-2 flex gap-3">
            <button
              type="button"
              class="text-xs font-semibold text-blue-700 hover:underline disabled:opacity-50 dark:text-blue-300"
              :disabled="model.busy.value || !model.edits[c.id]?.trim()"
              data-testid="org-comment-save"
              @click="model.update(c.id)"
            >
              Guardar
            </button>
            <button
              type="button"
              class="text-xs text-slate-600 hover:underline dark:text-slate-300"
              @click="model.cancelEdit(c.id)"
            >
              Cancelar
            </button>
          </div>
        </template>
        <template v-else>
          <p
            class="mt-1 whitespace-pre-line break-words text-sm text-slate-700 dark:text-slate-200"
          >
            {{ c.comment }}
          </p>
          <div v-if="canWrite && c.mine" class="mt-1 flex gap-3">
            <button
              type="button"
              class="text-xs font-medium text-blue-700 hover:underline dark:text-blue-300"
              data-testid="org-comment-edit"
              @click="model.setEdit(c.id, c.comment)"
            >
              Editar
            </button>
            <button
              type="button"
              class="text-xs font-medium text-red-700 hover:underline disabled:opacity-50 dark:text-red-400"
              :disabled="model.busy.value"
              data-testid="org-comment-delete"
              @click="confirmRemove(c.id)"
            >
              Eliminar
            </button>
          </div>
        </template>
      </li>
    </ul>
    <div v-if="canWrite" class="mt-2">
      <BaseTextarea
        v-model="draft"
        label="Nuevo comentario"
        placeholder="Se publica con tu nombre y la fecha; no modifica lo que cargó el evaluador"
        :rows="2"
      />
      <BaseButton
        class="mt-2"
        variant="secondary"
        :disabled="model.busy.value || !draft.trim()"
        data-testid="org-comment-add"
        @click="model.add(target)"
      >
        Agregar comentario
      </BaseButton>
    </div>
  </section>
</template>

<script setup lang="ts">
  import { computed } from 'vue';
  import BaseButton from '@/components/common/BaseButton.vue';
  import BaseTextarea from '@/components/common/BaseTextarea.vue';
  import { targetId, type OrgComments } from '@/composables/useOrgComments';
  import { formatDateTime } from '@/utils/helpers';
  import type { OrgCommentTarget } from '@/types';

  const props = defineProps<{
    model: OrgComments;
    target: OrgCommentTarget;
    /** Vacío = sin encabezado (lo pone quien la contiene). */
    title: string;
    description?: string;
    canWrite: boolean;
    /** Dentro de otro bloque: sin separador propio ni región con nombre. */
    embedded?: boolean;
  }>();

  const items = computed(() => props.model.of(props.target));
  const draft = computed({
    get: () => props.model.drafts[targetId(props.target)] ?? '',
    set: (value: string) => props.model.setDraft(targetId(props.target), value),
  });

  function confirmRemove(id: string) {
    if (window.confirm('¿Eliminar tu comentario?')) void props.model.remove(id);
  }
</script>
