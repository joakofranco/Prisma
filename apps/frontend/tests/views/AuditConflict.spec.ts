import { describe, it, expect, vi, beforeEach } from 'vitest';
import { mount, flushPromises } from '@vue/test-utils';
import { setActivePinia, createPinia } from 'pinia';

const auditService = vi.hoisted(() => ({ getObservations: vi.fn(), getVerdicts: vi.fn() }));
const evidenceService = vi.hoisted(() => ({
  getByEvaluation: vi.fn(),
  getSavedCitations: vi.fn(),
  getSuggestions: vi.fn(),
}));
const evaluationsService = vi.hoisted(() => ({
  getById: vi.fn(),
  getAll: vi.fn(),
  getFlags: vi.fn(),
  getDeletable: vi.fn(),
  getOrgComments: vi.fn(),
  getSubcategoryComments: vi.fn(),
  getResponseObservations: vi.fn(),
}));
const organizationsService = vi.hoisted(() => ({ getAll: vi.fn() }));
const catalogService = vi.hoisted(() => ({ getByVersion: vi.fn() }));
const reportsService = vi.hoisted(() => ({ generatePreliminaryPDF: vi.fn() }));

vi.mock('@/services/resources', () => ({
  auditService,
  evidenceService,
  evaluationsService,
  organizationsService,
  catalogService,
  reportsService,
  aiTraceService: {},
}));
vi.mock('@/composables/useUtils', async (orig) => ({
  ...(await orig<typeof import('@/composables/useUtils')>()),
  useNotification: () => ({ success: vi.fn(), error: vi.fn(), warning: vi.fn() }),
}));
vi.mock('@/stores/auth', () => ({
  useAuthStore: () => ({ isAdmin: false, isAuditor: true, hasAnyRole: () => true }),
}));
vi.mock('vue-router', () => ({
  useRoute: () => ({ params: { evaluationId: 'eval-1' }, query: {} }),
  useRouter: () => ({ replace: vi.fn(), push: vi.fn() }),
}));

import AuditView from '@/views/audit/AuditView.vue';
import ReportsView from '@/views/reports/ReportsView.vue';
import EvaluationsView from '@/views/evaluations/EvaluationsView.vue';
import EvaluationActionPanel from '@/components/evaluations/EvaluationActionPanel.vue';
import { buildActionPlan } from '@/utils/evaluationActionPlan';
import { AUDIT_CONFLICT_REASON } from '@/utils/auditConflict';
import type { EvaluationStatus } from '@/types';

const evaluation = (status: EvaluationStatus, auditConflict: boolean) => ({
  id: 'eval-1',
  name: 'E',
  organizationId: 'org-1',
  organizationName: 'Acme',
  catalogVersion: '5.0',
  status,
  createdAt: '2026-09-01T00:00:00Z',
  auditConflict,
});

const mountOptions = { global: { stubs: { RouterLink: true } } };

function serve(status: EvaluationStatus, auditConflict: boolean) {
  const data = evaluation(status, auditConflict);
  evaluationsService.getById.mockResolvedValue({ data });
  evaluationsService.getAll.mockImplementation(async (filters?: { status?: string }) => ({
    data: { data: !filters?.status || filters.status === status ? [data] : [], total: 1 },
  }));
}

