import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils';

const improvementService = vi.hoisted(() => ({
  getByEvaluation: vi.fn(),
  getBaseline: vi.fn(),
  getSuggestions: vi.fn(),
  getRemediationTips: vi.fn(),
  requestTipsAsync: vi.fn(),
  requestTipsBatch: vi.fn(),
  sendSuggestionFeedback: vi.fn(),
  create: vi.fn(),
  update: vi.fn(),
}));
const aiJobsService = vi.hoisted(() => ({
  get: vi.fn(),
  listMine: vi.fn(),
  cancel: vi.fn(),
  getMany: vi.fn(),
  cancelBatch: vi.fn(),
}));
const evaluationsService = vi.hoisted(() => ({ getById: vi.fn(), getResults: vi.fn() }));
const planDeadlinesService = vi.hoisted(() => ({ get: vi.fn() }));
const auth = vi.hoisted(() => ({ hasAnyRole: vi.fn() }));
const notification = vi.hoisted(() => ({ success: vi.fn(), error: vi.fn() }));

const reportsService = vi.hoisted(() => ({
  exportImprovementPlanPDF: vi.fn(),
  exportImprovementPlanExcel: vi.fn(),
}));
const saveBlob = vi.hoisted(() => vi.fn());

vi.mock('@/services/resources', () => ({
  improvementService,
  evaluationsService,
  planDeadlinesService,
  reportsService,
  aiJobsService,
}));
vi.mock('@/stores/auth', () => ({ useAuthStore: () => auth }));
vi.mock('@/utils/files', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/utils/files')>()),
  saveBlob,
}));
vi.mock('@/composables/useUtils', () => ({ useNotification: () => notification }));
vi.mock('vue-router', () => ({ useRoute: () => ({ params: { evaluationId: 'eval-1' } }) }));

import ImprovementView from '@/views/improvement/ImprovementView.vue';
import { installMemoryStorage } from '../helpers/memoryStorage';

const plan = (
  id: string,
  priority: string,
  status: string,
  extra: Record<string, unknown> = {},
) => ({
  id,
  evaluationId: 'eval-1',
  controlId: `c-${id}`,
  action: `Acción ${id}`,
  responsible: 'Ana',
  priority,
  status,
  dueDate: '2026-12-31',
  comments: null,
  createdAt: '2026-11-01T00:00:00Z',
  ...extra,
});

async function mountView() {
  const wrapper = mount(ImprovementView, {
    attachTo: document.body,
    global: {
      stubs: { RouterLink: true, BaselineComplianceChart: true, BaselineShiftChart: true },
    },
  });
  await flushPromises();
  return wrapper;
}

const bar = (key: string) =>
  document.body.querySelector<HTMLElement>(`[data-test="progress-${key}"]`)!;
const valueOf = (key: string) =>
  bar(key).querySelector('[role="progressbar"]')!.getAttribute('aria-valuenow');

beforeEach(() => {
  vi.clearAllMocks();
  // «Hoy» fijo (solo Date, los timers siguen reales para flushPromises): 09/11/2026.
  vi.useFakeTimers({ toFake: ['Date'] });
  vi.setSystemTime(new Date(2026, 10, 9, 12, 0, 0));
  document.body.innerHTML = '';
  auth.hasAnyRole.mockReturnValue(true);
  evaluationsService.getById.mockResolvedValue({ data: { status: 'IN_PROGRESS' } });
  planDeadlinesService.get.mockResolvedValue({
    data: { highMonths: 3, mediumMonths: 6, lowMonths: 12 },
  });
  improvementService.getByEvaluation.mockResolvedValue({ data: [] });
  improvementService.getBaseline.mockResolvedValue({
    data: {
      summary: {
        total: 0,
        replanned: 0,
        averageShiftDays: null,
        priorityChanged: 0,
        responsibleChanged: 0,
        onTime: 0,
        late: 0,
        delayed: 0,
        plannedDue: 0,
        completed: 0,
        plannedPercent: null,
        actualPercent: null,
        deviationPoints: null,
      },
      items: [],
    },
  });
  evaluationsService.getResults.mockResolvedValue({ data: [] });
  improvementService.update.mockResolvedValue({ data: {} });
  improvementService.create.mockResolvedValue({ data: {} });
  improvementService.sendSuggestionFeedback.mockResolvedValue({ data: undefined });
  aiJobsService.listMine.mockResolvedValue({ data: [] });
  aiJobsService.get.mockReset();
  installMemoryStorage();
});

afterEach(() => {
  vi.useRealTimers();
});

const buttonWithText = (text: string) =>
  Array.from(document.body.querySelectorAll<HTMLButtonElement>('button')).find(
    (b) => b.textContent?.trim() === text,
  );

async function openEditorFor(index = 0) {
  document.body.querySelectorAll<HTMLElement>('button[title="Editar acción"]')[index].click();
  await flushPromises();
}

function setValue(el: HTMLInputElement | HTMLTextAreaElement, value: string) {
  el.value = value;
  el.dispatchEvent(new Event('input'));
}

const editCommentsBox = () =>
  Array.from(document.body.querySelectorAll<HTMLTextAreaElement>('textarea')).find((t) =>
    t.placeholder.includes('Vacío para borrar'),
  )!;
const editResponsible = () =>
  document.body.querySelector<HTMLInputElement>('input[placeholder="Nombre del responsable"]')!;
const editDate = () => document.body.querySelector<HTMLInputElement>('input[type="date"]')!;
const selectLabeled = (wrapper: VueWrapper, label: string) =>
  wrapper.findAllComponents({ name: 'BaseSelect' }).find((s) => s.props('label') === label)!;

describe('ImprovementView: avance de remediación (PRI-307)', () => {
  it('muestra el porcentaje global y por prioridad con «X de Y cerradas»', async () => {
    improvementService.getByEvaluation.mockResolvedValue({
      data: [
        plan('1', 'HIGH', 'COMPLETED'),
        plan('2', 'HIGH', 'PENDING'),
        plan('3', 'MEDIUM', 'COMPLETED'),
        plan('4', 'LOW', 'IN_PROGRESS'),
      ],
    });
    await mountView();

    expect(valueOf('overall')).toBe('50');
    expect(valueOf('HIGH')).toBe('50');
    expect(valueOf('MEDIUM')).toBe('100');
    expect(valueOf('LOW')).toBe('0');
    expect(bar('HIGH').textContent).toContain('1 de 2 cerradas');
    expect(bar('overall').textContent).toContain('2 de 4 cerradas');
  });

  it('una prioridad sin acciones dice «Sin acciones»', async () => {
    improvementService.getByEvaluation.mockResolvedValue({
      data: [plan('1', 'HIGH', 'COMPLETED')],
    });
    await mountView();

    expect(bar('MEDIUM').textContent).toContain('Sin acciones');
    expect(bar('LOW').textContent).toContain('Sin acciones');
    expect(bar('HIGH').textContent).toContain('100 %');
  });

  it('sin ninguna acción muestra un estado vacío coherente y ninguna barra', async () => {
    await mountView();

    expect(document.body.querySelector('[data-test="progress-empty"]')).not.toBeNull();
    expect(document.body.querySelector('[role="progressbar"]')).toBeNull();
    expect(document.body.textContent).toContain('No hay planes de mejora registrados');
  });

  it('una acción vencida no cuenta como cerrada', async () => {
    improvementService.getByEvaluation.mockResolvedValue({
      data: [plan('1', 'HIGH', 'OVERDUE'), plan('2', 'HIGH', 'COMPLETED')],
    });
    await mountView();

    expect(valueOf('HIGH')).toBe('50');
  });

  it('completar una acción sube las barras sin recargar la página', async () => {
    const pending = [plan('1', 'HIGH', 'PENDING'), plan('2', 'LOW', 'PENDING')];
    const done = [plan('1', 'HIGH', 'COMPLETED'), plan('2', 'LOW', 'PENDING')];
    improvementService.getByEvaluation.mockResolvedValueOnce({ data: pending });
    improvementService.getByEvaluation.mockResolvedValueOnce({ data: done });
    const wrapper = await mountView();
    expect(valueOf('HIGH')).toBe('0');

    // El cambio de estado vuelve a pedir la lista (como lo hace el select de estado).
    const select = wrapper.findAllComponents({ name: 'BaseSelect' })[0];
    select.vm.$emit('update:modelValue', 'COMPLETED');
    await flushPromises();

    expect(improvementService.update).toHaveBeenCalledWith('1', { status: 'COMPLETED' });
    expect(valueOf('HIGH')).toBe('100');
    expect(valueOf('overall')).toBe('50');
  });

  it('las tarjetas de conteo por estado se mantienen', async () => {
    improvementService.getByEvaluation.mockResolvedValue({ data: [plan('1', 'HIGH', 'PENDING')] });
    await mountView();

    for (const title of ['Pendientes', 'En curso', 'Realizadas', 'Vencidas']) {
      expect(document.body.textContent).toContain(title);
    }
  });

  it('el bloque tiene un título accesible', async () => {
    await mountView();

    const section = document.body.querySelector('section[aria-labelledby]')!;
    const title = document.getElementById(section.getAttribute('aria-labelledby')!)!;
    expect(title.textContent).toContain('Avance de remediación');
  });
});

