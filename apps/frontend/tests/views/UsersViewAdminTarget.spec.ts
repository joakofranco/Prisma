import { describe, it, expect, vi, beforeEach } from 'vitest';
import { mount, flushPromises } from '@vue/test-utils';
import { setActivePinia, createPinia } from 'pinia';

const usersService = vi.hoisted(() => ({
  getAll: vi.fn(),
  create: vi.fn(),
  update: vi.fn(),
  delete: vi.fn(),
  resendInvitation: vi.fn(),
  invitationAvailability: vi.fn(),
}));
const organizationsService = vi.hoisted(() => ({ getAll: vi.fn() }));
const notification = vi.hoisted(() => ({ success: vi.fn(), error: vi.fn(), warning: vi.fn() }));
const auth = vi.hoisted(() => ({ isAdmin: false }));

vi.mock('@/services/resources', () => ({ usersService, organizationsService }));
vi.mock('@/composables/useUtils', async (orig) => ({
  ...(await orig<typeof import('@/composables/useUtils')>()),
  useNotification: () => notification,
}));
vi.mock('@/stores/auth', () => ({
  useAuthStore: () => ({
    isAdmin: auth.isAdmin,
    user: { id: 'sub-de-keycloak' },
    hasAnyRole: () => true,
  }),
}));
vi.mock('vue-router', () => ({
  useRoute: () => ({ query: {} }),
  useRouter: () => ({ replace: vi.fn(), push: vi.fn() }),
}));

import UsersView from '@/views/users/UsersView.vue';

const REASON = 'Solo un administrador de la plataforma puede modificar la cuenta de otro';
const BUTTONS = ['edit-user', 'toggle-user', 'delete-user', 'resend-invitation'];

const row = (id: string, roles: string[]) => ({
  id,
  firstName: 'Ana',
  lastName: 'Pérez',
  email: `${id}@prisma.local`,
  roles,
  organizationIds: ['org-1'],
  organizationNames: ['Acme'],
  enabled: true,
  canLogin: true,
  invitedAt: '2026-12-01T10:00:00Z',
  invitationAcceptedAt: null,
  systemAccount: false,
  ownAccount: false,
});

async function mountView() {
  const users = [
    row('admin', ['ORG_RESPONSIBLE', 'PRISMA_ADMIN']),
    row('evaluador', ['INTERNAL_EVALUATOR']),
  ];
  usersService.getAll.mockResolvedValue({ data: { data: users, total: users.length } });
  const wrapper = mount(UsersView, { global: { stubs: { RouterLink: true } } });
  await flushPromises();
  return wrapper;
}

type View = Awaited<ReturnType<typeof mountView>>;

const button = (wrapper: View, index: number, testId: string) =>
  wrapper.findAll('tbody tr')[index]!.find<HTMLButtonElement>(`[data-testid="${testId}"]`);

describe('UsersView: filas de administradores de la plataforma', () => {
  beforeEach(() => {
    setActivePinia(createPinia());
    vi.clearAllMocks();
    auth.isAdmin = false;
    organizationsService.getAll.mockResolvedValue({ data: { data: [], total: 0 } });
    usersService.invitationAvailability.mockResolvedValue({ data: { emailConfigured: true } });
  });

  it.each(BUTTONS)('un responsable ve «%s» deshabilitado y con el motivo', async (testId) => {
    const wrapper = await mountView();

    const target = button(wrapper, 0, testId);
    expect(target.element.disabled).toBe(true);
    expect(target.attributes('title')).toContain(REASON);
  });

  it.each(BUTTONS)('un responsable puede usar «%s» en los demás usuarios', async (testId) => {
    const wrapper = await mountView();

    const target = button(wrapper, 1, testId);
    expect(target.element.disabled).toBe(false);
    expect(target.attributes('title') ?? '').not.toContain(REASON);
  });

  it.each(BUTTONS)('un administrador puede usar «%s» sobre otro administrador', async (testId) => {
    auth.isAdmin = true;
    const wrapper = await mountView();

    expect(button(wrapper, 0, testId).element.disabled).toBe(false);
  });
});
