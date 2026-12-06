import { describe, it, expect, vi, beforeEach } from 'vitest';
import { mount, flushPromises } from '@vue/test-utils';

const auditService = vi.hoisted(() => ({
  getObservations: vi.fn(),
  getVerdicts: vi.fn(),
}));
const evidenceService = vi.hoisted(() => ({
  getByEvaluation: vi.fn(),
  getSavedCitations: vi.fn(),
  getSuggestions: vi.fn(),
}));
const evaluationsService = vi.hoisted(() => ({
  getById: vi.fn(),
  getFlags: vi.fn(),
  getOrgComments: vi.fn(),
  createOrgComment: vi.fn(),
  updateOrgComment: vi.fn(),
  deleteOrgComment: vi.fn(),
  getSubcategoryComments: vi.fn(() => Promise.resolve({ data: [] })),
  getResponseObservations: vi.fn(() => Promise.resolve({ data: [] })),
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
import { installMemoryStorage } from '../helpers/memoryStorage';
import type { OrgComment } from '@/types';

const control = (id: string, code: string) => ({
  id,
  code,
  description: `desc ${code}`,
  targetLevel: 1,
});

const catalogWith = (...controls: ReturnType<typeof control>[]) => ({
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
              requirements: [{ id: 'r', code: 'R', description: '', controls }],
            },
          ],
        },
      ],
    },
  ],
});

const profileCatalog = catalogWith(control('ctl-1', 'AD.1'), control('ctl-2', 'AD.2'));

const comment = (id: string, over: Partial<OrgComment>): OrgComment => ({
  id,
  controlId: null,
  subcategoryId: null,
  comment: `texto ${id}`,
  authorName: 'Rosa Responsable',
  createdAt: '2026-12-01T13:30:00Z',
  updatedAt: null,
  mine: false,
  ...over,
});

async function mountView(comments: OrgComment[], status = 'IN_AUDIT', communityProfileId = 'p') {
  evaluationsService.getById.mockResolvedValue({
    data: { id: 'eval-1', name: 'E', status, catalogVersion: '5.0', communityProfileId },
  });
  evaluationsService.getOrgComments.mockResolvedValue({ data: comments });
  const wrapper = mount(AuditView, { global: { stubs: { RouterLink: true } } });
  await flushPromises();
  return wrapper;
}

const section = '[data-testid="audit-org-comments"]';
const group = '[data-testid="audit-org-comment-group"]';