describe('ImprovementView: comentarios del ítem (PRI-303)', () => {
  const MAX = 2000;

  async function openCreateModal() {
    const wrapper = await mountView();
    const open = wrapper.findAll('button').find((b) => b.text().includes('Nueva Acción'))!;
    await open.trigger('click');
    await flushPromises();
    return wrapper;
  }

  function fillRequired() {
    const inputs = Array.from(document.body.querySelectorAll<HTMLInputElement>('input'));
    const set = (el: HTMLInputElement, value: string) => {
      el.value = value;
      el.dispatchEvent(new Event('input'));
    };
    set(
      inputs.find((i) => i.placeholder.includes('Describa'))!,
      'Acción nueva',
    );
    set(
      inputs.find((i) => i.placeholder.includes('responsable'))!,
      'Juan',
    );
    set(
      inputs.find((i) => i.type === 'date')!,
      '2026-12-31',
    );
  }

  const commentsBox = () =>
    Array.from(document.body.querySelectorAll<HTMLTextAreaElement>('textarea')).find((t) =>
      t.placeholder.includes('Notas'),
    )!;

  const modalButton = (text: string) =>
    Array.from(document.body.querySelectorAll<HTMLButtonElement>('button')).find(
      (b) => b.textContent?.trim() === text,
    )!;

  it('el formulario de alta tiene un campo de comentarios y los envía al crear', async () => {
    await openCreateModal();
    fillRequired();
    commentsBox().value = 'Esperar el presupuesto';
    commentsBox().dispatchEvent(new Event('input'));
    modalButton('Crear').click();
    await flushPromises();

    expect(improvementService.create).toHaveBeenCalledTimes(1);
    expect(improvementService.create.mock.calls[0][0]).toMatchObject({
      action: 'Acción nueva',
      comments: 'Esperar el presupuesto',
    });
  });

  it('crear sin comentarios sigue funcionando', async () => {
    await openCreateModal();
    fillRequired();
    modalButton('Crear').click();
    await flushPromises();

    expect(improvementService.create).toHaveBeenCalledTimes(1);
    expect(notification.success).toHaveBeenCalled();
  });

  it('un comentario de más de 2000 caracteres se rechaza antes de enviar', async () => {
    await openCreateModal();
    fillRequired();
    commentsBox().value = 'x'.repeat(MAX + 1);
    commentsBox().dispatchEvent(new Event('input'));
    modalButton('Crear').click();
    await flushPromises();

    expect(improvementService.create).not.toHaveBeenCalled();
    expect(document.body.textContent).toContain('no pueden superar los 2000 caracteres');
  });

  it('uno de exactamente 2000 caracteres se acepta', async () => {
    await openCreateModal();
    fillRequired();
    commentsBox().value = 'x'.repeat(MAX);
    commentsBox().dispatchEvent(new Event('input'));
    modalButton('Crear').click();
    await flushPromises();

    expect(improvementService.create).toHaveBeenCalledTimes(1);
  });

  it('si el backend rechaza la creación muestra su mensaje', async () => {
    improvementService.create.mockRejectedValue({
      response: { data: { message: 'Error de validación' } },
    });
    await openCreateModal();
    fillRequired();
    modalButton('Crear').click();
    await flushPromises();

    expect(notification.error).toHaveBeenCalledWith('Error de validación');
  });

  it('cada ítem muestra su comentario cuando existe y no cuando falta', async () => {
    improvementService.getByEvaluation.mockResolvedValue({
      data: [
        plan('1', 'HIGH', 'PENDING', { comments: 'Depende del área legal' }),
        plan('2', 'LOW', 'PENDING'),
      ],
    });
    await mountView();

    const shown = document.body.querySelectorAll('[data-test="plan-comments"]');
    expect(shown).toHaveLength(1);
    expect(shown[0].textContent).toContain('Depende del área legal');
  });

  // Desde PRI-305 los comentarios se editan en el modal «Editar acción».
  it('editar el comentario de un ítem existente lo guarda y recarga la lista', async () => {
    improvementService.getByEvaluation.mockResolvedValue({
      data: [plan('1', 'HIGH', 'PENDING', { comments: 'viejo' })],
    });
    await mountView();
    await openEditorFor(0);

    expect(editCommentsBox().value).toBe('viejo');
    setValue(editCommentsBox(), 'nuevo');
    modalButton('Guardar cambios').click();
    await flushPromises();

    expect(improvementService.update).toHaveBeenCalledWith('1', { comments: 'nuevo' });
    expect(notification.success).toHaveBeenCalledWith('Acción actualizada');
    expect(improvementService.getByEvaluation).toHaveBeenCalledTimes(2);
  });

  it('dejar el campo vacío borra el comentario (viaja como cadena vacía, no como null)', async () => {
    improvementService.getByEvaluation.mockResolvedValue({
      data: [plan('1', 'HIGH', 'PENDING', { comments: 'borrar' })],
    });
    await mountView();
    await openEditorFor(0);

    setValue(editCommentsBox(), '');
    modalButton('Guardar cambios').click();
    await flushPromises();

    expect(improvementService.update).toHaveBeenCalledWith('1', { comments: '' });
  });

  it('un ítem creado antes de la migración (sin comentario) se puede editar', async () => {
    improvementService.getByEvaluation.mockResolvedValue({
      data: [plan('1', 'HIGH', 'PENDING', { comments: undefined })],
    });
    await mountView();
    await openEditorFor(0);

    expect(editCommentsBox().value).toBe('');
    setValue(editCommentsBox(), 'primer comentario');
    modalButton('Guardar cambios').click();
    await flushPromises();

    expect(improvementService.update).toHaveBeenCalledWith('1', { comments: 'primer comentario' });
  });

  it('un comentario demasiado largo al editar muestra el error y no llama al servicio', async () => {
    improvementService.getByEvaluation.mockResolvedValue({ data: [plan('1', 'HIGH', 'PENDING')] });
    await mountView();
    await openEditorFor(0);

    setValue(editCommentsBox(), 'x'.repeat(MAX + 1));
    modalButton('Guardar cambios').click();
    await flushPromises();

    expect(improvementService.update).not.toHaveBeenCalled();
    expect(document.body.textContent).toContain('no pueden superar los 2000 caracteres');
  });

  it('si el backend rechaza el guardado muestra su mensaje en el modal', async () => {
    improvementService.getByEvaluation.mockResolvedValue({ data: [plan('1', 'HIGH', 'PENDING')] });
    improvementService.update.mockRejectedValue({
      response: { data: { message: 'Los comentarios no pueden superar los 2000 caracteres' } },
    });
    await mountView();
    await openEditorFor(0);
    setValue(editCommentsBox(), 'algo');
    modalButton('Guardar cambios').click();
    await flushPromises();

    expect(document.body.textContent).toContain('no pueden superar los 2000 caracteres');
  });
});

