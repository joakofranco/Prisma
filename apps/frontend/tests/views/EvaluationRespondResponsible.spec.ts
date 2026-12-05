import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { mount, enableAutoUnmount } from '@vue/test-utils';
import { setActivePinia, createPinia } from 'pinia';
import { installMemoryStorage } from '../helpers/memoryStorage';

const evaluationsService = vi.hoisted(() => ({
  getById: vi.fn(),
  getResponses: vi.fn(),
  saveProgress: vi.fn(),
  getSubcategoryComments: vi.fn(),
  getFlags: vi.fn(),
  setFlag: vi.fn(),
  calculateMaturity: vi.fn(),
  getResults: vi.fn(),
  getOrgComments: vi.fn(),
  createOrgComment: vi.fn(),
  updateOrgComment: vi.fn(),
  deleteOrgComment: vi.fn(),
}));
const evidenceService = vi.hoisted(() => ({
  getAllowedFormats: vi.fn(),
  getByEvaluation: vi.fn(),
  upload: vi.fn(),
  linkControl: vi.fn(),
  unlinkControl: vi.fn(),
}));
const catalogService = vi.hoisted(() => ({ getByVersion: vi.fn() }));
const notification = vi.hoisted(() => ({ success: vi.fn(), error: vi.fn(), warning: vi.fn() }));
const router = vi.hoisted(() => ({ push: vi.fn() }));
const session = vi.hoisted(() => ({ roles: [] as string[] }));

vi.mock('@/services/resources', () => ({ evaluationsService, evidenceService, catalogService }));
vi.mock('@/composables/useUtils', () => ({ useNotification: () => notification }));
vi.mock('@/stores/auth', () => ({
  useAuthStore: () => ({
    user: { id: 'user-1' },
    get roles() {
      return session.roles;
    },
    hasRole: (role: string) => session.roles.includes(role),
    hasAnyRole: (...roles: string[]) => roles.some((r) => session.roles.includes(r)),
  }),
}));
vi.mock('vue-router', () => ({
  useRoute: () => ({ params: { id: 'eval-1' } }),
  useRouter: () => ({ push: router.push }),
  onBeforeRouteLeave: () => undefined,
}));

import EvaluationRespondView from '@/views/evaluations/EvaluationRespondView.vue';
import { AUTOSAVE_DELAY_MS, AUTOSAVE_MAX_WAIT_MS } from '@/composables/useEvaluationAutosave';
import { flushPendingSaves } from '@/utils/pendingSaves';

enableAutoUnmount(afterEach);

const COMMENT_DRAFT_KEY = 'prisma:org-comment-draft:user-1:eval-1';

const catalog = {
  functions: [
    {
      id: 'f1',
      name: 'Gobernar',
      categories: [
        {
          id: 'c1',
          name: 'Contexto',
          subcategories: [
            {
              id: 'sub-1',
              name: 'Misión',
              requirements: [
                {
                  id: 'r1',
                  code: 'R1',
                  controls: [{ id: 'k1', code: 'K1', description: 'uno', targetLevel: 1 }],
                },
              ],
            },
          ],
        },
      ],
    },
  ],
};

const evidence = (id: string, controls: string[], extra: Record<string, unknown> = {}) => ({
  id,
  evaluationId: 'eval-1',
  fileName: `${id}.pdf`,
  fileSize: 10,
  fileType: 'application/pdf',
  uploadedBy: 'x',
  uploadedAt: '2026-01-01T00:00:00Z',
  aiIndexed: true,
  scanStatus: 'CLEAN',
  indexStatus: 'INDEXED',
  controls: controls.map((c) => ({ id: c, code: c.toUpperCase(), description: c })),
  ...extra,
});

const comment = (id: string, mine: boolean, text: string) => ({
  id,
  controlId: 'k1',
  subcategoryId: null,
  comment: text,
  authorName: mine ? 'Rosa Responsable' : 'Otro Responsable',
  createdAt: '2026-01-01T00:00:00Z',
  updatedAt: null,
  mine,
});

