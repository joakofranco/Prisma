<template>
  <section
    v-if="loaded || loadFailed"
    class="bg-white dark:bg-slate-800 rounded-xl border border-slate-200 dark:border-slate-700 p-6"
    :aria-labelledby="`${name}-title`"
    :data-testid="name"
  >
    <h3 :id="`${name}-title`" class="text-lg font-semibold text-slate-900 dark:text-white">
      {{ title }}
      <span v-if="!loadFailed">({{ items.length }})</span>
    </h3>
    <p class="mt-1 text-sm text-slate-500 dark:text-slate-400">{{ intro }}</p>

    <p v-if="loadFailed" class="mt-3 text-sm text-red-700 dark:text-red-400" role="alert">
      {{ failureText }}
      <button
        type="button"
        class="font-semibold underline hover:no-underline"
        :data-testid="`${name}-retry`"
        @click="emit('retry')"
      >
        Reintentar
      </button>
    </p>
    <p
      v-else-if="groups.length === 0"
      class="mt-3 text-sm text-slate-500 dark:text-slate-400"
      :data-testid="`${name}-empty`"
    >
      {{ emptyText }}
    </p>
    <!-- Con mucho texto se desplaza acá adentro, sin empujar el dictamen fuera de vista. -->
    <div
      v-else
      class="mt-4 max-h-[32rem] space-y-4 overflow-y-auto pr-1"
      role="group"
      :aria-label="listLabel"
      tabindex="0"
    >
      <div v-for="g in groups" :key="g.id" :data-testid="groupTestId">
        <slot :group="g" />
      </div>
    </div>
  </section>
</template>

<script setup lang="ts">
  /** Sección de solo lectura de Auditoría con anotaciones agrupadas por subcategoría y control. */
  import { computed, ref, watch } from 'vue';
  import { targetId } from '@/composables/useOrgComments';
  import { catalogService } from '@/services/resources';
  import { flattenControls, flattenSubcategories } from '@/utils/auditVerdicts';
  import type { MaturityCatalog, OrgCommentTarget } from '@/types';

  const props = defineProps<{
    /** Prefijo de los identificadores de la sección. */
    name: string;
    groupTestId: string;
    title: string;
    intro: string;
    failureText: string;
    emptyText: string;
    listLabel: string;
    loaded: boolean;
    loadFailed: boolean;
    /** Una entrada por anotación, con su control o su subcategoría. */
    items: { controlId?: string | null; subcategoryId?: string | null }[];
    /** Catálogo acotado al perfil de la evaluación; `null` mientras no llega. */
    catalog: MaturityCatalog | null;
    catalogVersion?: string;
  }>();

  const emit = defineEmits<{ retry: [] }>();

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
    for (const item of props.items) {
      const target: OrgCommentTarget = item.controlId
        ? { controlId: item.controlId }
        : { subcategoryId: item.subcategoryId! };
      found.set(targetId(target), target);
    }
    return found;
  });

  // Si el perfil se cambió después de que se anotara, el destino ya no está en el catálogo
  // acotado: se busca en el completo, para no ocultar la anotación ni dejarla sin identificar.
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