describe('ImprovementView: gestión operativa del plan (PRI-305, RF-PLN-04)', () => {
  it('editar plazo y responsable envía solo los campos que cambiaron', async () => {
    improvementService.getByEvaluation.mockResolvedValue({ data: [plan('1', 'HIGH', 'PENDING')] });
    await mountView();
    await openEditorFor(0);

    expect(editDate().min).toBe('2026-11-09');
    setValue(editResponsible(), 'Beto');
    setValue(editDate(), '2026-12-15');
    buttonWithText('Guardar cambios')!.click();
    await flushPromises();

    expect(improvementService.update).toHaveBeenCalledWith('1', {
      responsible: 'Beto',
      dueDate: '2026-12-15',
    });
  });

  it('no deja guardar una fecha límite anterior a hoy', async () => {
    improvementService.getByEvaluation.mockResolvedValue({ data: [plan('1', 'HIGH', 'PENDING')] });
    await mountView();
    await openEditorFor(0);

    setValue(editDate(), '2026-11-01');
    buttonWithText('Guardar cambios')!.click();
    await flushPromises();

    expect(improvementService.update).not.toHaveBeenCalled();
    expect(document.body.textContent).toContain('La fecha límite no puede ser anterior a hoy');
  });

  it('una acción vencida a la que se le pone una fecha vigente pasa a Pendiente', async () => {
    improvementService.getByEvaluation.mockResolvedValue({
      data: [plan('1', 'HIGH', 'OVERDUE', { dueDate: '2026-10-30' })],
    });
    await mountView();
    await openEditorFor(0);

    setValue(editDate(), '2026-11-30');
    await flushPromises();
    expect(document.body.querySelector('[data-test="overdue-reset"]')?.textContent).toContain(
      'Pendiente',
    );
    buttonWithText('Guardar cambios')!.click();
    await flushPromises();

    expect(improvementService.update).toHaveBeenCalledWith('1', {
      status: 'PENDING',
      dueDate: '2026-11-30',
    });
  });

  it('en la fila, una acción vencida solo ofrece Realizado y muestra «Vencida»', async () => {
    improvementService.getByEvaluation.mockResolvedValue({
      data: [plan('1', 'HIGH', 'OVERDUE', { dueDate: '2026-10-30' })],
    });
    const wrapper = await mountView();

    const options = wrapper.findAllComponents({ name: 'BaseSelect' })[0].props('options') as {
      value: string;
      label: string;
      disabled?: boolean;
    }[];
    const byValue = Object.fromEntries(options.map((o) => [o.value, o]));
    expect(byValue.PENDING.disabled).toBe(true);
    expect(byValue.IN_PROGRESS.disabled).toBe(true);
    expect(byValue.COMPLETED.disabled).toBeFalsy();
    expect(byValue.COMPLETED.label).toBe('Realizado');
    expect(byValue.OVERDUE).toMatchObject({ label: 'Vencida', disabled: true });
  });

  it('las etiquetas de estado son las del requerimiento', async () => {
    improvementService.getByEvaluation.mockResolvedValue({
      data: [plan('1', 'HIGH', 'IN_PROGRESS'), plan('2', 'LOW', 'COMPLETED')],
    });
    await mountView();

    expect(document.body.textContent).toContain('En curso');
    expect(document.body.textContent).toContain('Realizado');
    expect(document.body.textContent).not.toContain('Completada');
    expect(document.body.textContent).not.toContain('En Progreso');
  });

  it('si el backend rechaza el cambio de estado lo avisa', async () => {
    improvementService.getByEvaluation.mockResolvedValue({ data: [plan('1', 'HIGH', 'PENDING')] });
    improvementService.update.mockRejectedValue({
      response: { data: { message: 'La fecha límite ya venció' } },
    });
    const wrapper = await mountView();

    wrapper.findAllComponents({ name: 'BaseSelect' })[0].vm.$emit('update:modelValue', 'COMPLETED');
    await flushPromises();

    expect(notification.error).toHaveBeenCalledWith('La fecha límite ya venció');
  });

  it('sin rol de gestión el plan es de solo lectura', async () => {
    auth.hasAnyRole.mockReturnValue(false);
    improvementService.getByEvaluation.mockResolvedValue({ data: [plan('1', 'HIGH', 'PENDING')] });
    const wrapper = await mountView();

    expect(buttonWithText('Nueva Acción')).toBeUndefined();
    expect(buttonWithText('Generar Sugerencias')).toBeUndefined();
    expect(document.body.querySelector('button[title="Editar acción"]')).toBeNull();
    expect(wrapper.findAllComponents({ name: 'BaseSelect' })).toHaveLength(0);
  });

  it('con la evaluación en borrador o archivada el plan no se edita', async () => {
    for (const status of ['DRAFT', 'ARCHIVED']) {
      document.body.innerHTML = '';
      evaluationsService.getById.mockResolvedValue({ data: { status } });
      improvementService.getByEvaluation.mockResolvedValue({
        data: [plan('1', 'HIGH', 'PENDING')],
      });
      await mountView();

      expect(document.body.querySelector('[data-test="closed-banner"]')).not.toBeNull();
      expect(document.body.querySelector('button[title="Editar acción"]')).toBeNull();
      expect(buttonWithText('Nueva Acción')!.disabled).toBe(true);
    }
  });

  it('con la evaluación aprobada solo se puede cambiar el estado', async () => {
    evaluationsService.getById.mockResolvedValue({ data: { status: 'APPROVED' } });
    improvementService.getByEvaluation.mockResolvedValue({ data: [plan('1', 'HIGH', 'PENDING')] });
    const wrapper = await mountView();

    expect(document.body.querySelector('[data-test="approved-banner"]')).not.toBeNull();
    expect(buttonWithText('Nueva Acción')!.disabled).toBe(true);
    expect(buttonWithText('Generar Sugerencias')!.disabled).toBe(true);

    await openEditorFor(0);
    expect(editResponsible().disabled).toBe(true);
    expect(editDate().disabled).toBe(true);
    expect(editCommentsBox().disabled).toBe(true);
    selectLabeled(wrapper, 'Estado').vm.$emit('update:modelValue', 'COMPLETED');
    await flushPromises();
    buttonWithText('Guardar estado')!.click();
    await flushPromises();

    expect(improvementService.update).toHaveBeenCalledWith('1', { status: 'COMPLETED' });
  });
});

describe('ImprovementView: fecha límite por defecto en «Nueva Acción» (PRI-304, RF-PLN-03)', () => {
  async function openCreate() {
    const wrapper = await mountView();
    buttonWithText('Nueva Acción')!.click();
    await flushPromises();
    return wrapper;
  }

  const createDate = () => document.body.querySelector<HTMLInputElement>('input[type="date"]')!;
  const hint = () => document.body.querySelector('[data-test="due-date-hint"]');

  it('precarga la fecha con el plazo de la prioridad (Media = 6 meses)', async () => {
    await openCreate();

    expect(createDate().value).toBe('2027-05-09');
    expect(hint()?.textContent).toContain('6 meses');
  });

  it('al cambiar la prioridad recalcula la fecha', async () => {
    const wrapper = await openCreate();

    selectLabeled(wrapper, 'Prioridad').vm.$emit('update:modelValue', 'HIGH');
    await flushPromises();

    expect(createDate().value).toBe('2027-02-09');
    expect(hint()?.textContent).toContain('3 meses');
  });

  it('si el usuario editó la fecha, cambiar la prioridad no la pisa', async () => {
    const wrapper = await openCreate();

    setValue(createDate(), '2026-12-01');
    await flushPromises();
    selectLabeled(wrapper, 'Prioridad').vm.$emit('update:modelValue', 'LOW');
    await flushPromises();

    expect(createDate().value).toBe('2026-12-01');
    expect(hint()).toBeNull();
  });

  it('usa los plazos configurados por el administrador', async () => {
    planDeadlinesService.get.mockResolvedValue({
      data: { highMonths: 1, mediumMonths: 2, lowMonths: 4 },
    });
    await openCreate();

    expect(createDate().value).toBe('2027-01-09');
  });

  it('si no se pudieron leer los plazos usa los del requerimiento', async () => {
    planDeadlinesService.get.mockRejectedValue(new Error('offline'));
    await openCreate();

    expect(createDate().value).toBe('2027-05-09');
  });
});

if (!Blob.prototype.text) {
  Blob.prototype.text = function (this: Blob) {
    return new Promise<string>((resolve, reject) => {
      const reader = new FileReader();
      reader.onload = () => resolve(String(reader.result));
      reader.onerror = () => reject(reader.error);
      reader.readAsText(this);
    });
  };
}

describe('ImprovementView: exportación del plan (RF-PLN-05)', () => {
  const exportButton = () =>
    document.body.querySelector<HTMLButtonElement>('[data-test="export-button"]')!;
  const choose = async (format: 'pdf' | 'excel') => {
    exportButton().click();
    await flushPromises();
    document.body.querySelector<HTMLElement>(`[data-test="export-${format}"]`)!.click();
    await flushPromises();
  };

  beforeEach(() => {
    reportsService.exportImprovementPlanPDF.mockResolvedValue({ data: new ArrayBuffer(8) });
    reportsService.exportImprovementPlanExcel.mockResolvedValue({ data: new ArrayBuffer(8) });
  });

  it('con el plan vacío el botón está deshabilitado y se explica por qué', async () => {
    await mountView();

    expect(exportButton().disabled).toBe(true);
    expect(document.body.querySelector('[data-test="export-hint"]')).not.toBeNull();
  });

  it('con acciones el botón está habilitado y el menú ofrece PDF y Excel', async () => {
    improvementService.getByEvaluation.mockResolvedValue({ data: [plan('1', 'HIGH', 'PENDING')] });
    await mountView();

    expect(exportButton().disabled).toBe(false);
    expect(document.body.querySelector('[data-test="export-pdf"]')).toBeNull();
    exportButton().click();
    await flushPromises();
    expect(document.body.querySelector('[data-test="export-pdf"]')).not.toBeNull();
    expect(document.body.querySelector('[data-test="export-excel"]')).not.toBeNull();
  });

  it('exportar a PDF pide el archivo de la evaluación y lo descarga', async () => {
    improvementService.getByEvaluation.mockResolvedValue({ data: [plan('1', 'HIGH', 'PENDING')] });
    await mountView();

    await choose('pdf');

    expect(reportsService.exportImprovementPlanPDF).toHaveBeenCalledWith('eval-1');
    expect(saveBlob).toHaveBeenCalledWith(expect.any(Blob), 'plan-mejora-eval-1.pdf');
    expect(notification.success).toHaveBeenCalled();
  });

  it('exportar a Excel pide el archivo de la evaluación y lo descarga', async () => {
    improvementService.getByEvaluation.mockResolvedValue({ data: [plan('1', 'HIGH', 'PENDING')] });
    await mountView();

    await choose('excel');

    expect(reportsService.exportImprovementPlanExcel).toHaveBeenCalledWith('eval-1');
    expect(saveBlob).toHaveBeenCalledWith(expect.any(Blob), 'plan-mejora-eval-1.xlsx');
  });

  it('muestra el mensaje del backend cuando la exportación falla', async () => {
    improvementService.getByEvaluation.mockResolvedValue({ data: [plan('1', 'HIGH', 'PENDING')] });
    reportsService.exportImprovementPlanPDF.mockRejectedValue({
      response: {
        data: new Blob([JSON.stringify({ message: 'El plan no tiene acciones' })], {
          type: 'application/json',
        }),
      },
    });
    await mountView();

    await choose('pdf');

    expect(saveBlob).not.toHaveBeenCalled();
    await vi.waitFor(() =>
      expect(notification.error).toHaveBeenCalledWith('El plan no tiene acciones'),
    );
  });

  it('usa un mensaje genérico si el error no trae mensaje', async () => {
    improvementService.getByEvaluation.mockResolvedValue({ data: [plan('1', 'HIGH', 'PENDING')] });
    reportsService.exportImprovementPlanExcel.mockRejectedValue({});
    await mountView();

    await choose('excel');

    expect(notification.error).toHaveBeenCalledWith('No se pudo generar el archivo');
  });

  it('mientras genera el archivo el botón queda deshabilitado', async () => {
    improvementService.getByEvaluation.mockResolvedValue({ data: [plan('1', 'HIGH', 'PENDING')] });
    let release: (v: unknown) => void = () => {};
    reportsService.exportImprovementPlanPDF.mockReturnValue(
      new Promise((resolve) => {
        release = resolve;
      }),
    );
    await mountView();

    await choose('pdf');

    expect(exportButton().disabled).toBe(true);
    expect(exportButton().textContent).toContain('Generando archivo');
    release({ data: new ArrayBuffer(8) });
    await flushPromises();
    expect(exportButton().disabled).toBe(false);
  });
});

