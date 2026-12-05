<template>
  <section
    v-if="model.loaded.value || model.loadFailed.value"
    class="bg-white dark:bg-slate-800 rounded-xl border border-slate-200 dark:border-slate-700 p-6"
    aria-labelledby="audit-org-comments-title"
    data-testid="audit-org-comments"
  >
    <h3 id="audit-org-comments-title" class="text-lg font-semibold text-slate-900 dark:text-white">
      Comentarios del responsable
      <span v-if="!model.loadFailed.value">({{ model.comments.value.length }})</span>
    </h3>
    <p class="mt-1 text-sm text-slate-500 dark:text-slate-400">
      Los dejó el Responsable de la Organización, por subcategoría y por control. Son de solo
      lectura: no son respuestas ni cambian el dictamen o los reportes.
    </p>

    <p
      v-if="model.loadFailed.value"
      class="mt-3 text-sm text-red-700 dark:text-red-400"
      role="alert"
    >
      No se pudieron cargar los comentarios del responsable.
      <button
        type="button"
        class="font-semibold underline hover:no-underline"
        data-testid="audit-org-comments-retry"
        @click="model.load(false)"
      >
        Reintentar
      </button>
    </p>
    <p
      v-else-if="groups.length === 0"
      class="mt-3 text-sm text-slate-500 dark:text-slate-400"
      data-testid="audit-org-comments-empty"
    >
      El responsable no dejó comentarios en esta evaluación.
    </p>
    <!-- Con muchos comentarios se desplaza acá adentro, sin empujar el dictamen fuera de vista. -->
    <div
      v-else
      class="mt-4 max-h-[32rem] space-y-4 overflow-y-auto pr-1"
      role="group"
      aria-label="Lista de comentarios del responsable"
      tabindex="0"
    >
      <div v-for="g in groups" :key="g.id" data-testid="audit-org-comment-group">
        <OrgCommentList
          :model="model"
          :target="g.target"
          :title="g.title"
          :description="g.description"
          :can-write="false"
          embedded
        />
      </div>
    </div>
  </section>
</template>

<script setup lang="ts">
  import { computed, ref, watch } from 'vue';
  import OrgCommentList from '@/components/evaluations/OrgCommentList.vue';
  import { targetId, type OrgComments } from '@/composables/useOrgComments';
  import { catalogService } from '@/services/resources';
  import { flattenControls, flattenSubcategories } from '@/utils/auditVerdicts';
  import type { MaturityCatalog, OrgCommentTarget } from '@/types';

  const props = defineProps<{
    model: OrgComments;
    /** Catálogo acotado al perfil de la evaluación; `null` mientras no llega. */
    catalog: MaturityCatalog | null;
    catalogVersion?: string;
  }>();

  interface Group {
    id: string;
    target: OrgCommentTarget;
    title: string;
    description?: string;
  }

  function catalogGroups(catalog: MaturityCatalog | null): Group[] {
    if (!catalog) return [];
    return [
      ...flattenSubcategories(catalog).map((s) => ({
        id: s.id,
        target: { subcategoryId: s.id },
        title: `Subcategoría ${s.code ? `${s.code} — ${s.name}` : s.name}`,
      })),
      ...flattenControls(catalog).map((c) => ({
        id: c.id,
        target: { controlId: c.id },
        title: `Control ${c.code}`,
        description: c.description,
      })),
    ];
  }

  const targets = computed(() => {
    const found = new Map<string, OrgCommentTarget>();
    for (const c of props.model.comments.value) {
      const target: OrgCommentTarget = c.controlId
        ? { controlId: c.controlId }
        : { subcategoryId: c.subcategoryId! };
      found.set(targetId(target), target);
    }
    return found;
  });

  // Si el perfil se cambió después de que se comentara, el destino ya no está en el catálogo
  // acotado: se busca en el completo, para no ocultar el comentario ni dejarlo sin identificar.
  const fullCatalog = ref<MaturityCatalog | null>(null);
  const inProfile = computed(() => catalogGroups(props.catalog));
  const outsideProfile = computed(() => {
    const known = new Set(inProfile.value.map((g) => g.id));
    return [...targets.value.keys()].filter((id) => !known.has(id));
  });

  watch(
    () => !!props.catalog && !!props.catalogVersion && outsideProfile.value.length > 0,
    async (needed) => {
      if (!needed || fullCatalog.value) return;
      try {
        const { data } = await catalogService.getByVersion(props.catalogVersion!);
        fullCatalog.value = data as MaturityCatalog;
      } catch (err) {
        console.error(err);
      }
    },
    { immediate: true },
  );

  /** Primero las subcategorías y después los controles, en el orden del catálogo. */
  const groups = computed<Group[]>(() => {
    const listed = inProfile.value.filter((g) => targets.value.has(g.id));
    const full = new Map(catalogGroups(fullCatalog.value).map((g) => [g.id, g]));
    const rest = outsideProfile.value.map((id) => {
      const target = targets.value.get(id)!;
      const match = props.catalog ? full.get(id) : undefined;
      if (match) return { ...match, title: `${match.title} (fuera del perfil de la evaluación)` };
      return {
        id,
        target,
        title: 'controlId' in target ? 'Control sin identificar' : 'Subcategoría sin identificar',
      };
    });
    return [...listed, ...rest];
  });
</script>
