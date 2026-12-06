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

const row = (roles: string[], ownAccount: boolean) => ({
  id: 'ficha-1',
  firstName: 'Ana',
  lastName: 'Pérez',
  email: 'ana@prisma.local',
  roles,
  organizationIds: ['org-1'],
  organizationNames: ['Acme'],
  enabled: true,
  canLogin: true,
  systemAccount: false,
  ownAccount,
});

async function openEdit(user: ReturnType<typeof row>) {
  // La organización tiene otro responsable: sin él, el formulario no deja sumar evaluadores.
  const responsible = { ...row(['ORG_RESPONSIBLE'], false), id: 'ficha-2' };
  usersService.getAll.mockResolvedValue({ data: { data: [user, responsible], total: 2 } });
  const wrapper = mount(UsersView, {
    attachTo: document.body,
    global: { stubs: { RouterLink: true } },
  });
  await flushPromises();
  await wrapper.find('[data-testid="edit-user"]').trigger('click');
  await flushPromises();
  return wrapper;
}

const inBody = <T extends Element = HTMLElement>(selector: string) =>
  document.body.querySelector<T>(selector);
const evaluator = () => inBody<HTMLInputElement>('input[value="INTERNAL_EVALUATOR"]')!;
const hint = () => inBody('[data-testid="own-evaluator-role-hint"]');

async function save() {
  inBody<HTMLFormElement>('form')!.dispatchEvent(new Event('submit'));
  await flushPromises();
}

describe('UsersView: rol de evaluador interno en la cuenta propia', () => {
  beforeEach(() => {
    setActivePinia(createPinia());
    vi.clearAllMocks();
    document.body.innerHTML = '';
    auth.isAdmin = false;
    organizationsService.getAll.mockResolvedValue({ data: { data: [], total: 0 } });
    usersService.invitationAvailability.mockResolvedValue({ data: { emailConfigured: true } });
  });

  it('un responsable no puede marcárselo y ve el motivo', async () => {
    const wrapper = await openEdit(row(['ORG_RESPONSIBLE'], true));

    expect(evaluator().disabled).toBe(true);
    expect(evaluator().checked).toBe(false);
    expect(hint()?.textContent).toContain('No podés darte el rol de evaluador interno');
    wrapper.unmount();
  });

  it('guarda sus otros datos sin cambiar los roles', async () => {
    const wrapper = await openEdit(row(['ORG_RESPONSIBLE'], true));
    usersService.update.mockResolvedValue({ data: row(['ORG_RESPONSIBLE'], true) });

    await save();

    expect(usersService.update).toHaveBeenCalledTimes(1);
    expect(usersService.update.mock.calls[0]![1].roles).toEqual(['ORG_RESPONSIBLE']);
    wrapper.unmount();
  });

  it('si ya lo tiene, lo conserva al guardar', async () => {
    const roles = ['ORG_RESPONSIBLE', 'INTERNAL_EVALUATOR'];
    const wrapper = await openEdit(row(roles, true));
    usersService.update.mockResolvedValue({ data: row(roles, true) });

    expect(evaluator().checked).toBe(true);
    expect(evaluator().disabled).toBe(false);
    await save();

    expect(usersService.update.mock.calls[0]![1].roles).toEqual(roles);
    wrapper.unmount();
  });

  it('si ya lo tiene, puede quitárselo y arrepentirse antes de guardar', async () => {
    const wrapper = await openEdit(row(['ORG_RESPONSIBLE', 'INTERNAL_EVALUATOR'], true));

    expect(hint()?.textContent).toContain('puede volver a dártelo');
    evaluator().click();
    await flushPromises();
    expect(evaluator().checked).toBe(false);
    expect(evaluator().disabled).toBe(false);

    usersService.update.mockResolvedValue({ data: row(['ORG_RESPONSIBLE'], true) });
    await save();

    expect(usersService.update.mock.calls[0]![1].roles).toEqual(['ORG_RESPONSIBLE']);
    wrapper.unmount();
  });

  it('un responsable sí puede dárselo a otro usuario', async () => {
    const wrapper = await openEdit(row(['VIEWER'], false));

    expect(evaluator().disabled).toBe(false);
    expect(hint()).toBeNull();
    wrapper.unmount();
  });

  it('un administrador sí puede dárselo a sí mismo', async () => {
    auth.isAdmin = true;
    const wrapper = await openEdit(row(['PRISMA_ADMIN'], true));

    expect(evaluator().disabled).toBe(false);
    expect(hint()).toBeNull();
    wrapper.unmount();
  });
});