const createButton = () =>
  Array.from(document.body.querySelectorAll<HTMLButtonElement>('button')).find(
    (b) => b.textContent?.trim() === 'Crear',
  )!;

const gapResult = (extra: Record<string, unknown> = {}) => ({
  functionId: 'f1',
  functionName: 'Proteger',
  categoryId: 'c1',
  categoryName: 'Control de acceso',
  subcategoryId: 's1',
  subcategoryName: 'PR.AA-05',
  currentLevel: 1,
  targetLevel: 4,
  gap: 3,
  nextLevel: 2,
  missingControls: [
    {
      id: 'ctl-1',
      code: 'MCU-AA-11',
      description: 'Revisar privilegios administrativos',
      targetLevel: 2,
      status: 'NON_COMPLIANT',
    },
    {
      id: 'ctl-2',
      code: 'MCU-AA-14',
      description: 'Registrar excepciones de acceso',
      targetLevel: 2,
      status: 'UNANSWERED',
    },
  ],
  ...extra,
});

describe('ImprovementView: brechas por subcategoría (RF-CALC-07)', () => {
  it('las brechas arrancan colapsadas y cada una se expande y se contrae', async () => {
    evaluationsService.getResults.mockResolvedValue({ data: [gapResult()] });
    await mountView();

    const toggle = document.body.querySelector('[data-test="gap-toggle"]') as HTMLElement;
    const list = () => document.getElementById(toggle.getAttribute('aria-controls')!)!;
    expect(toggle.getAttribute('aria-expanded')).toBe('false');
    expect(list().style.display).toBe('none');

    toggle.click();
    await flushPromises();
    expect(toggle.getAttribute('aria-expanded')).toBe('true');
    expect(list().style.display).not.toBe('none');

    toggle.click();
    await flushPromises();
    expect(toggle.getAttribute('aria-expanded')).toBe('false');
    expect(list().style.display).toBe('none');
  });

  it('agrupa las brechas por función, categoría y subcategoría, cada nivel colapsable', async () => {
    evaluationsService.getResults.mockResolvedValue({
      data: [
        gapResult(),
        gapResult({ subcategoryId: 's2', subcategoryName: 'PR.AA-06' }),
        gapResult({
          categoryId: 'c2',
          categoryName: 'Seguridad de datos',
          subcategoryId: 's3',
          subcategoryName: 'PR.DS-01',
        }),
        gapResult({
          functionId: 'f2',
          functionName: 'Detectar',
          categoryId: 'c3',
          categoryName: 'Monitoreo',
          subcategoryId: 's4',
          subcategoryName: 'DE.CM-01',
        }),
      ],
    });
    await mountView();

    const functions = document.body.querySelectorAll('[data-test="gap-function"]');
    expect(functions).toHaveLength(2);
    expect(functions[0].querySelectorAll('[data-test="gap-category"]')).toHaveLength(2);
    expect(functions[0].querySelector('[data-test="gap-function-count"]')!.textContent).toContain(
      '3 subcategorías',
    );
    expect(functions[0].querySelector('[data-test="gap-function-count"]')!.textContent).toContain(
      '6 controles',
    );

    const fnToggle = functions[0].querySelector('[data-test="gap-function-toggle"]') as HTMLElement;
    const catToggle = functions[0].querySelector(
      '[data-test="gap-category-toggle"]',
    ) as HTMLElement;
    const panel = (toggle: HTMLElement) =>
      document.getElementById(toggle.getAttribute('aria-controls')!)!;
    expect(fnToggle.getAttribute('aria-expanded')).toBe('false');
    expect(panel(fnToggle).style.display).toBe('none');

    fnToggle.click();
    await flushPromises();
    expect(panel(fnToggle).style.display).not.toBe('none');
    expect(panel(catToggle).style.display).toBe('none');

    catToggle.click();
    await flushPromises();
    expect(catToggle.getAttribute('aria-expanded')).toBe('true');
    expect(panel(catToggle).style.display).not.toBe('none');
  });

  it('«Expandir todas» abre todas las brechas y luego las contrae', async () => {
    evaluationsService.getResults.mockResolvedValue({ data: [gapResult()] });
    await mountView();

    const all = document.body.querySelector('[data-test="gap-toggle-all"]') as HTMLElement;
    expect(all.textContent).toContain('Expandir todas');
    all.click();
    await flushPromises();
    expect(all.textContent).toContain('Contraer todas');
    expect(
      document.body.querySelector('[data-test="gap-toggle"]')!.getAttribute('aria-expanded'),
    ).toBe('true');

    all.click();
    await flushPromises();
    expect(
      document.body.querySelector('[data-test="gap-toggle"]')!.getAttribute('aria-expanded'),
    ).toBe('false');
  });

  it('la cabecera y las tarjetas de estado quedan fijas al desplazarse', async () => {
    await mountView();

    const sticky = document.body.querySelector('[data-test="plan-sticky"]')!;
    expect(sticky.className).toContain('sm:sticky');
    expect(sticky.querySelector('h1')!.textContent).toBe('Plan de Mejora');
    expect(sticky.querySelector('[data-test="plan-stats"]')).not.toBeNull();
  });

  it('lista nivel actual, próximo nivel y controles faltantes', async () => {
    evaluationsService.getResults.mockResolvedValue({ data: [gapResult()] });
    await mountView();

    const text = document.body.querySelector('[data-test="gap-section"]')!.textContent!;
    expect(text).toContain('PR.AA-05');
    expect(text).toContain('Nivel 1');
    expect(text).toContain('Nivel 2');
    expect(text).toContain('Faltan 2 controles para llegar al nivel 2');
    expect(text).toContain('No cumple');
    expect(text).toContain('Sin respuesta');
    expect(document.body.querySelectorAll('[data-test="gap-control"]')).toHaveLength(2);
  });

  it('los niveles usan el color de texto accesible de madurez (WCAG AA)', async () => {
    evaluationsService.getResults.mockResolvedValue({ data: [gapResult()] });
    await mountView();

    const levels = document.body.querySelectorAll('[data-test="gap-levels"] b');
    expect(levels).toHaveLength(2);
    levels.forEach((el) => {
      expect(el.classList.contains('maturity-text')).toBe(true);
      expect((el as HTMLElement).style.getPropertyValue('--maturity-fg')).not.toBe('');
    });
  });

  it('cuenta las subcategorías sin brecha y no las lista', async () => {
    evaluationsService.getResults.mockResolvedValue({
      data: [gapResult(), gapResult({ subcategoryId: 's2', nextLevel: null, missingControls: [] })],
    });
    await mountView();

    expect(document.body.querySelector('[data-test="gap-summary"]')!.textContent).toContain(
      '1 con brecha · 1 sin brecha',
    );
    expect(document.body.querySelectorAll('[data-test="gap-row"]')).toHaveLength(1);
  });

  it('muestra un mensaje cuando no hay resultados calculados', async () => {
    await mountView();

    expect(document.body.querySelector('[data-test="gap-empty"]')).not.toBeNull();
  });

  it('«Crear acción» abre el modal con el control precargado y lo envía al crear', async () => {
    evaluationsService.getResults.mockResolvedValue({ data: [gapResult()] });
    await mountView();

    (document.body.querySelector('[data-test="gap-create"]') as HTMLElement).click();
    await flushPromises();

    expect(document.body.textContent).toContain('Nueva Acción de Mejora');
    const action = document.body.querySelector<HTMLInputElement>(
      'input[placeholder="Describa la acción de mejora"]',
    )!;
    expect(action.value).toBe(
      'Implementar (PR.AA-05, nivel 2): Revisar privilegios administrativos',
    );

    const responsible = document.body.querySelector<HTMLInputElement>(
      'input[placeholder="Nombre del responsable"]',
    )!;
    responsible.value = 'Ana';
    responsible.dispatchEvent(new Event('input'));
    const due = document.body.querySelector<HTMLInputElement>('input[type="date"]')!;
    due.value = '2026-12-31';
    due.dispatchEvent(new Event('input'));
    createButton().click();
    await flushPromises();

    expect(improvementService.create).toHaveBeenCalledWith(
      expect.objectContaining({
        evaluationId: 'eval-1',
        controlId: 'ctl-1',
        priority: 'MEDIUM',
        status: 'PENDING',
      }),
    );
  });

  it('marca «Acción creada» en los controles que ya tienen plan', async () => {
    evaluationsService.getResults.mockResolvedValue({ data: [gapResult()] });
    improvementService.getByEvaluation.mockResolvedValue({
      data: [plan('1', 'MEDIUM', 'PENDING', { controlId: 'ctl-1' })],
    });
    await mountView();

    expect(document.body.querySelectorAll('[data-test="gap-planned"]')).toHaveLength(1);
    expect(document.body.querySelectorAll('[data-test="gap-create"]')).toHaveLength(1);
  });

  it('si falla la carga de resultados el resto de la pantalla sigue funcionando', async () => {
    evaluationsService.getResults.mockRejectedValue(new Error('boom'));
    improvementService.getByEvaluation.mockResolvedValue({ data: [plan('1', 'HIGH', 'PENDING')] });
    await mountView();

    expect(document.body.textContent).toContain('Acción 1');
    expect(document.body.querySelector('[data-test="gap-empty"]')).not.toBeNull();
  });
});

