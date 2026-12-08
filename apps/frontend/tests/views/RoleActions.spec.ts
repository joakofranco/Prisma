import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { mount, flushPromises } from '@vue/test-utils';
import { setActivePinia, createPinia } from 'pinia';
import type { UserRole } from '@/types';

// Qué acciones ofrece cada pantalla según el rol. La referencia son los @PreAuthorize del backend.
const authState = vi.hoisted(() => ({ roles: [] as string[] }));
const dashboardService = vi.hoisted(() => ({ getStats: vi.fn() }));
const evaluationsService = vi.hoisted(() => ({
  getAll: vi.fn(),
  getById: vi.fn(),
  getResponses: vi.fn(),
  getDeletable: vi.fn(),
}));
const organizationsService = vi.hoisted(() => ({ getAll: vi.fn(), getById: vi.fn() }));
const usersService = vi.hoisted(() => ({ getAll: vi.fn(), getInvitationAvailability: vi.fn() }));
const evidenceService = vi.hoisted(() => ({
  getAllowedFormats: vi.fn(),
  getByEvaluation: vi.fn(),
}));
const catalogService = vi.hoisted(() => ({ getByVersion: vi.fn() }));
const notification = vi.hoisted(() => ({ success: vi.fn(), error: vi.fn(), warning: vi.fn() }));

vi.mock('@/services/resources', () => ({
  dashboardService,
  evaluationsService,
  organizationsService,
  usersService,
  evidenceService,
  catalogService,
  aiTraceService: {},
}));
vi.mock('@/composables/useUtils', async (orig) => ({
  ...(await orig<typeof import('@/composables/useUtils')>()),
  useNotification: () => notification,
}));
vi.mock('@/stores/auth', () => ({
  useAuthStore: () => ({
    get isAdmin() {
      return authState.roles.includes('PRISMA_ADMIN');
    },
    user: { id: 'sub-de-keycloak' },
    hasRole: (r: string) => authState.roles.includes(r),
    hasAnyRole: (...r: string[]) => r.some((x) => authState.roles.includes(x)),
  }),
}));
vi.mock('@/stores/notification', () => ({ useNotificationStore: () => notification }));
vi.mock('vue-router', () => ({
  useRoute: () => ({ params: { id: 'org-1', evaluationId: 'eval-1' }, query: {} }),
  useRouter: () => ({ push: vi.fn(), replace: vi.fn() }),
}));

import DashboardView from '@/views/dashboard/DashboardView.vue';
import EvaluationsView from '@/views/evaluations/EvaluationsView.vue';
import OrganizationsView from '@/views/organizations/OrganizationsView.vue';
import OrganizationDetailView from '@/views/organizations/OrganizationDetailView.vue';
import EvidenceView from '@/views/evidence/EvidenceView.vue';
import UsersView from '@/views/users/UsersView.vue';

const ROLES: UserRole[] = [
  'PRISMA_ADMIN',
  'ORG_RESPONSIBLE',
  'INTERNAL_EVALUATOR',
  'AUDITOR',
  'VIEWER',
];
const CREATORS = ['PRISMA_ADMIN', 'ORG_RESPONSIBLE', 'INTERNAL_EVALUATOR'];

const org = (id: string, enabled = true) => ({
  id,
  name: `Organización ${id}`,
  identifier: null,
  identifierIsRut: false,
  sector: 'Público',
  size: 'Grande',
  enabled,
  researchMode: false,
  createdAt: '2026-01-01T00:00:00Z',
});

const mounted: Array<{ unmount: () => void }> = [];

async function render(component: object) {
  const wrapper = mount(component, {
    attachTo: document.body,
    global: {
      mocks: { $router: { push: vi.fn() } },
      stubs: {
        RouterLink: true,
        'router-link': true,
        StatusDoughnutChart: true,
        MaturityBarChart: true,
        MaturityTrendPanel: true,
        EvaluationMaturityTrendChart: true,
      },
    },
  });
  mounted.push(wrapper);
  await flushPromises();
  return wrapper;
}

beforeEach(() => {
  setActivePinia(createPinia());
  vi.clearAllMocks();
  document.body.innerHTML = '';
  authState.roles = [];
  dashboardService.getStats.mockResolvedValue({
    data: { evaluationsByStatus: {}, maturityByFunction: [] },
  });
  evaluationsService.getAll.mockResolvedValue({ data: { data: [], total: 0 } });
  evaluationsService.getDeletable.mockResolvedValue({ data: [] });
  evaluationsService.getById.mockResolvedValue({
    data: { status: 'IN_PROGRESS', catalogVersion: '5.0' },
  });
  evaluationsService.getResponses.mockResolvedValue({ data: [] });
  organizationsService.getAll.mockResolvedValue({ data: { data: [org('org-1')], total: 1 } });
  organizationsService.getById.mockResolvedValue({ data: org('org-1') });
  usersService.getInvitationAvailability.mockResolvedValue({ data: { available: true } });
  catalogService.getByVersion.mockResolvedValue({ data: { functions: [] } });
  evidenceService.getAllowedFormats.mockResolvedValue({
    data: { allowedExtensions: ['pdf'], maxSizeBytes: 1024 },
  });
});

afterEach(() => {
  while (mounted.length) mounted.pop()!.unmount();
});

describe('«Nueva Evaluación» por rol', () => {
  it.each(ROLES)('%s: Panel, listado y detalle de organización', async (role) => {
    authState.roles = [role];
    const expected = CREATORS.includes(role);

    for (const view of [DashboardView, EvaluationsView, OrganizationDetailView]) {
      const wrapper = await render(view);
      expect(wrapper.find('[data-testid="new-evaluation"]').exists()).toBe(expected);
    }
  });

  it('en una organización inactiva queda deshabilitado y explica por qué', async () => {
    authState.roles = ['ORG_RESPONSIBLE'];
    organizationsService.getById.mockResolvedValue({ data: org('org-1', false) });
    const wrapper = await render(OrganizationDetailView);

    expect(wrapper.find('[data-testid="new-evaluation"]').attributes('disabled')).toBeDefined();
    expect(wrapper.find('[data-testid="new-evaluation-blocked"]').text()).toContain('inactiva');
  });
});

