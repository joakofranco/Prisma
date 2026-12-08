import { describe, it, expect, vi, beforeEach } from 'vitest';
import { mount, flushPromises } from '@vue/test-utils';

const auditService = vi.hoisted(() => ({ getObservations: vi.fn(), getVerdicts: vi.fn() }));
const evidenceService = vi.hoisted(() => ({
  getByEvaluation: vi.fn(),
  getSavedCitations: vi.fn(),
  getSuggestions: vi.fn(),
}));
const evaluationsService = vi.hoisted(() => ({
  getById: vi.fn(),
  getFlags: vi.fn(),
  getOrgComments: vi.fn(),
  getSubcategoryComments: vi.fn(),
  getResponseObservations: vi.fn(),
  saveProgress: vi.fn(),
}));
const catalogService = vi.hoisted(() => ({ getByVersion: vi.fn() }));

vi.mock('@/services/resources', () => ({
  auditService,
  evidenceService,
  evaluationsService,
  catalogService,
}));
vi.mock('@/composables/useUtils', () => ({
  useNotification: () => ({ success: vi.fn(), error: vi.fn() }),
}));
vi.mock('@/stores/auth', () => ({ useAuthStore: () => ({ hasAnyRole: () => true }) }));
vi.mock('vue-router', () => ({ useRoute: () => ({ params: { evaluationId: 'eval-1' } }) }));

import AuditView from '@/views/audit/AuditView.vue';
import type { ResponseObservation, SubcategoryComment } from '@/types';

const control = (id: string, code: string) => ({
  id,
  code,
  description: `desc ${code}`,
  targetLevel: 1,
});

const catalog = {
  functions: [
    {
      id: 'f',
      name: 'F',
      description: '',
      categories: [
        {
          id: 'c',
          name: 'C',
          description: '',
          subcategories: [
            {
              id: 'sub-1',
              code: 'ID.GA-1',
              name: 'Inventario',
              description: '',
              requirements: [
                {
                  id: 'r',
                  code: 'R',
                  description: '',
                  controls: [control('ctl-1', 'AD.1'), control('ctl-2', 'AD.2')],
                },
              ],
            },
          ],
        },
      ],
    },
  ],
};

const subcategoryComment = (over: Partial<SubcategoryComment> = {}): SubcategoryComment => ({
  subcategoryId: 'sub-1',
  comment: 'comentario de la subcategoría',
  updatedBy: 'u-1',
  updatedByName: 'Elena Evaluadora',
  updatedAt: '2026-12-01T13:30:00Z',
  ...over,
});

const observation = (over: Partial<ResponseObservation> = {}): ResponseObservation => ({
  controlId: 'ctl-2',
  observations: 'observación del control',
  authorName: 'Pablo Evaluador',
  writtenAt: '2026-12-02T13:30:00Z',
  ...over,
});

async function mountView(
  comments: SubcategoryComment[],
  observations: ResponseObservation[],
  status = 'IN_AUDIT',
) {
  evaluationsService.getById.mockResolvedValue({
    data: { id: 'eval-1', name: 'E', status, catalogVersion: '5.0' },
  });
  evaluationsService.getSubcategoryComments.mockResolvedValue({ data: comments });
  evaluationsService.getResponseObservations.mockResolvedValue({ data: observations });
  const wrapper = mount(AuditView, { global: { stubs: { RouterLink: true } } });
  await flushPromises();
  return wrapper;
}

const section = '[data-testid="audit-evaluator-notes"]';
const group = '[data-testid="audit-evaluator-note-group"]';
const note = '[data-testid="evaluator-note"]';