describe('ImprovementView: guías de IA asíncronas (cola de trabajos)', () => {
  const suggestion = (controlId: string, subcategoryId: string, extra = {}) => ({
    controlId,
    subcategoryId,
    functionName: 'Proteger',
    categoryName: 'Acceso',
    subcategoryName: `Sub ${subcategoryId}`,
    subcategoryNames: [`Sub ${subcategoryId}`],
    controlCode: `PR.${controlId}`,
    action: `Implementar ${controlId}/${subcategoryId}`,
    currentLevel: 0,
    targetLevel: 2,
    priority: 'HIGH',
    suggestedDueDate: '2026-12-31',
    ...extra,
  });
  const GUIDE_TEXT = 'Definir una política\n1. Paso A\n2. Paso B';
  const job = (status: string, extra: Record<string, unknown> = {}) => ({
    id: 'job-1',
    type: 'GUIDE',
    status,
    queuePosition: null,
    attempts: 1,
    maxAttempts: 2,
    errorCode: null,
    errorMessage: null,
    createdAt: '2026-11-09T12:00:00Z',
    startedAt: null,
    finishedAt: null,
    guide: null,
    ...extra,
  });
  const succeeded = () =>
    job('SUCCEEDED', {
      guide: {
        id: 'guide-1',
        controlId: 'c1',
        summary: 'Definir una política',
        tips: ['Paso A', 'Paso B'],
        model: 'llama3:8b',
      },
    });

  const byText = (text: string) =>
    Array.from(document.body.querySelectorAll<HTMLButtonElement>('button')).find((b) =>
      b.textContent?.includes(text),
    )!;
  const hasButton = (text: string) =>
    Array.from(document.body.querySelectorAll('button')).some((b) => b.textContent?.includes(text));
  const actionBoxes = () =>
    Array.from(document.body.querySelectorAll<HTMLTextAreaElement>('textarea'));
  const typeInto = async (el: HTMLTextAreaElement, value: string) => {
    el.value = value;
    el.dispatchEvent(new Event('input'));
    await flushPromises();
  };
  const requestButtons = () =>
    Array.from(document.body.querySelectorAll<HTMLButtonElement>('[data-testid="request-tips"]'));
  const advance = async (ms: number) => {
    await vi.advanceTimersByTimeAsync(ms);
    await flushPromises();
  };

  beforeEach(() => {
    // Los trabajos se consultan con timers: se los controla a mano (los reales siguen para
    // flushPromises, que usa setImmediate).
    // Hay que resetear antes: Vitest ignora un segundo useFakeTimers si ya hay timers falsos (el
    // beforeEach global solo finge Date).
    vi.useRealTimers();
    vi.useFakeTimers({ toFake: ['Date', 'setTimeout', 'clearTimeout'] });
    vi.setSystemTime(new Date(2026, 10, 9, 12, 0, 0));
    installMemoryStorage();
    aiJobsService.listMine.mockResolvedValue({ data: [] });
    improvementService.requestTipsAsync.mockResolvedValue({
      data: { jobId: 'job-1', status: 'QUEUED' },
    });
  });

  async function openSuggestions(items = [suggestion('c1', 's1')]) {
    improvementService.getSuggestions.mockResolvedValue({ data: items });
    const wrapper = await mountView();
    byText('Generar Sugerencias').click();
    await flushPromises();
    return wrapper;
  }
  async function request(index = 0) {
    requestButtons()[index].click();
    await flushPromises();
  }
  /** Pide la guía y la deja lista (el primer sondeo ya devuelve SUCCEEDED). */
  async function generateReady(index = 0) {
    aiJobsService.get.mockResolvedValue({ data: succeeded() });
    await request(index);
    await advance(3000);
  }

  it('pide la guía por control y responde sin esperar: la fila pasa a «En cola»', async () => {
    await openSuggestions();
    await request();

    expect(improvementService.requestTipsAsync).toHaveBeenCalledWith({
      controlId: 'c1',
      evaluationId: 'eval-1',
      functionName: 'Proteger',
      categoryName: 'Acceso',
      subcategoryName: 'Sub s1',
      currentLevel: 0,
      targetLevel: 2,
    });
    expect(requestButtons()[0].textContent).toContain('En cola…');
    expect(requestButtons()[0].disabled).toBe(true);
    // No se usa más el pedido síncrono (que el frontend cortaba a los 30 s).
    expect(improvementService.getRemediationTips).not.toHaveBeenCalled();
  });

  it('la fila avanza de «en cola» a «generando» a «lista» consultando el trabajo', async () => {
    aiJobsService.get
      .mockResolvedValueOnce({ data: job('QUEUED', { queuePosition: 3 }) })
      .mockResolvedValueOnce({ data: job('RUNNING') })
      .mockResolvedValue({ data: succeeded() });
    await openSuggestions();
    await request();

    await advance(3000);
    expect(requestButtons()[0].textContent).toContain('En cola (posición 3)…');

    await advance(4000);
    expect(requestButtons()[0].textContent).toContain('Generando sugerencia…');

    await advance(6000);
    expect(document.body.textContent).toContain('Definir una política');
    expect(document.body.textContent).toContain('Paso A');
    expect(requestButtons()[0].textContent).toContain('Regenerar sugerencia con IA');
    expect(requestButtons()[0].disabled).toBe(false);
    expect(aiJobsService.get).toHaveBeenCalledWith('job-1');
  });

  it('una guía que tarda más de 30 s se obtiene igual (ya no hay corte a los 30 s)', async () => {
    aiJobsService.get
      .mockResolvedValueOnce({ data: job('RUNNING') })
      .mockResolvedValueOnce({ data: job('RUNNING') })
      .mockResolvedValueOnce({ data: job('RUNNING') })
      .mockResolvedValue({ data: succeeded() });
    await openSuggestions();
    await request();

    await advance(40_000);

    expect(document.body.textContent).toContain('Definir una política');
    expect(notification.error).not.toHaveBeenCalled();
  });

  it('«Usar en la acción» copia el resumen y los pasos al texto de la acción', async () => {
    await openSuggestions();
    await generateReady();
    byText('Usar en la acción').click();
    await flushPromises();

    expect(actionBoxes()[0].value).toBe(GUIDE_TEXT);
  });

  it('usada sin editar: la acción lleva guideId y el servidor registra el feedback', async () => {
    await openSuggestions();
    await generateReady();
    byText('Usar en la acción').click();
    await flushPromises();
    byText('Crear seleccionadas').click();
    await flushPromises();

    expect(improvementService.create).toHaveBeenCalledWith(
      expect.objectContaining({
        controlId: 'c1',
        action: GUIDE_TEXT,
        guideId: 'guide-1',
        guideEdited: false,
      }),
    );
    // El feedback lo registra el servidor al crear la acción: el frontend ya no lo manda.
    expect(improvementService.sendSuggestionFeedback).not.toHaveBeenCalled();
  });

  it('usada y editada: guideEdited viaja en true con el texto final como acción', async () => {
    await openSuggestions();
    await generateReady();
    byText('Usar en la acción').click();
    await flushPromises();
    await typeInto(actionBoxes()[0], 'Texto corregido por la persona');
    byText('Crear seleccionadas').click();
    await flushPromises();

    expect(improvementService.create).toHaveBeenCalledWith(
      expect.objectContaining({
        action: 'Texto corregido por la persona',
        guideId: 'guide-1',
        guideEdited: true,
      }),
    );
  });

  it('generada pero no usada: la acción se crea sin guideId', async () => {
    await openSuggestions();
    await generateReady();
    byText('Crear seleccionadas').click();
    await flushPromises();

    const sentDto = improvementService.create.mock.calls[0][0];
    expect(sentDto).not.toHaveProperty('guideId');
    expect(sentDto).not.toHaveProperty('guideEdited');
  });

  it('al crear la acción se olvida el trabajo guardado', async () => {
    await openSuggestions();
    await generateReady();
    expect(window.localStorage.getItem('prisma.aiGuideJobs.eval-1')).not.toBeNull();
    byText('Usar en la acción').click();
    await flushPromises();
    byText('Crear seleccionadas').click();
    await flushPromises();

    expect(window.localStorage.getItem('prisma.aiGuideJobs.eval-1')).toBeNull();
  });

  it('si el trabajo falla muestra qué pasó y cómo seguir, y se puede volver a pedir', async () => {
    aiJobsService.get.mockResolvedValue({
      data: job('FAILED', { errorCode: 'AI_UNAVAILABLE', errorMessage: 'caído' }),
    });
    await openSuggestions();
    await request();
    await advance(3000);

    const error = document.body.querySelector('[data-testid="tips-error"]')!;
    expect(error.textContent).toContain('no está disponible');
    expect(error.textContent).toContain('Probá de nuevo');
    expect(hasButton('Usar en la acción')).toBe(false);
    expect(requestButtons()[0].disabled).toBe(false);
    expect(window.localStorage.getItem('prisma.aiGuideJobs.eval-1')).toBeNull();
  });

  it('un prompt demasiado largo sugiere redactar la acción a mano', async () => {
    aiJobsService.get.mockResolvedValue({
      data: job('FAILED', { errorCode: 'PROMPT_TOO_LARGE', errorMessage: 'x' }),
    });
    await openSuggestions();
    await request();
    await advance(3000);

    expect(document.body.querySelector('[data-testid="tips-error"]')!.textContent).toContain(
      'Redactá la acción a mano',
    );
  });

  it('si no se pudo encolar (límite de pendientes) avisa con el mensaje del servidor', async () => {
    improvementService.requestTipsAsync.mockRejectedValue({
      response: { data: { message: 'Hay demasiadas guías de IA en proceso (20).' } },
    });
    await openSuggestions();
    await request();

    expect(notification.error).toHaveBeenCalledWith('Hay demasiadas guías de IA en proceso (20).');
    expect(requestButtons()[0].disabled).toBe(false);
  });

  it('un trabajo en cola se puede cancelar', async () => {
    aiJobsService.get.mockResolvedValue({ data: job('QUEUED', { queuePosition: 2 }) });
    aiJobsService.cancel.mockResolvedValue({ data: job('CANCELLED') });
    await openSuggestions();
    await request();

    (document.body.querySelector('[data-testid="cancel-tips"]') as HTMLButtonElement).click();
    await flushPromises();

    expect(aiJobsService.cancel).toHaveBeenCalledWith('job-1');
    expect(requestButtons()[0].textContent).toContain('¿Cómo puedo solucionar esto?');
    expect(window.localStorage.getItem('prisma.aiGuideJobs.eval-1')).toBeNull();
  });

  it('uno que ya corre no ofrece cancelar', async () => {
    aiJobsService.get.mockResolvedValue({ data: job('RUNNING') });
    await openSuggestions();
    await request();
    await advance(3000);

    expect(document.body.querySelector('[data-testid="cancel-tips"]')).toBeNull();
  });

  it('si no se puede cancelar (ya lo tomaron) avisa y sigue consultando', async () => {
    aiJobsService.get.mockResolvedValue({ data: job('QUEUED') });
    aiJobsService.cancel.mockRejectedValue({
      response: { data: { message: 'El trabajo ya se está ejecutando y no se puede cancelar' } },
    });
    await openSuggestions();
    await request();

    (document.body.querySelector('[data-testid="cancel-tips"]') as HTMLButtonElement).click();
    await flushPromises();

    expect(notification.error).toHaveBeenCalledWith(
      'El trabajo ya se está ejecutando y no se puede cancelar',
    );
    expect(requestButtons()[0].disabled).toBe(true);
  });

  it('cerrar el modal corta el sondeo pero el trabajo se retoma al volver a abrirlo', async () => {
    aiJobsService.get.mockResolvedValue({ data: job('RUNNING') });
    await openSuggestions();
    await request();
    byText('Cerrar').click();
    await flushPromises();
    aiJobsService.get.mockClear();

    await advance(30_000);
    expect(aiJobsService.get).not.toHaveBeenCalled();

    // Vuelve: el trabajo terminó mientras tanto.
    aiJobsService.get.mockResolvedValue({ data: succeeded() });
    byText('Generar Sugerencias').click();
    await flushPromises();

    expect(aiJobsService.get).toHaveBeenCalledWith('job-1');
    expect(document.body.textContent).toContain('Definir una política');
  });

  it('sobrevive a recargar la página: el trabajo guardado se retoma al abrir las sugerencias', async () => {
    window.localStorage.setItem('prisma.aiGuideJobs.eval-1', JSON.stringify({ 'c1:s1': 'job-1' }));
    aiJobsService.get.mockResolvedValue({ data: succeeded() });
    await openSuggestions();

    expect(aiJobsService.get).toHaveBeenCalledWith('job-1');
    expect(document.body.textContent).toContain('Paso B');
    expect(improvementService.requestTipsAsync).not.toHaveBeenCalled();
  });

  it('al recargar, un trabajo todavía activo sigue consultándose', async () => {
    window.localStorage.setItem('prisma.aiGuideJobs.eval-1', JSON.stringify({ 'c1:s1': 'job-1' }));
    aiJobsService.get
      .mockResolvedValueOnce({ data: job('RUNNING') })
      .mockResolvedValue({ data: succeeded() });
    await openSuggestions();
    expect(requestButtons()[0].textContent).toContain('Generando sugerencia…');

    await advance(3000);

    expect(document.body.textContent).toContain('Definir una política');
  });

  it('un trabajo guardado que ya no existe se olvida sin molestar', async () => {
    window.localStorage.setItem('prisma.aiGuideJobs.eval-1', JSON.stringify({ 'c1:s1': 'viejo' }));
    aiJobsService.get.mockRejectedValue({ response: { status: 404 } });
    await openSuggestions();

    expect(notification.error).not.toHaveBeenCalled();
    expect(requestButtons()[0].disabled).toBe(false);
    expect(window.localStorage.getItem('prisma.aiGuideJobs.eval-1')).toBeNull();
  });

  it('una falla de red al consultar no pierde el trabajo: reintenta', async () => {
    aiJobsService.get
      .mockRejectedValueOnce(new Error('network'))
      .mockResolvedValue({ data: succeeded() });
    await openSuggestions();
    await request();

    await advance(3000);
    expect(requestButtons()[0].textContent).toContain('En cola…');
    await advance(5000);

    expect(document.body.textContent).toContain('Definir una política');
  });

  it('la consulta pierde acceso (403): se descarta y se puede volver a pedir', async () => {
    aiJobsService.get.mockRejectedValue({ response: { status: 403 } });
    await openSuggestions();
    await request();
    await advance(3000);

    expect(requestButtons()[0].disabled).toBe(false);
  });

  it('el indicador «Tareas de IA» cuenta los trabajos propios en curso', async () => {
    aiJobsService.listMine.mockResolvedValue({
      data: [job('RUNNING'), job('QUEUED'), job('SUCCEEDED'), job('FAILED')],
    });
    await mountView();

    expect(document.body.querySelector('[data-testid="ai-tasks"]')!.textContent).toContain(
      'Tareas de IA: 2 en curso',
    );
  });

  it('sin trabajos en curso no muestra el indicador', async () => {
    await mountView();

    expect(document.body.querySelector('[data-testid="ai-tasks"]')).toBeNull();
  });

  it('regenerar pide un trabajo nuevo y reemplaza la guía al terminar', async () => {
    await openSuggestions();
    await generateReady();
    improvementService.requestTipsAsync.mockResolvedValue({
      data: { jobId: 'job-2', status: 'QUEUED' },
    });
    aiJobsService.get.mockResolvedValue({
      data: job('SUCCEEDED', {
        id: 'job-2',
        guide: { id: 'guide-2', controlId: 'c1', summary: 'Otra guía', tips: ['Otro paso'] },
      }),
    });
    await request();
    await advance(3000);

    expect(improvementService.requestTipsAsync).toHaveBeenCalledTimes(2);
    expect(document.body.textContent).toContain('Otra guía');
    byText('Usar en la acción').click();
    await flushPromises();
    byText('Crear seleccionadas').click();
    await flushPromises();
    expect(improvementService.create).toHaveBeenCalledWith(
      expect.objectContaining({ guideId: 'guide-2' }),
    );
  });

  it('dos sugerencias del mismo control no mezclan su guía', async () => {
    await openSuggestions([suggestion('c1', 's1'), suggestion('c1', 's2')]);
    await generateReady(0);

    const useButtons = Array.from(document.body.querySelectorAll('button')).filter((b) =>
      b.textContent?.includes('Usar en la acción'),
    );
    expect(useButtons).toHaveLength(1);
    expect(document.body.textContent?.match(/Definir una política/g)).toHaveLength(1);
  });

  it('si la guía no se pidió no se consulta ningún trabajo', async () => {
    await openSuggestions();
    byText('Crear seleccionadas').click();
    await flushPromises();

    expect(aiJobsService.get).not.toHaveBeenCalled();
    expect(improvementService.sendSuggestionFeedback).not.toHaveBeenCalled();
  });

  it('muestra «También cuenta en» cuando el control pertenece a más de una subcategoría', async () => {
    await openSuggestions([
      suggestion('c1', 's1', { subcategoryNames: ['Sub s1', 'Sub s2', 'Sub s3'] }),
    ]);

    expect(document.body.querySelector('[data-testid="also-in"]')?.textContent).toContain(
      'Sub s2, Sub s3',
    );
  });

  it('con una sola subcategoría no muestra «También cuenta en»', async () => {
    await openSuggestions();

    expect(document.body.querySelector('[data-testid="also-in"]')).toBeNull();
  });

  it('sin madurez calculada muestra el aviso del backend y no abre el modal', async () => {
    improvementService.getSuggestions.mockRejectedValue({
      response: {
        data: {
          message: 'Calculá la madurez de la evaluación antes de generar sugerencias de mejora',
        },
      },
    });
    await mountView();
    byText('Generar Sugerencias').click();
    await flushPromises();

    expect(notification.error).toHaveBeenCalledWith(
      'Calculá la madurez de la evaluación antes de generar sugerencias de mejora',
    );
    expect(document.body.textContent).not.toContain('Crear seleccionadas');
  });
});