describe('Conflicto de interés para auditar', () => {
  beforeEach(() => {
    setActivePinia(createPinia());
    vi.clearAllMocks();
    auditService.getObservations.mockResolvedValue({ data: [] });
    auditService.getVerdicts.mockResolvedValue({ data: [] });
    evidenceService.getByEvaluation.mockResolvedValue({ data: [] });
    evidenceService.getSavedCitations.mockResolvedValue({ data: [] });
    evaluationsService.getFlags.mockResolvedValue({ data: [] });
    evaluationsService.getDeletable.mockResolvedValue({ data: [] });
    evaluationsService.getOrgComments.mockResolvedValue({ data: [] });
    evaluationsService.getSubcategoryComments.mockResolvedValue({ data: [] });
    evaluationsService.getResponseObservations.mockResolvedValue({ data: [] });
    organizationsService.getAll.mockResolvedValue({ data: { data: [], total: 0 } });
    catalogService.getByVersion.mockResolvedValue({ data: { functions: [] } });
  });

  it('la pantalla de auditoría explica el motivo y no ofrece nada propio del auditor', async () => {
    serve('IN_AUDIT', true);
    const wrapper = mount(AuditView, mountOptions);
    await flushPromises();

    expect(wrapper.find('[data-testid="audit-conflict"]').text()).toContain(AUDIT_CONFLICT_REASON);
    expect(wrapper.find('[data-testid="verdict-section"]').exists()).toBe(false);
    expect(wrapper.text()).not.toContain('Nueva Observación');
    expect(wrapper.text()).not.toContain('Asistente de IA');
    expect(auditService.getVerdicts).not.toHaveBeenCalled();
    expect(evidenceService.getSavedCitations).not.toHaveBeenCalled();
  });

  it('con conflicto no se ven ni se piden los comentarios del responsable ni las anotaciones', async () => {
    serve('IN_AUDIT', true);
    const wrapper = mount(AuditView, mountOptions);
    await flushPromises();

    expect(wrapper.find('[data-testid="audit-org-comments"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="audit-evaluator-notes"]').exists()).toBe(false);
    expect(evaluationsService.getOrgComments).not.toHaveBeenCalled();
    expect(evaluationsService.getSubcategoryComments).not.toHaveBeenCalled();
    expect(evaluationsService.getResponseObservations).not.toHaveBeenCalled();
  });

  it('sin conflicto la pantalla de auditoría queda como siempre', async () => {
    serve('IN_AUDIT', false);
    const wrapper = mount(AuditView, mountOptions);
    await flushPromises();

    expect(wrapper.find('[data-testid="audit-conflict"]').exists()).toBe(false);
    expect(wrapper.find('[data-testid="verdict-section"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="audit-org-comments"]').exists()).toBe(true);
    expect(wrapper.find('[data-testid="audit-evaluator-notes"]').exists()).toBe(true);
    expect(wrapper.text()).toContain('Nueva Observación');
    expect(auditService.getVerdicts).toHaveBeenCalled();
  });

  it('en el listado la acción de auditar queda deshabilitada con el motivo', async () => {
    serve('READY_FOR_AUDIT', true);
    const wrapper = mount(EvaluationsView, mountOptions);
    await flushPromises();

    const button = wrapper.find('[data-testid="audit-conflict"]');
    expect(button.attributes('disabled')).toBeDefined();
    expect(button.attributes('title')).toBe(AUDIT_CONFLICT_REASON);
    expect(wrapper.html()).not.toContain('Auditar evaluación');
  });

  it('en reportes no se puede bajar el informe preliminar y se explica por qué', async () => {
    serve('IN_AUDIT', true);
    const wrapper = mount(ReportsView, mountOptions);
    await flushPromises();

    expect(wrapper.find('[data-testid="preliminary-conflict"]').text()).toBe(AUDIT_CONFLICT_REASON);
    const buttons = wrapper.find('section[aria-labelledby="preliminary-title"]').findAll('button');
    expect(buttons).toHaveLength(2);
    expect(buttons.every((b) => b.attributes('disabled') !== undefined)).toBe(true);
  });

  it.each<EvaluationStatus>(['READY_FOR_AUDIT', 'IN_AUDIT'])(
    'el panel del detalle no ofrece acciones de auditor en %s y muestra el motivo',
    (status) => {
      const plan = buildActionPlan({
        status,
        evaluationId: 'eval-1',
        hasRole: (...roles) => roles.some((r) => r === 'ORG_RESPONSIBLE' || r === 'AUDITOR'),
        auditConflict: true,
        canDelete: false,
        showAuditorObservations: false,
        evidenceCount: null,
        observations: null,
      });
      const wrapper = mount(EvaluationActionPanel, { props: { plan } });

      expect(plan.primary).toEqual([]);
      expect(plan.secondary.map((a) => a.key)).not.toContain('audit');
      expect(plan.tools.map((t) => t.to)).not.toContain('/audit/eval-1');
      expect(wrapper.find('[data-testid="action-panel-notice"]').text()).toBe(
        AUDIT_CONFLICT_REASON,
      );
    },
  );
});