describe('AuditView: anotaciones del evaluador (solo lectura)', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    auditService.getObservations.mockResolvedValue({ data: [] });
    auditService.getVerdicts.mockResolvedValue({ data: [] });
    evaluationsService.getFlags.mockResolvedValue({ data: [] });
    evaluationsService.getOrgComments.mockResolvedValue({ data: [] });
    evidenceService.getByEvaluation.mockResolvedValue({ data: [] });
    evidenceService.getSavedCitations.mockResolvedValue({ data: [] });
    catalogService.getByVersion.mockResolvedValue({ data: catalog });
  });

  it('las muestra rotuladas «Evaluador», con destino, nombre y fecha', async () => {
    const wrapper = await mountView([subcategoryComment()], [observation()]);

    expect(wrapper.find(section).text()).toContain('Anotaciones del evaluador (2)');
    const groups = wrapper.findAll(group);
    expect(groups.map((g) => g.find('h4').text())).toEqual([
      'Subcategoría ID.GA-1 — Inventario',
      'Control AD.2',
    ]);
    for (const [index, text, author, date] of [
      [0, 'comentario de la subcategoría', 'Elena Evaluadora', '01/12/2026'],
      [1, 'observación del control', 'Pablo Evaluador', '02/12/2026'],
    ] as const) {
      const entry = groups[index].find(note).text();
      expect(entry).toContain('Evaluador');
      expect(entry).toContain(text);
      expect(entry).toContain(author);
      expect(entry).toContain(date);
    }
  });

  it('van junto a los comentarios del responsable, sin mezclarse', async () => {
    evaluationsService.getOrgComments.mockResolvedValue({
      data: [
        {
          id: 'x',
          controlId: 'ctl-2',
          subcategoryId: null,
          comment: 'del responsable',
          authorName: 'Rosa Responsable',
          createdAt: '2026-12-01T13:30:00Z',
          updatedAt: null,
          mine: false,
        },
      ],
    });
    const wrapper = await mountView([], [observation()]);

    expect(wrapper.find(section).text()).not.toContain('del responsable');
    const org = wrapper.find('[data-testid="audit-org-comments"]');
    expect(org.text()).toContain('del responsable');
    expect(org.text()).not.toContain('observación del control');
    const row = wrapper.findAll('[data-testid="verdict-row"]')[1];
    expect(row.find('[data-testid="verdict-evaluator-notes"]').exists()).toBe(true);
    expect(row.find('[data-testid="verdict-org-comments"]').exists()).toBe(true);
  });

  it('en el dictamen la observación aparece solo junto a su control', async () => {
    const wrapper = await mountView([subcategoryComment()], [observation()]);

    const rows = wrapper.findAll('[data-testid="verdict-row"]');
    expect(rows[0].find('[data-testid="verdict-evaluator-notes"]').exists()).toBe(false);
    const details = rows[1].find('[data-testid="verdict-evaluator-notes"]');
    expect(details.find('summary').text()).toContain('Observación del Evaluador');
    expect(details.text()).toContain('observación del control');
    expect(details.text()).toContain('Pablo Evaluador');
    expect(details.text()).not.toContain('comentario de la subcategoría');
  });

  it('son de solo lectura y el texto no se interpreta como HTML', async () => {
    const wrapper = await mountView(
      [],
      [observation({ observations: '<img src=x onerror="alert(1)">' })],
    );

    const area = wrapper.find(section);
    expect(area.find('textarea').exists()).toBe(false);
    expect(area.find('input').exists()).toBe(false);
    expect(area.find('button').exists()).toBe(false);
    expect(area.find('img').exists()).toBe(false);
    expect(area.text()).toContain('<img src=x onerror="alert(1)">');
    expect(evaluationsService.saveProgress).not.toHaveBeenCalled();
  });

  it('sin autor o fecha conocidos lo dice, sin inventarlos', async () => {
    const wrapper = await mountView(
      [subcategoryComment({ updatedBy: null, updatedByName: null, updatedAt: null })],
      [observation({ authorName: null, writtenAt: null })],
    );

    const notes = wrapper.find(section).findAll(note);
    expect(notes).toHaveLength(2);
    for (const entry of notes) {
      expect(entry.text()).toContain('Autor no identificado');
      expect(entry.text()).not.toContain('·');
    }
  });

  it('se ven con la evaluación fuera de auditoría', async () => {
    const wrapper = await mountView([], [observation()], 'APPROVED');

    expect(wrapper.find(section).text()).toContain('observación del control');
  });

  it('sin anotaciones lo dice', async () => {
    const wrapper = await mountView([subcategoryComment({ comment: null })], []);

    expect(wrapper.find('[data-testid="audit-evaluator-notes-empty"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="verdict-evaluator-notes"]').exists()).toBe(false);
  });

  it('si no cargan, avisa en lugar de decir que no hay, y permite reintentar', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => {});
    evaluationsService.getById.mockResolvedValue({
      data: { id: 'eval-1', status: 'IN_AUDIT', catalogVersion: '5.0' },
    });
    evaluationsService.getSubcategoryComments.mockResolvedValue({ data: [] });
    evaluationsService.getResponseObservations.mockRejectedValueOnce(new Error('boom'));
    evaluationsService.getResponseObservations.mockResolvedValue({ data: [observation()] });
    const wrapper = mount(AuditView, { global: { stubs: { RouterLink: true } } });
    await flushPromises();

    expect(wrapper.find(section).text()).toContain('No se pudieron cargar las anotaciones');
    expect(wrapper.find('[data-testid="audit-evaluator-notes-empty"]').exists()).toBe(false);

    await wrapper.find('[data-testid="audit-evaluator-notes-retry"]').trigger('click');
    await flushPromises();

    expect(wrapper.find(section).text()).toContain('observación del control');
  });

  it('una anotación sobre un control que no está en el catálogo no se pierde', async () => {
    const wrapper = await mountView([], [observation({ controlId: 'ctl-9' })]);

    expect(wrapper.find(group).text()).toContain('Control sin identificar');
    expect(wrapper.find(group).text()).toContain('observación del control');
  });
});
