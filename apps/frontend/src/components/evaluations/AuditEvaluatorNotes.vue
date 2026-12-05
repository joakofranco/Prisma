<template>
  <AuditNotesSection
    name="audit-evaluator-notes"
    group-test-id="audit-evaluator-note-group"
    title="Anotaciones del evaluador"
    intro="Comentarios por subcategoría y observaciones por control cargados al responder el cuestionario. Son de solo lectura y no cambian el dictamen."
    failure-text="No se pudieron cargar las anotaciones del evaluador."
    empty-text="No hay comentarios ni observaciones del evaluador en esta evaluación."
    list-label="Lista de anotaciones del evaluador"
    :loaded="model.loaded.value"
    :load-failed="model.loadFailed.value"
    :items="model.notes.value"
    :catalog="catalog"
    :catalog-version="catalogVersion"
    @retry="model.load()"
  >
    <template #default="{ group }">
      <EvaluatorNoteList
        :notes="model.of(group.target)"
        :title="group.title"
        :description="group.description"
      />
    </template>
  </AuditNotesSection>
</template>

<script setup lang="ts">
  import AuditNotesSection from '@/components/evaluations/AuditNotesSection.vue';
  import EvaluatorNoteList from '@/components/evaluations/EvaluatorNoteList.vue';
  import type { EvaluatorNotes } from '@/composables/useEvaluatorNotes';
  import type { MaturityCatalog } from '@/types';

  defineProps<{
    model: EvaluatorNotes;
    /** Catálogo acotado al perfil de la evaluación; `null` mientras no llega. */
    catalog: MaturityCatalog | null;
    catalogVersion?: string;
  }>();
</script>