const tick = (ms = 0) => vi.advanceTimersByTimeAsync(ms);

async function mountView(...roles: string[]) {
  session.roles = roles;
  setActivePinia(createPinia());
  const wrapper = mount(EvaluationRespondView, { global: { stubs: { RouterLink: true } } });
  await tick();
  return wrapper;
}

type Wrapper = Awaited<ReturnType<typeof mountView>>;
const find = (w: Wrapper, id: string) => w.find(`[data-testid="${id}"]`);

beforeEach(() => {
  vi.useFakeTimers();
  vi.clearAllMocks();
  installMemoryStorage();
  evaluationsService.getById.mockResolvedValue({
    data: { id: 'eval-1', name: 'E', status: 'IN_PROGRESS', catalogVersion: '5.0' },
  });
  evaluationsService.getResponses.mockResolvedValue({
    data: [{ controlId: 'k1', compliant: true, observations: 'del evaluador' }],
  });
  evaluationsService.getSubcategoryComments.mockResolvedValue({ data: [] });
  evaluationsService.getFlags.mockResolvedValue({ data: [] });
  evaluationsService.getOrgComments.mockResolvedValue({
    data: [comment('m', true, 'mío'), comment('o', false, 'ajeno')],
  });
  evaluationsService.saveProgress.mockResolvedValue({
    data: { changed: 1, auditEntryRecorded: false, conflicts: [] },
  });
  catalogService.getByVersion.mockResolvedValue({ data: catalog });
  evidenceService.getAllowedFormats.mockResolvedValue({
    data: { allowedExtensions: ['pdf'], maxSizeBytes: 1000 },
  });
  evidenceService.getByEvaluation.mockResolvedValue({
    data: [
      evidence('vinculada', ['k1']),
      evidence('libre', []),
      evidence('cuarentena', [], { scanStatus: 'QUARANTINED', indexStatus: 'NOT_INDEXABLE' }),
    ],
  });
});

afterEach(() => vi.useRealTimers());