describe('ImprovementView: lote de guías (F3, hito 4)', () => {
  const suggestion = (controlId: string, subcategoryId: string, extra = {}) => ({
    controlId,
    subcategoryId,
    functionName: 'Proteger',
    categoryName: 'Acceso',
    subcategoryName: `Sub ${subcategoryId}`,
    subcategoryNames: [`Sub ${subcategoryId}`],
    controlCode: `PR.${controlId}`,
    action: `Implementar ${controlId}/${subcategoryId}`,
    currentLevel: 0,
    targetLevel: 2,
    priority: 'HIGH',
    suggestedDueDate: '2026-12-31',
    ...extra,
  });
  const job = (
    id: string,
    controlId: string,
    status: string,
    extra: Record<string, unknown> = {},
  ) => ({
    id,
    type: 'GUIDE',
    status,
    queuePosition: null,
    attempts: 1,
    maxAttempts: 2,
    errorCode: null,
    errorMessage: null,
    createdAt: '2026-11-09T12:00:00Z',
    startedAt: null,
    finishedAt: null,
    guide: null,
    controlId,
    batchId: 'batch-1',
    ...extra,
  });
  const done = (id: string, controlId: string) =>
    job(id, controlId, 'SUCCEEDED', {
      guide: { id: `guide-${id}`, controlId, summary: `Guía de ${controlId}`, tips: ['Paso'] },
    });
  const accepted = (...controlIds: string[]) => ({
    data: {
      batchId: 'batch-1',
      jobs: controlIds.map((c, i) => ({ controlId: c, jobId: `job-${i + 1}`, status: 'QUEUED' })),
    },
  });

  const byText = (text: string) =>
    Array.from(document.body.querySelectorAll<HTMLButtonElement>('button')).find((b) =>
      b.textContent?.includes(text),
    )!;
  const q = (testid: string) => document.body.querySelector(`[data-testid="${testid}"]`);
  const advance = async (ms: number) => {
    await vi.advanceTimersByTimeAsync(ms);
    await flushPromises();
  };

  beforeEach(() => {
    vi.useRealTimers();
    vi.useFakeTimers({ toFake: ['Date', 'setTimeout', 'clearTimeout'] });
    vi.setSystemTime(new Date(2026, 10, 9, 12, 0, 0));
    installMemoryStorage();
    aiJobsService.listMine.mockResolvedValue({ data: [] });
  });

  async function open(
    items = [suggestion('c1', 's1'), suggestion('c2', 's2'), suggestion('c3', 's3')],
  ) {
    improvementService.getSuggestions.mockResolvedValue({ data: items });
    const wrapper = await mountView();
    byText('Generar Sugerencias').click();
    await flushPromises();
    return wrapper;
  }
  const generate = async () => {
    (q('generate-batch') as HTMLButtonElement).click();
    await flushPromises();
  };

  it('el botón cuenta las seleccionadas y se deshabilita sin ninguna', async () => {
    await open();
    expect((q('generate-batch') as HTMLButtonElement).textContent).toContain('(3)');

    for (const box of document.body.querySelectorAll<HTMLInputElement>('input[type="checkbox"]')) {
      box.checked = false;
      box.dispatchEvent(new Event('change'));
    }
    await flushPromises();

    expect((q('generate-batch') as HTMLButtonElement).disabled).toBe(true);
    expect((q('generate-batch') as HTMLButtonElement).textContent).toContain('(0)');
  });

  it('permite seleccionar todas, invertir y vaciar la selección', async () => {
    await open();
    const boxes = () =>
      Array.from(document.body.querySelectorAll<HTMLInputElement>('input[type="checkbox"]'));
    const checked = () => boxes().map((b) => b.checked);
    const press = async (testid: string) => {
      (q(testid) as HTMLButtonElement).click();
      await flushPromises();
    };

    await press('clear-suggestions');
    expect(checked()).toEqual([false, false, false]);
    expect((q('clear-suggestions') as HTMLButtonElement).disabled).toBe(true);

    await press('select-all-suggestions');
    expect(checked()).toEqual([true, true, true]);
    expect((q('select-all-suggestions') as HTMLButtonElement).disabled).toBe(true);

    boxes()[0].click();
    await flushPromises();
    await press('invert-suggestions');
    expect(checked()).toEqual([true, false, false]);
    expect((q('generate-batch') as HTMLButtonElement).textContent).toContain('(1)');
  });

  it('pide un lote con una entrada por control seleccionado y marca las filas en cola', async () => {
    improvementService.requestTipsBatch.mockResolvedValue(accepted('c1', 'c2', 'c3'));
    await open();

    await generate();

    expect(improvementService.requestTipsBatch).toHaveBeenCalledTimes(1);
    const items = improvementService.requestTipsBatch.mock.calls[0][0];
    expect(items.map((i: { controlId: string }) => i.controlId)).toEqual(['c1', 'c2', 'c3']);
    expect(items[0]).toMatchObject({ evaluationId: 'eval-1', currentLevel: 0, targetLevel: 2 });
    const rows = Array.from(document.body.querySelectorAll('[data-testid="request-tips"]'));
    expect(rows.map((r) => r.textContent?.trim())).toEqual(['En cola…', 'En cola…', 'En cola…']);
    expect(q('batch-progress')!.textContent).toContain('0 de 3 listas');
    expect((q('generate-batch') as HTMLButtonElement).disabled).toBe(true);
  });

  it('solo incluye las seleccionadas', async () => {
    improvementService.requestTipsBatch.mockResolvedValue(accepted('c1', 'c3'));
    await open();
    const boxes = document.body.querySelectorAll<HTMLInputElement>('input[type="checkbox"]');
    boxes[1].checked = false;
    boxes[1].dispatchEvent(new Event('change'));
    await flushPromises();

    await generate();

    expect(
      improvementService.requestTipsBatch.mock.calls[0][0].map(
        (i: { controlId: string }) => i.controlId,
      ),
    ).toEqual(['c1', 'c3']);
  });

  it('el avance se consulta de una vez para todo el lote y las filas pasan a «lista»', async () => {
    improvementService.requestTipsBatch.mockResolvedValue(accepted('c1', 'c2', 'c3'));
    aiJobsService.getMany
      .mockResolvedValueOnce({
        data: [
          done('job-1', 'c1'),
          job('job-2', 'c2', 'RUNNING'),
          job('job-3', 'c3', 'QUEUED', { queuePosition: 1 }),
        ],
      })
      .mockResolvedValue({
        data: [done('job-1', 'c1'), done('job-2', 'c2'), done('job-3', 'c3')],
      });
    await open();
    await generate();

    await advance(3000);
    expect(aiJobsService.getMany).toHaveBeenCalledTimes(1);
    expect(aiJobsService.getMany.mock.calls[0][0]).toEqual(['job-1', 'job-2', 'job-3']);
    expect(q('batch-progress')!.textContent).toContain('1 de 3 listas');
    expect(document.body.textContent).toContain('Guía de c1');
    expect(aiJobsService.get).not.toHaveBeenCalled(); // no un pedido por trabajo

    await advance(4000);
    expect(q('batch-progress')!.textContent).toContain('3 de 3 listas');
    expect(document.body.textContent).toContain('Guía de c3');
    expect((q('generate-batch') as HTMLButtonElement).disabled).toBe(true); // ya no quedan sin guía
  });

  it('una guía del lote se puede usar en la acción y viaja con su guideId', async () => {
    improvementService.requestTipsBatch.mockResolvedValue(accepted('c1'));
    aiJobsService.getMany.mockResolvedValue({ data: [done('job-1', 'c1')] });
    await open([suggestion('c1', 's1')]);
    await generate();
    await advance(3000);

    byText('Usar en la acción').click();
    await flushPromises();
    byText('Crear seleccionadas').click();
    await flushPromises();

    expect(improvementService.create).toHaveBeenCalledWith(
      expect.objectContaining({ controlId: 'c1', guideId: 'guide-job-1', guideEdited: false }),
    );
  });

  it('las filas con error muestran el motivo y el lote sigue con el resto', async () => {
    improvementService.requestTipsBatch.mockResolvedValue(accepted('c1', 'c2'));
    aiJobsService.getMany.mockResolvedValue({
      data: [
        done('job-1', 'c1'),
        job('job-2', 'c2', 'FAILED', { errorCode: 'AI_TIMEOUT', errorMessage: 'x' }),
      ],
    });
    await open([suggestion('c1', 's1'), suggestion('c2', 's2')]);
    await generate();

    await advance(3000);

    expect(q('batch-progress')!.textContent).toContain('1 de 2 listas');
    expect(q('batch-progress')!.textContent).toContain('1 con error');
    expect(q('tips-error')!.textContent).toContain('tardó más de lo permitido');
  });

  it('deja de consultar cuando el lote termina', async () => {
    improvementService.requestTipsBatch.mockResolvedValue(accepted('c1'));
    aiJobsService.getMany.mockResolvedValue({ data: [done('job-1', 'c1')] });
    await open([suggestion('c1', 's1')]);
    await generate();
    await advance(3000);
    aiJobsService.getMany.mockClear();

    await advance(60_000);

    expect(aiJobsService.getMany).not.toHaveBeenCalled();
  });

  it('cancelar el lote cancela lo que sigue en cola y refresca el estado', async () => {
    improvementService.requestTipsBatch.mockResolvedValue(accepted('c1', 'c2', 'c3'));
    aiJobsService.getMany.mockResolvedValue({
      data: [
        job('job-1', 'c1', 'RUNNING'),
        job('job-2', 'c2', 'CANCELLED'),
        job('job-3', 'c3', 'CANCELLED'),
      ],
    });
    aiJobsService.cancelBatch.mockResolvedValue({ data: { cancelled: 2 } });
    await open();
    await generate();
    // Hay trabajos en cola: aparece «Cancelar lote».
    expect(q('cancel-batch')).not.toBeNull();

    (q('cancel-batch') as HTMLButtonElement).click();
    await flushPromises();

    expect(aiJobsService.cancelBatch).toHaveBeenCalledWith('batch-1');
    const rows = Array.from(document.body.querySelectorAll('[data-testid="request-tips"]'));
    // La fila que ya corría sigue; las canceladas vuelven a poder pedirse.
    expect(rows[0].textContent).toContain('Generando');
    expect(rows[1].textContent).toContain('¿Cómo puedo solucionar esto?');
    expect(rows[2].textContent).toContain('¿Cómo puedo solucionar esto?');
  });

  it('si no se puede pedir el lote (límite) avisa con el mensaje del servidor', async () => {
    improvementService.requestTipsBatch.mockRejectedValue({
      response: { data: { message: 'Hay demasiadas guías de lote en proceso (55).' } },
    });
    await open();

    await generate();

    expect(notification.error).toHaveBeenCalledWith(
      'Hay demasiadas guías de lote en proceso (55).',
    );
    expect((q('generate-batch') as HTMLButtonElement).disabled).toBe(false);
  });

  it('las filas que ya tienen un trabajo activo no se vuelven a pedir en el lote', async () => {
    improvementService.requestTipsAsync.mockResolvedValue({
      data: { jobId: 'job-9', status: 'QUEUED' },
    });
    improvementService.requestTipsBatch.mockResolvedValue(accepted('c2', 'c3'));
    await open();
    (
      document.body.querySelectorAll('[data-testid="request-tips"]')[0] as HTMLButtonElement
    ).click();
    await flushPromises();

    await generate();

    expect(
      improvementService.requestTipsBatch.mock.calls[0][0].map(
        (i: { controlId: string }) => i.controlId,
      ),
    ).toEqual(['c2', 'c3']);
  });

  it('un control en dos filas comparte el trabajo del lote', async () => {
    improvementService.requestTipsBatch.mockResolvedValue(accepted('c1'));
    aiJobsService.getMany.mockResolvedValue({ data: [done('job-1', 'c1')] });
    await open([suggestion('c1', 's1'), suggestion('c1', 's2')]);

    await generate();
    await advance(3000);

    expect(aiJobsService.getMany.mock.calls[0][0]).toEqual(['job-1']);
    expect(document.body.textContent?.match(/Guía de c1/g)).toHaveLength(2);
  });

  it('al reabrir tras recargar, los trabajos de lote guardados se consultan juntos', async () => {
    window.localStorage.setItem(
      'prisma.aiGuideJobs.eval-1',
      JSON.stringify({ 'c1:s1': 'job-1', 'c2:s2': 'job-2' }),
    );
    aiJobsService.get
      .mockResolvedValueOnce({ data: job('job-1', 'c1', 'RUNNING') })
      .mockResolvedValueOnce({ data: job('job-2', 'c2', 'QUEUED') });
    aiJobsService.getMany.mockResolvedValue({
      data: [done('job-1', 'c1'), done('job-2', 'c2')],
    });
    await open([suggestion('c1', 's1'), suggestion('c2', 's2')]);
    expect(q('batch-progress')!.textContent).toContain('0 de 2 listas');

    await advance(3000);

    expect(aiJobsService.getMany).toHaveBeenCalledTimes(1);
    expect(q('batch-progress')!.textContent).toContain('2 de 2 listas');
  });

  it('cerrar el modal corta la consulta del lote', async () => {
    improvementService.requestTipsBatch.mockResolvedValue(accepted('c1'));
    aiJobsService.getMany.mockResolvedValue({ data: [job('job-1', 'c1', 'RUNNING')] });
    await open([suggestion('c1', 's1')]);
    await generate();
    byText('Cerrar').click();
    await flushPromises();
    aiJobsService.getMany.mockClear();

    await advance(60_000);

    expect(aiJobsService.getMany).not.toHaveBeenCalled();
  });
});

