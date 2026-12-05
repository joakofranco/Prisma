<template>
  <AuditNotesSection
    name="audit-org-comments"
    group-test-id="audit-org-comment-group"
    title="Comentarios del responsable"
    intro="Los dejó el Responsable de la Organización, por subcategoría y por control. Son de solo lectura: no son respuestas ni cambian el dictamen o los reportes."
    failure-text="No se pudieron cargar los comentarios del responsable."
    empty-text="El responsable no dejó comentarios en esta evaluación."
    list-label="Lista de comentarios del responsable"
    :loaded="model.loaded.value"
    :load-failed="model.loadFailed.value"
    :items="model.comments.value"
    :catalog="catalog"
    :catalog-version="catalogVersion"
    @retry="model.load(false)"
  >
    <template #default="{ group }">
      <OrgCommentList
        :model="model"
        :target="group.target"
        :title="group.title"
        :description="group.description"
        :can-write="false"
        embedded
      />
    </template>
  </AuditNotesSection>
</template>

<script setup lang="ts">
  import AuditNotesSection from '@/components/evaluations/AuditNotesSection.vue';
  import OrgCommentList from '@/components/evaluations/OrgCommentList.vue';
  import type { OrgComments } from '@/composables/useOrgComments';
  import type { MaturityCatalog } from '@/types';

  defineProps<{
    model: OrgComments;
    /** Catálogo acotado al perfil de la evaluación; `null` mientras no llega. */
    catalog: MaturityCatalog | null;
    catalogVersion?: string;
  }>();
</script>