describe('Cuestionario del Responsable de Organización', () => {
  it('muestra las respuestas en solo lectura y nunca intenta guardarlas', async () => {
    window.localStorage.setItem(
      'prisma:evaluation-draft:user-1:eval-1',
      JSON.stringify({
        savedAt: Date.now(),
        responses: { k1: { value: { answered: true, compliant: false }, expected: [] } },
        comments: {},
      }),
    );
    const wrapper = await mountView('ORG_RESPONSIBLE');

    expect(find(wrapper, 'respond-read-only').exists()).toBe(true);
    expect(find(wrapper, 'save-progress').exists()).toBe(false);
    expect(find(wrapper, 'save-status').exists()).toBe(false);
    expect(find(wrapper, 'draft-stranded').exists()).toBe(false);
    const radios = wrapper.findAll('[role="radio"]');
    expect(radios.every((r) => r.attributes('disabled') !== undefined)).toBe(true);
    expect(radios[0].attributes('aria-checked')).toBe('true');
    expect(wrapper.findAll('textarea')[0].attributes('disabled')).toBeDefined();

    await tick(AUTOSAVE_MAX_WAIT_MS + AUTOSAVE_DELAY_MS);
    expect(await flushPendingSaves()).toBe(true);
    await find(wrapper, 'next-or-finish').trigger('click');
    await tick();
    expect(evaluationsService.saveProgress).not.toHaveBeenCalled();
    expect(evaluationsService.calculateMaturity).not.toHaveBeenCalled();
    expect(router.push).toHaveBeenCalledWith('/evaluations/eval-1');
  });

  it('solo puede editar o eliminar sus comentarios y agrega los propios', async () => {
    evaluationsService.createOrgComment.mockResolvedValue({ data: comment('n', true, 'nuevo') });
    const wrapper = await mountView('ORG_RESPONSIBLE');

    const items = wrapper.findAll('[data-testid="org-comment"]');
    expect(items).toHaveLength(2);
    expect(items[0].text()).toContain('Rosa Responsable');
    expect(items[0].find('[data-testid="org-comment-edit"]').exists()).toBe(true);
    expect(items[1].find('[data-testid="org-comment-edit"]').exists()).toBe(false);
    expect(items[1].find('[data-testid="org-comment-delete"]').exists()).toBe(false);

    const box = wrapper.find('[data-testid="org-comments"]');
    await box.find('textarea').setValue('  nuevo  ');
    // Lo escrito sin publicar se respalda en el navegador, sin enviarse.
    expect(window.localStorage.getItem(COMMENT_DRAFT_KEY)).toContain('nuevo');
    await tick(AUTOSAVE_MAX_WAIT_MS);
    expect(evaluationsService.createOrgComment).not.toHaveBeenCalled();

    await box.find('[data-testid="org-comment-add"]').trigger('click');
    await tick();
    expect(evaluationsService.createOrgComment).toHaveBeenCalledWith(
      'eval-1',
      { controlId: 'k1' },
      'nuevo',
    );
    expect(wrapper.findAll('[data-testid="org-comment"]')).toHaveLength(3);
    expect(window.localStorage.getItem(COMMENT_DRAFT_KEY)).toBeNull();
  });

  it('recupera el comentario sin publicar al volver a la pantalla', async () => {
    window.localStorage.setItem(
      COMMENT_DRAFT_KEY,
      JSON.stringify({ savedAt: Date.now(), drafts: { k1: 'a medio escribir' }, edits: {} }),
    );

    const wrapper = await mountView('ORG_RESPONSIBLE');

    const box = wrapper.find('[data-testid="org-comments"]');
    expect((box.find('textarea').element as HTMLTextAreaElement).value).toBe('a medio escribir');
  });

  it('lista la evidencia del control, reutiliza solo la analizada y quita el vínculo', async () => {
    evidenceService.unlinkControl.mockResolvedValue({ data: evidence('vinculada', []) });
    const wrapper = await mountView('ORG_RESPONSIBLE');

    const panel = find(wrapper, 'control-evidence');
    expect(panel.findAll('[data-testid="linked-evidence"]')).toHaveLength(1);
    expect(panel.text()).toContain('Antivirus: analizada');
    expect(panel.text()).toContain('Indexada');
    expect(find(wrapper, 'upload-to-control').exists()).toBe(true);
    const options = (
      panel.findComponent({ name: 'BaseSelect' }).props('options') as { value: string }[]
    ).map((o) => o.value);
    expect(options).toEqual(['libre']);
    expect(panel.text()).not.toMatch(/Descargar|Eliminar|Ver evidencia/);

    await find(wrapper, 'unlink-evidence').trigger('click');
    await tick();
    expect(evidenceService.unlinkControl).toHaveBeenCalledWith('vinculada', 'k1');
    expect(panel.findAll('[data-testid="linked-evidence"]')).toHaveLength(0);
  });

  it('si la subida queda sin respuesta avisa que puede haberse guardado y actualiza la lista', async () => {
    evidenceService.upload.mockRejectedValue({ code: 'ECONNABORTED' });
    const wrapper = await mountView('ORG_RESPONSIBLE');
    const input = wrapper.find('input[type="file"]');
    Object.defineProperty(input.element, 'files', {
      value: [new File(['x'], 'acta.pdf')],
      configurable: true,
    });
    evidenceService.getByEvaluation.mockResolvedValue({ data: [evidence('guardada', ['k1'])] });

    await find(wrapper, 'upload-to-control').trigger('click');
    await tick();

    expect(find(wrapper, 'evidence-unconfirmed').text()).toContain(
      'Puede que el archivo se haya guardado igual',
    );
    expect(find(wrapper, 'linked-evidence').text()).toContain('guardada.pdf');
  });

  it('avisa cuando una evidencia vinculada supera los límites del antivirus', async () => {
    evidenceService.getByEvaluation.mockResolvedValue({
      data: [evidence('enorme', ['k1'], { scanStatus: 'QUARANTINED', notAnalyzable: true })],
    });
    const wrapper = await mountView('ORG_RESPONSIBLE');

    expect(find(wrapper, 'evidence-scan').text()).toContain('supera los límites del antivirus');
  });

  it.each([
    ['ENCRYPTED', 'tiene contenido cifrado o protegido'],
    ['UNREADABLE', 'tiene un comprimido que el antivirus no puede abrir'],
  ])('dice el motivo cuando no se puede analizar entera (%s)', async (cause, reason) => {
    evidenceService.getByEvaluation.mockResolvedValue({
      data: [
        evidence('cerrada', ['k1'], {
          scanStatus: 'QUARANTINED',
          notAnalyzable: true,
          notAnalyzableCause: cause,
        }),
      ],
    });
    const wrapper = await mountView('ORG_RESPONSIBLE');

    expect(find(wrapper, 'evidence-scan').text()).toContain(reason);
    expect(find(wrapper, 'evidence-scan').text()).not.toContain('límites');
  });

  it('en un control que no está en «Cumple» conserva los vínculos y no deja adjuntar', async () => {
    evaluationsService.getResponses.mockResolvedValue({
      data: [{ controlId: 'k1', compliant: false }],
    });

    const wrapper = await mountView('ORG_RESPONSIBLE');

    expect(find(wrapper, 'evidence-needs-compliant').text()).toContain('se conservan');
    expect(find(wrapper, 'upload-to-control').exists()).toBe(false);
    expect(find(wrapper, 'reuse-evidence').exists()).toBe(false);
    expect(find(wrapper, 'unlink-evidence').exists()).toBe(true);
  });

  it('con la evaluación en auditoría solo consulta', async () => {
    evaluationsService.getById.mockResolvedValue({
      data: { id: 'eval-1', name: 'E', status: 'IN_AUDIT', catalogVersion: '5.0' },
    });

    const wrapper = await mountView('ORG_RESPONSIBLE');

    expect(find(wrapper, 'upload-to-control').exists()).toBe(false);
    expect(find(wrapper, 'unlink-evidence').exists()).toBe(false);
    expect(find(wrapper, 'org-comment-add').exists()).toBe(false);
    expect(find(wrapper, 'org-comment-edit').exists()).toBe(false);
    expect(wrapper.findAll('[data-testid="org-comment"]')).toHaveLength(2);
  });
});