describe('AuditView: comentarios del responsable (solo lectura)', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    installMemoryStorage();
    auditService.getObservations.mockResolvedValue({ data: [] });
    auditService.getVerdicts.mockResolvedValue({ data: [] });
    evaluationsService.getFlags.mockResolvedValue({ data: [] });
    evidenceService.getByEvaluation.mockResolvedValue({ data: [] });
    evidenceService.getSavedCitations.mockResolvedValue({ data: [] });
    catalogService.getByVersion.mockResolvedValue({ data: profileCatalog });
  });

  it('los muestra por subcategoría y por control, con nombre y fecha', async () => {
    const wrapper = await mountView([
      comment('a', { controlId: 'ctl-2' }),
      comment('b', { subcategoryId: 'sub-1', updatedAt: '2026-12-02T13:30:00Z' }),
      comment('c', { controlId: 'ctl-2', authorName: 'Usuario Eliminado' }),
    ]);

    expect(wrapper.find(section).text()).toContain('Comentarios del responsable (3)');
    const groups = wrapper.findAll(group);
    expect(groups).toHaveLength(2);
    expect(groups[0].text()).toContain('Subcategoría ID.GA-1 — Inventario');
    expect(groups[0].text()).toContain('texto b');
    expect(groups[0].text()).toContain('Rosa Responsable');
    expect(groups[0].text()).toContain('01/12/2026');
    expect(groups[0].text()).toContain('editado el');
    expect(groups[1].text()).toContain('Control AD.2');
    expect(groups[1].text()).toContain('desc AD.2');
    expect(groups[1].text()).toContain('Usuario Eliminado');
    expect(groups[1].findAll('[data-testid="org-comment"]')).toHaveLength(2);
  });

  it('en el dictamen aparecen junto a su control y solo ahí', async () => {
    const wrapper = await mountView([comment('a', { controlId: 'ctl-2' })]);

    const rows = wrapper.findAll('[data-testid="verdict-row"]');
    expect(rows[0].find('[data-testid="verdict-org-comments"]').exists()).toBe(false);
    const details = rows[1].find('[data-testid="verdict-org-comments"]');
    expect(details.find('summary').text()).toContain('Comentarios del responsable (1)');
    expect(details.text()).toContain('texto a');
    expect(details.text()).toContain('Rosa Responsable');
  });

  it('no ofrece escribir, editar ni eliminar, aunque el comentario figure como propio', async () => {
    const wrapper = await mountView([comment('a', { controlId: 'ctl-1', mine: true })]);

    for (const area of [
      wrapper.find(section),
      wrapper.find('[data-testid="verdict-org-comments"]'),
    ]) {
      expect(area.find('textarea').exists()).toBe(false);
      for (const action of ['add', 'edit', 'delete', 'save']) {
        expect(area.find(`[data-testid="org-comment-${action}"]`).exists()).toBe(false);
      }
    }
    expect(evaluationsService.createOrgComment).not.toHaveBeenCalled();
    expect(window.localStorage.length).toBe(0);
  });

  it('el texto se muestra como texto, no como HTML', async () => {
    const hostile = '<img src=x onerror="alert(1)">\n<b>negrita</b>';
    const wrapper = await mountView([comment('a', { controlId: 'ctl-1', comment: hostile })]);

    const area = wrapper.find(section);
    expect(area.find('img').exists()).toBe(false);
    expect(area.find('b').exists()).toBe(false);
    expect(area.text()).toContain('<img src=x onerror="alert(1)">');
  });

  it('se ven con la evaluación fuera de auditoría', async () => {
    const wrapper = await mountView([comment('a', { controlId: 'ctl-1' })], 'APPROVED');

    expect(wrapper.find(section).text()).toContain('texto a');
  });

  it('sin comentarios lo dice', async () => {
    const wrapper = await mountView([]);

    expect(wrapper.find('[data-testid="audit-org-comments-empty"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="verdict-org-comments"]').exists()).toBe(false);
  });

  it('si no cargan, avisa en lugar de decir que no hay, y permite reintentar', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => {});
    evaluationsService.getById.mockResolvedValue({
      data: { id: 'eval-1', status: 'IN_AUDIT', catalogVersion: '5.0' },
    });
    evaluationsService.getOrgComments.mockRejectedValueOnce(new Error('boom'));
    evaluationsService.getOrgComments.mockResolvedValue({
      data: [comment('a', { controlId: 'ctl-1' })],
    });
    const wrapper = mount(AuditView, { global: { stubs: { RouterLink: true } } });
    await flushPromises();

    expect(wrapper.find(section).text()).toContain('No se pudieron cargar los comentarios');
    expect(wrapper.find('[data-testid="audit-org-comments-empty"]').exists()).toBe(false);

    await wrapper.find('[data-testid="audit-org-comments-retry"]').trigger('click');
    await flushPromises();

    expect(wrapper.find(section).text()).toContain('texto a');
  });

  it('un comentario sobre un control que quedó fuera del perfil no se pierde', async () => {
    catalogService.getByVersion.mockImplementation((_version: string, profile?: string) =>
      Promise.resolve({
        data: profile ? profileCatalog : catalogWith(control('ctl-9', 'ZZ.9')),
      }),
    );
    const wrapper = await mountView([
      comment('a', { controlId: 'ctl-9' }),
      comment('b', { controlId: 'ctl-1' }),
    ]);

    const groups = wrapper.findAll(group);
    expect(groups.map((g) => g.find('h4').text())).toEqual([
      'Control AD.1',
      'Control ZZ.9 (fuera del perfil de la evaluación)',
    ]);
    expect(groups[1].text()).toContain('texto a');
  });

  it('si falla el catálogo, los comentarios se ven igual', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => {});
    catalogService.getByVersion.mockRejectedValue(new Error('boom'));
    const wrapper = await mountView([comment('a', { controlId: 'ctl-1' })]);

    expect(wrapper.find(group).text()).toContain('Control sin identificar');
    expect(wrapper.find(group).text()).toContain('texto a');
  });

  it('con muchos comentarios largos los lista todos dentro de un área desplazable', async () => {
    const long = 'x'.repeat(5000);
    const wrapper = await mountView(
      Array.from({ length: 80 }, (_, i) => comment(`n${i}`, { controlId: 'ctl-1', comment: long })),
    );

    expect(wrapper.find(section).findAll('[data-testid="org-comment"]')).toHaveLength(80);
    const list = wrapper.find(`${section} [role="group"]`);
    expect(list.classes()).toContain('overflow-y-auto');
    expect(list.attributes('tabindex')).toBe('0');
    expect(list.find('[data-testid="org-comment"] p:last-child').classes()).toContain(
      'break-words',
    );
  });
});