describe('Administración de organizaciones: solo PRISMA_ADMIN', () => {
  it.each(ROLES)('%s: listado y detalle', async (role) => {
    authState.roles = [role];
    const isAdmin = role === 'PRISMA_ADMIN';
    organizationsService.getAll.mockResolvedValue({
      data: { data: [org('org-1'), org('org-2', false)], total: 2 },
    });

    const list = await render(OrganizationsView);
    expect(list.find('[data-testid="new-organization"]').exists()).toBe(isAdmin);
    for (const title of [
      'Editar organización',
      'Deshabilitar organización',
      'Reactivar organización',
    ]) {
      expect(list.find(`button[title="${title}"]`).exists(), title).toBe(isAdmin);
    }

    const detail = await render(OrganizationDetailView);
    expect(detail.find('[data-testid="delete-organization"]').exists()).toBe(isAdmin);
    expect(detail.find('[data-testid="organization-actions"]').exists()).toBe(
      CREATORS.includes(role),
    );
  });
});

describe('Evidencias por rol', () => {
  const evidence = (id: string, extra: Record<string, unknown> = {}) => ({
    id,
    evaluationId: 'eval-1',
    fileName: `${id}.pdf`,
    fileSize: 1,
    fileType: 'application/pdf',
    uploadedBy: 'u',
    uploadedAt: '2026-11-05T00:00:00Z',
    aiIndexed: false,
    scanStatus: 'CLEAN',
    indexStatus: 'ERROR',
    canDelete: true,
    ...extra,
  });

  it.each(ROLES)('%s: subir, analizar con IA y eliminar', async (role) => {
    authState.roles = [role];
    const writes = CREATORS.includes(role);
    evidenceService.getByEvaluation.mockResolvedValue({
      data: [evidence('a'), evidence('b', { indexStatus: undefined })],
    });

    const wrapper = await render(EvidenceView);

    expect(wrapper.find('[data-testid="upload-evidence"]').exists()).toBe(writes);
    expect(wrapper.findAll('[data-testid="reindex-evidence"]')).toHaveLength(writes ? 2 : 0);
    expect(wrapper.findAll('[data-testid="delete-evidence"]')).toHaveLength(writes ? 2 : 0);
    expect(wrapper.findAll('button[title="Descargar evidencia"]')).toHaveLength(
      role === 'INTERNAL_EVALUATOR' || role === 'VIEWER' ? 0 : 2,
    );
  });

  it('lo que no puede eliminar por no haberlo subido queda deshabilitado con el motivo', async () => {
    authState.roles = ['INTERNAL_EVALUATOR'];
    evidenceService.getByEvaluation.mockResolvedValue({
      data: [evidence('propia'), evidence('ajena', { canDelete: false })],
    });

    const wrapper = await render(EvidenceView);
    const [own, other] = wrapper.findAll('[data-testid="delete-evidence"]');

    expect(own.attributes('disabled')).toBeUndefined();
    expect(other.attributes('disabled')).toBeDefined();
    expect(other.attributes('title')).toContain('Solo quien subió la evidencia');
  });

  it('con la evaluación fuera de carga, quien escribe ve los botones deshabilitados', async () => {
    authState.roles = ['ORG_RESPONSIBLE'];
    evaluationsService.getById.mockResolvedValue({
      data: { status: 'IN_AUDIT', catalogVersion: '5.0' },
    });
    evidenceService.getByEvaluation.mockResolvedValue({ data: [evidence('a')] });

    const wrapper = await render(EvidenceView);

    for (const id of ['upload-evidence', 'reindex-evidence', 'delete-evidence']) {
      expect(wrapper.find(`[data-testid="${id}"]`).attributes('disabled'), id).toBeDefined();
    }
  });
});

describe('Usuarios: alcance del responsable', () => {
  const user = (id: string, organizationIds: string[]) => ({
    id,
    firstName: 'Ana',
    lastName: id,
    email: `${id}@prisma.local`,
    roles: ['VIEWER'],
    organizationIds,
    organizationNames: [],
    enabled: true,
    canLogin: true,
  });
  const USERS = [user('propio', ['org-1']), user('compartido', ['org-1', 'org-9'])];
  const states = (wrapper: Awaited<ReturnType<typeof render>>, id: string) =>
    wrapper.findAll(`[data-testid="${id}"]`).map((b) => b.attributes('disabled') !== undefined);

  beforeEach(() => {
    usersService.getAll.mockResolvedValue({ data: { data: USERS, total: USERS.length } });
  });

  it('el responsable no puede administrar a quien también está en una organización ajena', async () => {
    authState.roles = ['ORG_RESPONSIBLE'];
    const wrapper = await render(UsersView);

    expect(states(wrapper, 'edit-user')).toEqual([false, true]);
    expect(states(wrapper, 'delete-user')).toEqual([false, true]);
    expect(wrapper.findAll('[data-testid="delete-user"]')[1].attributes('title')).toContain(
      'no pertenece solo a tus organizaciones',
    );
  });

  it('PRISMA_ADMIN administra a todos', async () => {
    authState.roles = ['PRISMA_ADMIN'];
    const wrapper = await render(UsersView);

    expect(states(wrapper, 'edit-user')).toEqual([false, false]);
    expect(states(wrapper, 'delete-user')).toEqual([false, false]);
  });
});