describe('ImprovementView — comparativa con la línea base (RF-PLN-07)', () => {
  const comparison = (deviationPoints: number) => ({
    summary: {
      total: 1,
      replanned: 1,
      averageShiftDays: 15,
      priorityChanged: 0,
      responsibleChanged: 0,
      onTime: 0,
      late: 0,
      delayed: 1,
      plannedDue: 1,
      completed: 0,
      plannedPercent: 100,
      actualPercent: 0,
      deviationPoints,
    },
    items: [
      {
        id: '1',
        controlCode: 'PS.1-1',
        action: 'Acción 1',
        status: 'PENDING',
        baselineDueDate: '2026-11-01',
        dueDate: '2026-11-16',
        dueDateShiftDays: 15,
        replanned: true,
        baselinePriority: 'HIGH',
        priority: 'HIGH',
        priorityChanged: false,
        baselineResponsible: 'Ana',
        responsible: 'Ana',
        responsibleChanged: false,
        completedAt: null,
        compliance: 'DELAYED',
        delayDays: 8,
      },
    ],
  });

  it('carga la comparativa de la evaluación y la muestra', async () => {
    improvementService.getByEvaluation.mockResolvedValue({ data: [plan('1', 'HIGH', 'PENDING')] });
    improvementService.getBaseline.mockResolvedValue({ data: comparison(-100) });

    await mountView();

    expect(improvementService.getBaseline).toHaveBeenCalledWith('eval-1');
    const section = document.body.querySelector('[data-test="baseline-section"]')!;
    expect(section.textContent).toContain('Desvío -100 pts');
    expect(section.textContent).toContain('+15 días');
    expect(section.textContent).toContain('Atrasada (8 días)');
  });

  it('sin acciones muestra el estado vacío', async () => {
    await mountView();

    expect(document.body.querySelector('[data-test="baseline-empty"]')).not.toBeNull();
  });

  it('si la comparativa falla, el resto de la pantalla sigue funcionando', async () => {
    const error = vi.spyOn(console, 'error').mockImplementation(() => undefined);
    improvementService.getByEvaluation.mockResolvedValue({ data: [plan('1', 'HIGH', 'PENDING')] });
    improvementService.getBaseline.mockRejectedValue(new Error('500'));

    await mountView();

    expect(document.body.querySelector('[data-test="baseline-empty"]')).not.toBeNull();
    expect(document.body.querySelector('[data-test="plan-count"]')!.textContent).toContain('1');
    error.mockRestore();
  });

  it('vuelve a pedir la comparativa después de cambiar una acción', async () => {
    const pending = [plan('1', 'HIGH', 'PENDING')];
    improvementService.getByEvaluation.mockResolvedValue({ data: pending });

    await mountView();
    expect(improvementService.getBaseline).toHaveBeenCalledTimes(1);
    await openEditorFor(0);
    setValue(editCommentsBox(), 'nuevo comentario');
    buttonWithText('Guardar cambios')!.click();
    await flushPromises();

    expect(improvementService.update).toHaveBeenCalled();
    expect(improvementService.getBaseline).toHaveBeenCalledTimes(2);
  });
});