describe('Evidencia y comentarios para el evaluador', () => {
  it('adjunta recién cuando el «Cumple» quedó guardado', async () => {
    evaluationsService.getResponses.mockResolvedValue({ data: [] });
    const wrapper = await mountView('INTERNAL_EVALUATOR');
    expect(find(wrapper, 'upload-to-control').exists()).toBe(false);

    await wrapper.findAll('[role="radio"]')[0].trigger('click');
    expect(find(wrapper, 'upload-to-control').exists()).toBe(false);
    await tick(AUTOSAVE_DELAY_MS);

    expect(evaluationsService.saveProgress).toHaveBeenCalledTimes(1);
    expect(find(wrapper, 'upload-to-control').exists()).toBe(true);
  });

  it('ve los comentarios del responsable sin poder tocarlos', async () => {
    const wrapper = await mountView('INTERNAL_EVALUATOR');

    expect(find(wrapper, 'respond-read-only').exists()).toBe(false);
    expect(find(wrapper, 'save-progress').exists()).toBe(true);
    expect(wrapper.findAll('[data-testid="org-comment"]')).toHaveLength(2);
    expect(find(wrapper, 'org-comment-add').exists()).toBe(false);
    expect(find(wrapper, 'org-comment-edit').exists()).toBe(false);
  });
});
