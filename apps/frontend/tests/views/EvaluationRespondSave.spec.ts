import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { mount, enableAutoUnmount } from '@vue/test-utils';
import { setActivePinia, createPinia } from 'pinia';
import { installMemoryStorage } from '../helpers/memoryStorage';

const evaluationsService = vi.hoisted(() => ({
  getById: vi.fn(),
  getResponses: vi.fn(),
  saveProgress: vi.fn(),
  getSubcategoryComments: vi.fn(),
  getOrgComments: vi.fn().mockResolvedValue({ data: [] }),
  getFlags: vi.fn(),
  calculateMaturity: vi.fn(),
  getResults: vi.fn(),
}));
const catalogService = vi.hoisted(() => ({ getByVersion: vi.fn() }));
const notification = vi.hoisted(() => ({ success: vi.fn(), error: vi.fn() }));
const router = vi.hoisted(() => ({ push: vi.fn(), guard: null as null | (() => unknown) }));

vi.mock('@/services/resources', () => ({ evaluationsService, catalogService }));
vi.mock('@/composables/useUtils', () => ({ useNotification: () => notification }));
vi.mock('vue-router', () => ({
  useRoute: () => ({ params: { id: 'eval-1' } }),
  useRouter: () => ({ push: router.push }),
  onBeforeRouteLeave: (guard: () => unknown) => (router.guard = guard),
}));

import EvaluationRespondView from '@/views/evaluations/EvaluationRespondView.vue';
import { useAuthStore } from '@/stores/auth';
import { AUTOSAVE_DELAY_MS, AUTOSAVE_RETRY_MS } from '@/composables/useEvaluationAutosave';
import { flushPendingSaves, setForcedExit } from '@/utils/pendingSaves';
import type { SaveProgressRequest } from '@/types';

enableAutoUnmount(afterEach);

const DRAFT_KEY = 'prisma:evaluation-draft:user-1:eval-1';

const control = (id: string, targetLevel: number) => ({
  id,
  code: id.toUpperCase(),
  description: id,
  targetLevel,
});

function catalogWith(controls: ReturnType<typeof control>[]) {
  return {
    functions: [
      {
        id: 'f1',
        name: 'Gobernar',
        categories: [
          {
            id: 'c1',
            name: 'Contexto',
            subcategories: [
              { id: 'sub-1', name: 'Misión', requirements: [{ id: 'r1', code: 'R1', controls }] },
            ],
          },
        ],
      },
    ],
  };
}

const ok = { data: { changed: 1, auditEntryRecorded: false, conflicts: [] } };
const networkError = () => Promise.reject(new Error('Network Error'));
const httpError = (status: number) =>
  Promise.reject(Object.assign(new Error('x'), { response: { status, data: {} } }));

const response = (controlId: string, compliant: boolean, observations = '') => ({
  controlId,
  compliant,
  observations,
});

const tick = (ms = 0) => vi.advanceTimersByTimeAsync(ms);

async function mountView(userId = 'user-1') {
  setActivePinia(createPinia());
  useAuthStore().user = { id: userId } as never;
  const wrapper = mount(EvaluationRespondView, { global: { stubs: { RouterLink: true } } });
  await tick();
  return wrapper;
}

type Wrapper = Awaited<ReturnType<typeof mountView>>;

const radios = (w: Wrapper) => w.findAll('[role="radio"]');
const answerYes = (w: Wrapper) => radios(w)[0].trigger('click');
const answerNo = (w: Wrapper) => radios(w)[1].trigger('click');
const next = (w: Wrapper) => w.find('[data-testid="next-or-finish"]').trigger('click');
const manualSave = async (w: Wrapper) => {
  await w.find('[data-testid="save-progress"]').trigger('click');
  await tick();
};
const status = (w: Wrapper) => w.find('[data-testid="save-status"]').text();
const requests = () =>
  evaluationsService.saveProgress.mock.calls.map((c) => c[1] as SaveProgressRequest);
const draft = () => JSON.parse(window.localStorage.getItem(DRAFT_KEY) ?? 'null');