describe('ImprovementView: acciones por rol', () => {
  const asRole = (role: string) =>
    auth.hasAnyRole.mockImplementation((...roles: string[]) => roles.includes(role));

  it.each([
    ['PRISMA_ADMIN', true, true],
    ['ORG_RESPONSIBLE', true, true],
    ['AUDITOR', false, true],
    ['INTERNAL_EVALUATOR', false, false],
    ['VIEWER', false, false],
  ])('%s: crear acciones %s, exportar %s', async (role, creates, exports) => {
    asRole(role);
    const wrapper = await mountView();

    expect(buttonWithText('Nueva Acción') !== undefined).toBe(creates);
    expect(wrapper.find('[data-test="export-button"]').exists()).toBe(exports);
    expect(wrapper.findComponent({ name: 'MaturityGapSection' }).props('canCreate')).toBe(creates);
  });

  it('en una evaluación aprobada, crear queda deshabilitado y explica por qué', async () => {
    asRole('ORG_RESPONSIBLE');
    evaluationsService.getById.mockResolvedValue({ data: { status: 'APPROVED' } });
    const wrapper = await mountView();

    expect(buttonWithText('Nueva Acción')!.getAttribute('title')).toContain('Aprobada');
    expect(
      wrapper.findComponent({ name: 'MaturityGapSection' }).props('createBlockedReason'),
    ).toContain('Aprobada');
  });
});
