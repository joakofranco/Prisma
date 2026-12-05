import { describe, it, expect, vi, beforeEach } from 'vitest';
import { mount, flushPromises } from '@vue/test-utils';
import { setActivePinia, createPinia } from 'pinia';

const usersService = vi.hoisted(() => ({
  getAll: vi.fn(),
  update: vi.fn(),
  invitationAvailability: vi.fn(),
}));
const organizationsService = vi.hoisted(() => ({ getAll: vi.fn() }));
const auth = vi.hoisted(() => ({ isAdmin: true }));

vi.mock('@/services/resources', () => ({ usersService, organizationsService }));
vi.mock('@/composables/useUtils', async (orig) => ({
  ...(await orig<typeof import('@/composables/useUtils')>()),
  useNotification: () => ({ success: vi.fn(), error: vi.fn(), warning: vi.fn() }),
}));
vi.mock('@/stores/auth', () => ({
  useAuthStore: () => ({ isAdmin: auth.isAdmin, user: { id: 'sub' }, hasAnyRole: () => true }),
}));
vi.mock('vue-router', () => ({
  useRoute: () => ({ query: {} }),
  useRouter: () => ({ replace: vi.fn(), push: vi.fn() }),
}));

import UsersView from '@/views/users/UsersView.vue';
import { ROLE_COMBINATION_REASON } from '@/utils/auditConflict';

const row = (roles: string[]) => ({
  id: 'u1',
  firstName: 'Ana',
  lastName: 'Pérez',
  email: 'ana@prisma.local',
  roles,
  organizationIds: ['org-1'],
  organizationNames: ['Acme'],
  enabled: true,
  canLogin: true,
  systemAccount: false,
  ownAccount: false,
});

async function mountView(users: ReturnType<typeof row>[]) {
  usersService.getAll.mockResolvedValue({ data: { data: users, total: users.length } });
  const wrapper = mount(UsersView, {
    attachTo: document.body,
    global: { stubs: { RouterLink: true } },
  });
  await flushPromises();
  return wrapper;
}

async function openEdit(roles: string[]) {
  const wrapper = await mountView([row(roles)]);
  await wrapper.find('[data-testid="edit-user"]').trigger('click');
  await flushPromises();
  return wrapper;
}

async function openCreate() {
  const wrapper = await mountView([]);
  await wrapper
    .findAll('button')
    .find((b) => b.text().includes('Nuevo Usuario'))!
    .trigger('click');
  await flushPromises();
  return wrapper;
}

const checkbox = (value: string) =>
  document.body.querySelector<HTMLInputElement>(`input[value="${value}"]`)!;
const hint = () => document.body.querySelector('[data-testid="role-combination-hint"]');

async function click(value: string) {
  checkbox(value).click();
  await flushPromises();
}

describe('UsersView: responsable de organización y auditor no se combinan', () => {
  beforeEach(() => {
    setActivePinia(createPinia());
    vi.clearAllMocks();
    document.body.innerHTML = '';
    auth.isAdmin = true;
    organizationsService.getAll.mockResolvedValue({ data: { data: [], total: 0 } });
    usersService.invitationAvailability.mockResolvedValue({ data: { emailConfigured: true } });
  });

  it.each([
    ['ORG_RESPONSIBLE', 'AUDITOR'],
    ['AUDITOR', 'ORG_RESPONSIBLE'],
  ])('en el alta, al marcar %s no se puede marcar %s y se ve el motivo', async (first, other) => {
    const wrapper = await openCreate();
    expect(hint()).toBeNull();

    await click('PRISMA_ADMIN');
    await click(first);

    expect(checkbox(other).disabled).toBe(true);
    expect(checkbox(first).disabled).toBe(false);
    expect(hint()?.textContent?.trim()).toBe(ROLE_COMBINATION_REASON);

    await click(first);
    expect(checkbox(other).disabled).toBe(false);
    wrapper.unmount();
  });

  it.each([
    [['ORG_RESPONSIBLE'], 'AUDITOR'],
    [['AUDITOR'], 'ORG_RESPONSIBLE'],
  ])('al editar a quien tiene %s no se puede sumar %s', async (roles, other) => {
    const wrapper = await openEdit(roles);

    expect(checkbox(other).disabled).toBe(true);
    expect(hint()?.textContent).toContain('conflicto de interés');
    wrapper.unmount();
  });

  it('una cuenta que ya tiene ambos se puede seguir editando y guarda sus roles', async () => {
    const wrapper = await openEdit(['ORG_RESPONSIBLE', 'AUDITOR']);
    usersService.update.mockResolvedValue({ data: row(['ORG_RESPONSIBLE', 'AUDITOR']) });

    expect(checkbox('ORG_RESPONSIBLE').disabled).toBe(false);
    expect(checkbox('AUDITOR').disabled).toBe(false);
    expect(hint()?.textContent).toContain('Se conserva mientras no se le quite uno');

    document.body.querySelector('form')!.dispatchEvent(new Event('submit'));
    await flushPromises();

    expect(usersService.update.mock.calls[0]![1].roles).toEqual(['ORG_RESPONSIBLE', 'AUDITOR']);
    wrapper.unmount();
  });

  it('un responsable no puede sumarle «Responsable» a un auditor', async () => {
    auth.isAdmin = false;
    const wrapper = await openEdit(['AUDITOR']);

    expect(checkbox('ORG_RESPONSIBLE').disabled).toBe(true);
    expect(hint()?.textContent).toContain('conflicto de interés');
    wrapper.unmount();
  });
});