describe('EvaluationRespondView: guardado de la evaluación', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    vi.clearAllMocks();
    installMemoryStorage();
    router.guard = null;
    evaluationsService.getById.mockResolvedValue({
      data: { id: 'eval-1', name: 'Eval', status: 'IN_PROGRESS', catalogVersion: '5.0' },
    });
    evaluationsService.getResponses.mockResolvedValue({ data: [] });
    evaluationsService.getSubcategoryComments.mockResolvedValue({ data: [] });
    evaluationsService.getFlags.mockResolvedValue({ data: [] });
    evaluationsService.saveProgress.mockResolvedValue(ok);
    evaluationsService.calculateMaturity.mockResolvedValue({});
    evaluationsService.getResults.mockResolvedValue({ data: [] });
    catalogService.getByVersion.mockResolvedValue({
      data: catalogWith([control('ctl-1', 1), control('ctl-2', 1)]),
    });
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.restoreAllMocks();
  });

  it('autoguarda agrupando los cambios, sin guardado manual, e informa el estado', async () => {
    const wrapper = await mountView();
    expect(status(wrapper)).toBe('Guardado');

    await answerYes(wrapper);
    await next(wrapper);
    await answerNo(wrapper);
    await tick(AUTOSAVE_DELAY_MS - 1);
    expect(evaluationsService.saveProgress).not.toHaveBeenCalled();
    expect(status(wrapper)).toBe('Cambios sin guardar');

    let finish!: (value: unknown) => void;
    evaluationsService.saveProgress.mockReturnValue(new Promise((r) => (finish = r)));
    await tick(1);
    expect(status(wrapper)).toBe('Guardando…');
    finish(ok);
    await tick();

    expect(requests()).toHaveLength(1);
    expect(requests()[0].mode).toBe('AUTO');
    expect(requests()[0].responses.map((r) => [r.controlId, r.compliant])).toEqual([
      ['ctl-1', true],
      ['ctl-2', false],
    ]);
    expect(status(wrapper)).toBe('Guardado');
    expect(draft()).toBeNull();
  });

  it('165 respuestas se guardan con un único pedido manual', async () => {
    const controls = Array.from({ length: 165 }, (_, i) => control(`ctl-${i}`, 1));
    catalogService.getByVersion.mockResolvedValue({ data: catalogWith(controls) });
    const wrapper = await mountView();
    for (let i = 0; i < 165; i++) {
      await answerYes(wrapper);
      if (i < 164) await next(wrapper);
    }

    await manualSave(wrapper);

    const manual = requests().filter((r) => r.mode === 'MANUAL');
    expect(manual).toHaveLength(1);
    expect(requests().flatMap((r) => r.responses)).toHaveLength(165);
  });

  it('el guardado manual sin cambios pide registrar lo autoguardado y no reenvía respuestas', async () => {
    evaluationsService.getResponses.mockResolvedValue({ data: [response('ctl-1', true)] });
    const wrapper = await mountView();

    await manualSave(wrapper);

    expect(requests()).toEqual([{ mode: 'MANUAL', responses: [], subcategoryComments: [] }]);
    expect(notification.success).toHaveBeenCalled();
  });

  it('sin conexión conserva el respaldo, lo recupera al recargar y lo borra al confirmar', async () => {
    evaluationsService.saveProgress.mockImplementation(networkError);
    const first = await mountView();
    await answerYes(first);
    await tick(AUTOSAVE_DELAY_MS);

    expect(status(first)).toContain('Sin conexión');
    expect(draft().responses['ctl-1'].value.compliant).toBe(true);
    first.unmount();

    evaluationsService.saveProgress.mockClear();
    evaluationsService.saveProgress.mockResolvedValue(ok);
    const reloaded = await mountView();

    expect(reloaded.find('[data-testid="draft-recovered"]').text()).toContain('1 cambios');
    await tick(AUTOSAVE_DELAY_MS);
    expect(requests()[0].responses[0]).toMatchObject({ controlId: 'ctl-1', compliant: true });
    expect(draft()).toBeNull();
    expect(status(reloaded)).toBe('Guardado');
  });

  it('reintenta solo cuando falta conexión', async () => {
    evaluationsService.saveProgress.mockImplementationOnce(networkError);
    const wrapper = await mountView();
    await answerYes(wrapper);
    await tick(AUTOSAVE_DELAY_MS);

    await tick(AUTOSAVE_RETRY_MS);

    expect(requests()).toHaveLength(2);
    expect(status(wrapper)).toBe('Guardado');
  });

  it('un rechazo del servidor no se reintenta en bucle y conserva el respaldo', async () => {
    evaluationsService.saveProgress.mockImplementation(() => httpError(400));
    const wrapper = await mountView();
    await answerYes(wrapper);
    await tick(AUTOSAVE_DELAY_MS);

    await tick(AUTOSAVE_RETRY_MS * 3);

    expect(requests()).toHaveLength(1);
    expect(status(wrapper)).toContain('No se pudo guardar');
    expect(draft().responses['ctl-1']).toBeDefined();
  });

  it('si se perdió la respuesta del servidor, lo ya enviado no cuenta como conflicto', async () => {
    evaluationsService.saveProgress.mockImplementationOnce(networkError);
    const wrapper = await mountView();
    await answerYes(wrapper);
    await tick(AUTOSAVE_DELAY_MS);

    await answerNo(wrapper);
    await tick(AUTOSAVE_DELAY_MS);

    expect(requests()[1].responses[0].expected).toEqual([
      { answered: false, compliant: false, observations: '' },
      { answered: true, compliant: true, observations: '' },
    ]);
  });

  async function reloadWithConflict() {
    window.localStorage.setItem(
      DRAFT_KEY,
      JSON.stringify({
        responses: {
          'ctl-1': {
            value: { answered: true, compliant: true, observations: 'mía' },
            expected: [{ answered: false, compliant: false, observations: '' }],
          },
        },
        comments: { 'sub-1': { value: 'mi comentario', expected: [''] } },
        savedAt: Date.now(),
      }),
    );
    evaluationsService.getResponses.mockResolvedValue({ data: [response('ctl-1', false)] });
    evaluationsService.getSubcategoryComments.mockResolvedValue({
      data: [{ subcategoryId: 'sub-1', comment: 'el de otro' }],
    });
    const wrapper = await mountView();
    // La pantalla retoma en la primera sin responder: se vuelve al control en conflicto.
    await wrapper.find('[data-testid="save-conflict"] button').trigger('click');
    return wrapper;
  }

  it('ante un cambio posterior del servidor avisa y no pisa nada', async () => {
    const wrapper = await reloadWithConflict();
    await tick(AUTOSAVE_DELAY_MS);

    expect(wrapper.findAll('[data-testid="save-conflict"]')).toHaveLength(2);
    expect(wrapper.find('[data-testid="save-conflicts"]').text()).toContain('el de otro');
    expect(evaluationsService.saveProgress).not.toHaveBeenCalled();
    expect(radios(wrapper)[1].attributes('aria-checked')).toBe('true');
    expect(radios(wrapper)[0].attributes('disabled')).toBeDefined();
    expect(draft().responses['ctl-1'].value.observations).toBe('mía');

    await manualSave(wrapper);
    expect(requests()[0].responses).toEqual([]);
    expect(notification.success).not.toHaveBeenCalled();
  });

  it('al elegir «el mío» se guarda sobre el valor del servidor; el otro se descarta', async () => {
    const wrapper = await reloadWithConflict();

    await wrapper.findAll('[data-testid="conflict-mine"]')[0].trigger('click');
    await wrapper.find('[data-testid="conflict-theirs"]').trigger('click');
    await tick(AUTOSAVE_DELAY_MS);

    expect(requests()).toHaveLength(1);
    expect(requests()[0].responses[0]).toEqual({
      controlId: 'ctl-1',
      compliant: true,
      observations: 'mía',
      expected: [{ answered: true, compliant: false, observations: '' }],
    });
    expect(requests()[0].subcategoryComments).toEqual([]);
    expect(wrapper.find('[data-testid="save-conflicts"]').exists()).toBe(false);
    expect(draft()).toBeNull();
  });

  it('muestra el conflicto que informa el servidor al guardar, y no finaliza', async () => {
    evaluationsService.saveProgress.mockResolvedValue({
      data: {
        changed: 0,
        auditEntryRecorded: false,
        conflicts: [
          {
            controlId: 'ctl-2',
            subcategoryId: null,
            response: response('ctl-2', false),
            comment: null,
            changedByName: 'Bruno Silva',
            changedAt: '2026-12-04T10:00:00Z',
          },
        ],
      },
    });
    const wrapper = await mountView();
    await next(wrapper);
    await answerYes(wrapper);

    await next(wrapper); // última pregunta: «Guardar y Finalizar»
    await tick();

    expect(wrapper.find('[data-testid="save-conflicts"]').text()).toContain('Bruno Silva');
    expect(radios(wrapper)[1].attributes('aria-checked')).toBe('true');
    expect(evaluationsService.calculateMaturity).not.toHaveBeenCalled();
    expect(router.push).not.toHaveBeenCalled();
  });

  it('el respaldo es por usuario', async () => {
    window.localStorage.setItem(
      DRAFT_KEY,
      JSON.stringify({
        responses: {
          'ctl-1': {
            value: { answered: true, compliant: true, observations: '' },
            expected: [{ answered: false }],
          },
        },
        comments: {},
        savedAt: Date.now(),
      }),
    );

    const other = await mountView('user-2');
    await tick(AUTOSAVE_DELAY_MS);

    expect(other.find('[data-testid="draft-recovered"]').exists()).toBe(false);
    expect(evaluationsService.saveProgress).not.toHaveBeenCalled();
    expect(draft().responses['ctl-1']).toBeDefined();
  });

  it('una observación sin respuesta queda en el navegador y se recupera', async () => {
    const first = await mountView();
    await first
      .findAll('button')
      .find((b) => b.text().includes('Agregar observación'))!
      .trigger('click');
    await first.find('textarea').setValue('pendiente de revisar');
    await tick(AUTOSAVE_DELAY_MS);

    expect(evaluationsService.saveProgress).not.toHaveBeenCalled();
    expect(status(first)).toContain('solo en este navegador');
    first.unmount();

    const reloaded = await mountView();
    expect((reloaded.find('textarea').element as HTMLTextAreaElement).value).toBe(
      'pendiente de revisar',
    );
  });

  it('con la evaluación ya cerrada avisa del respaldo y permite descartarlo, sin enviarlo', async () => {
    window.localStorage.setItem(
      DRAFT_KEY,
      JSON.stringify({
        responses: {},
        comments: { 'sub-1': { value: 'sin enviar', expected: [''] } },
        savedAt: Date.now(),
      }),
    );
    evaluationsService.getById.mockResolvedValue({
      data: { id: 'eval-1', status: 'APPROVED', catalogVersion: '5.0' },
    });
    const wrapper = await mountView();
    await tick(AUTOSAVE_DELAY_MS);

    expect(evaluationsService.saveProgress).not.toHaveBeenCalled();
    expect(draft().comments['sub-1']).toBeDefined();
    await wrapper.find('[data-testid="draft-stranded"] button').trigger('click');
    expect(draft()).toBeNull();
  });

  describe('marca automática «No cumple» (RF-EVA-05)', () => {
    const ABSENT = { answered: false, compliant: false, observations: '' };
    const marked = (ownCompliant: boolean | null, observations = '') => ({
      ...response('ctl-2', false, observations),
      automatic: true,
      ownCompliant,
    });
    const synced = (row: unknown, replacedAnswerOf: string | null = null) => ({
      data: {
        changed: 2,
        auditEntryRecorded: false,
        conflicts: [],
        synced: [{ controlId: 'ctl-2', response: row, replacedAnswerOf }],
      },
    });

    beforeEach(() => {
      catalogService.getByVersion.mockResolvedValue({
        data: catalogWith([control('ctl-1', 1), control('ctl-2', 2)]),
      });
    });

    async function openMarkedControl(wrapper: Wrapper) {
      const link = wrapper.findAll('button').find((b) => b.text().includes('CTL-2'))!;
      await link.trigger('click');
    }

    it('se autoguarda con la respuesta que la provoca, sin pedidos de más', async () => {
      evaluationsService.saveProgress.mockResolvedValue(synced(marked(null)));
      const wrapper = await mountView();
      await answerNo(wrapper);
      await tick(AUTOSAVE_DELAY_MS * 3);

      expect(requests()).toHaveLength(1);
      expect(requests()[0].mode).toBe('AUTO');
      expect(requests()[0].responses.map((r) => r.controlId)).toEqual(['ctl-1']);
      expect(status(wrapper)).toBe('Guardado');
      expect(draft()).toBeNull();
      expect(wrapper.find('[data-testid="replaced-answers"]').exists()).toBe(false);
    });

    it('avisa si reemplaza el «Cumple» de otra persona y al revertir vuelve, sin conflicto', async () => {
      evaluationsService.getResponses.mockResolvedValue({ data: [response('ctl-2', true)] });
      evaluationsService.saveProgress.mockResolvedValueOnce(synced(marked(true), 'Bruno Silva'));
      const wrapper = await mountView();
      // Retoma en el control sin responder.
      await answerNo(wrapper);
      await tick(AUTOSAVE_DELAY_MS * 3);

      expect(wrapper.find('[data-testid="replaced-answers"]').text()).toContain('Bruno Silva');
      expect(requests()).toHaveLength(1);

      evaluationsService.saveProgress.mockResolvedValueOnce(synced(response('ctl-2', true)));
      await answerYes(wrapper);
      await tick(AUTOSAVE_DELAY_MS * 3);

      expect(requests()).toHaveLength(2);
      expect(requests()[1].responses.map((r) => r.controlId)).toEqual(['ctl-1']);
      expect(wrapper.find('[data-testid="replaced-answers"]').exists()).toBe(false);
      expect(wrapper.find('[data-testid="save-conflicts"]').exists()).toBe(false);
      expect(status(wrapper)).toBe('Guardado');
    });

    it('al recargar no envía nada por su cuenta; revertir envía solo la respuesta que cambia', async () => {
      evaluationsService.getResponses.mockResolvedValue({
        data: [response('ctl-1', false), marked(true)],
      });
      const wrapper = await mountView();
      await tick(AUTOSAVE_DELAY_MS * 3);
      await manualSave(wrapper);
      expect(requests()).toEqual([{ mode: 'MANUAL', responses: [], subcategoryComments: [] }]);

      evaluationsService.saveProgress.mockResolvedValueOnce(synced(response('ctl-2', true)));
      await answerYes(wrapper);
      await tick(AUTOSAVE_DELAY_MS * 3);

      expect(requests()[1].responses.map((r) => r.controlId)).toEqual(['ctl-1']);
      expect(requests()).toHaveLength(2);
      await next(wrapper);
      expect(radios(wrapper)[0].attributes('aria-checked')).toBe('true');
    });

    it('una marca sin respuesta propia desaparece al revertir', async () => {
      evaluationsService.getResponses.mockResolvedValue({
        data: [response('ctl-1', false), marked(null)],
      });
      evaluationsService.saveProgress.mockResolvedValue(synced(null));
      const wrapper = await mountView();

      await answerYes(wrapper);
      await tick(AUTOSAVE_DELAY_MS * 3);
      await next(wrapper);

      expect(requests()).toHaveLength(1);
      expect(radios(wrapper).map((r) => r.attributes('aria-checked'))).toEqual(['false', 'false']);
      expect(status(wrapper)).toBe('Guardado');
    });

    it('la respuesta propia dada antes de la marca también se envía y se conserva', async () => {
      const wrapper = await mountView();
      await next(wrapper);
      await answerYes(wrapper);
      await wrapper
        .findAll('button')
        .find((b) => b.text().includes('Anterior'))!
        .trigger('click');
      await answerNo(wrapper);
      await tick(AUTOSAVE_DELAY_MS);

      expect(
        requests()[0]
          .responses.map((r) => [r.controlId, r.compliant])
          .sort(),
      ).toEqual([
        ['ctl-1', false],
        ['ctl-2', true],
      ]);
    });

    it('la observación de un control marcado sin respuesta se guarda como observación', async () => {
      evaluationsService.getResponses.mockResolvedValue({
        data: [response('ctl-1', false), marked(null)],
      });
      evaluationsService.getFlags.mockResolvedValue({ data: [{ controlId: 'ctl-2' }] });
      evaluationsService.saveProgress.mockResolvedValue(synced(marked(null, 'pendiente')));
      const wrapper = await mountView();
      await openMarkedControl(wrapper);
      await wrapper
        .findAll('button')
        .find((b) => b.text().includes('Agregar observación'))!
        .trigger('click');

      await wrapper.find('textarea').setValue('pendiente');
      await tick(AUTOSAVE_DELAY_MS * 3);

      expect(requests()).toHaveLength(1);
      expect(requests()[0].responses).toEqual([
        {
          controlId: 'ctl-2',
          compliant: false,
          observations: 'pendiente',
          expected: [ABSENT],
          noteOnly: true,
        },
      ]);
      expect(status(wrapper)).toBe('Guardado');
    });
  });

  describe('vencimiento del respaldo local (30 días)', () => {
    const DAY = 24 * 60 * 60 * 1000;
    const stored = (savedAt?: number) =>
      JSON.stringify({
        responses: {
          'ctl-1': {
            value: { answered: true, compliant: true, observations: '' },
            expected: [{ answered: false }],
          },
        },
        comments: {},
        savedAt,
      });

    it('descarta los vencidos de cualquier usuario y evaluación, y nada más', async () => {
      const storage = window.localStorage;
      storage.setItem(DRAFT_KEY, stored(Date.now() - 31 * DAY));
      storage.setItem('prisma:evaluation-draft:otro:eval-9', stored(Date.now() - 31 * DAY));
      storage.setItem('prisma:evaluation-draft:otro:sin-fecha', stored());
      storage.setItem('prisma:evaluation-draft:otro:eval-8', stored(Date.now() - 29 * DAY));
      storage.setItem('otra-clave', 'x');

      const wrapper = await mountView();
      await tick(AUTOSAVE_DELAY_MS);

      expect(wrapper.find('[data-testid="draft-recovered"]').exists()).toBe(false);
      expect(evaluationsService.saveProgress).not.toHaveBeenCalled();
      const keys = Array.from({ length: storage.length }, (_, i) => storage.key(i));
      expect(keys.sort()).toEqual(['otra-clave', 'prisma:evaluation-draft:otro:eval-8']);
    });

    it('cuenta desde el último cambio: recargar o reintentar no lo renueva', async () => {
      evaluationsService.saveProgress.mockImplementation(networkError);
      const first = await mountView();
      await answerYes(first);
      const written = draft().savedAt;
      first.unmount();

      vi.setSystemTime(Date.now() + 10 * DAY);
      const reloaded = await mountView();
      await tick(AUTOSAVE_DELAY_MS + AUTOSAVE_RETRY_MS);
      expect(draft().savedAt).toBe(written);

      // La pantalla retoma en la segunda pregunta, todavía sin responder.
      await answerYes(reloaded);
      expect(draft().savedAt).toBeGreaterThan(written);
    });
  });

  function unload() {
    const event = new Event('beforeunload', { cancelable: true });
    window.dispatchEvent(event);
    return event.defaultPrevented;
  }

  it('avisa al cerrar o recargar solo si hay cambios sin confirmar', async () => {
    const wrapper = await mountView();
    expect(unload()).toBe(false);

    await answerYes(wrapper);
    expect(unload()).toBe(true);

    await tick(AUTOSAVE_DELAY_MS);
    expect(unload()).toBe(false);
  });

  it('en un cierre de sesión no retiene la salida y deja el respaldo local', async () => {
    const wrapper = await mountView();
    await answerYes(wrapper);

    setForcedExit(true);

    expect(unload()).toBe(false);
    expect(window.localStorage.getItem(DRAFT_KEY)).not.toBeNull();
    setForcedExit(false);
  });

  it('al navegar a otra pantalla guarda primero y solo pregunta si no pudo', async () => {
    const confirm = vi.spyOn(window, 'confirm').mockReturnValue(false);
    const wrapper = await mountView();
    await answerYes(wrapper);

    await expect(router.guard!()).resolves.toBe(true);
    expect(requests()).toHaveLength(1);
    expect(confirm).not.toHaveBeenCalled();

    evaluationsService.saveProgress.mockImplementation(networkError);
    await answerNo(wrapper);
    await expect(router.guard!()).resolves.toBe(false);
    expect(confirm).toHaveBeenCalled();
  });

  it('permite vaciar lo pendiente desde fuera de la pantalla', async () => {
    const wrapper = await mountView();
    await answerYes(wrapper);

    await expect(flushPendingSaves()).resolves.toBe(true);
    expect(requests()[0].mode).toBe('AUTO');

    evaluationsService.saveProgress.mockImplementation(networkError);
    await answerNo(wrapper);
    await expect(flushPendingSaves()).resolves.toBe(false);

    wrapper.unmount();
    await expect(flushPendingSaves()).resolves.toBe(true);
  });
});
