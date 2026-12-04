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

const ROLE_REASON = 'Solo un administrador de la plataforma puede dar o quitar el rol de auditor';

const row = (id: string, roles: string[], extra: Record<string, unknown> = {}) => ({
  id,
  firstName: 'Ana',
  lastName: 'Pérez',
  email: `${id}@prisma.local`,
  roles,
  organizationIds: ['org-1'],
  organizationNames: ['Acme'],
  enabled: true,
  canLogin: true,
  systemAccount: false,
  ownAccount: false,
  ...extra,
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

async function openEdit(user: ReturnType<typeof row>) {
  const wrapper = await mountView([user]);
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

const inBody = <T extends Element = HTMLElement>(selector: string) =>
  document.body.querySelector<T>(selector);
const roleCheckbox = (value: string) => inBody<HTMLInputElement>(`input[value="${value}"]`)!;
const emailInput = () => inBody<HTMLInputElement>('input[type="email"]')!;
const passwordInput = () => inBody<HTMLInputElement>('input[placeholder="••••••••"]')!;

describe('UsersView: independencia del auditor', () => {
  beforeEach(() => {
    setActivePinia(createPinia());
    vi.clearAllMocks();
    document.body.innerHTML = '';
    auth.isAdmin = false;
    organizationsService.getAll.mockResolvedValue({ data: { data: [], total: 0 } });
    usersService.invitationAvailability.mockResolvedValue({ data: { emailConfigured: true } });
  });

  it('un responsable no puede marcar «Auditor» al crear un usuario y ve el motivo', async () => {
    await openCreate();

    expect(roleCheckbox('AUDITOR').disabled).toBe(true);
    expect(roleCheckbox('VIEWER').disabled).toBe(false);
    expect(inBody('[data-testid="auditor-role-hint"]')?.textContent).toContain(ROLE_REASON);
  });

  it('un responsable no puede marcar «Auditor» a otro usuario, pero sí cambiarle los datos', async () => {
    await openEdit(row('visor', ['VIEWER']));

    expect(roleCheckbox('AUDITOR').disabled).toBe(true);
    expect(emailInput().disabled).toBe(false);
    expect(passwordInput().disabled).toBe(false);
    expect(inBody('[data-testid="auditor-email-hint"]')).toBeNull();
    expect(inBody('[data-testid="auditor-password-hint"]')).toBeNull();
  });

  it('un responsable ve rol, correo y contraseña de un auditor deshabilitados, con el motivo', async () => {
    await openEdit(row('auditora', ['AUDITOR']));

    expect(roleCheckbox('AUDITOR').checked).toBe(true);
    expect(roleCheckbox('AUDITOR').disabled).toBe(true);
    expect(emailInput().disabled).toBe(true);
    expect(passwordInput().disabled).toBe(true);
    expect(inBody('[data-testid="auditor-email-hint"]')?.textContent).toContain('puede cambiar su');
    expect(inBody('[data-testid="auditor-password-hint"]')?.textContent).toContain(
      'puede cambiar su',
    );
    expect(inBody('[data-testid="auditor-password-hint"]')?.textContent).not.toContain('Mi Cuenta');
  });

  it('en la cuenta propia con rol de auditor indica que la contraseña se cambia en «Mi Cuenta»', async () => {
    await openEdit(row('mia', ['ORG_RESPONSIBLE', 'AUDITOR'], { ownAccount: true }));

    expect(passwordInput().disabled).toBe(true);
    expect(inBody('[data-testid="auditor-password-hint"]')?.textContent).toContain('Mi Cuenta');
  });

  it('al guardar los demás datos de un auditor se conservan su rol y su correo, sin contraseña', async () => {
    const wrapper = await openEdit(row('auditora', ['AUDITOR']));
    usersService.update.mockResolvedValue({ data: row('auditora', ['AUDITOR']) });

    inBody<HTMLFormElement>('form')!.dispatchEvent(new Event('submit'));
    await flushPromises();

    expect(usersService.update).toHaveBeenCalledTimes(1);
    const [, payload] = usersService.update.mock.calls[0]!;
    expect(payload.roles).toEqual(['AUDITOR']);
    expect(payload.email).toBe('auditora@prisma.local');
    expect(payload).not.toHaveProperty('password');
    wrapper.unmount();
  });

  it('un administrador puede dar y quitar «Auditor» y cambiar correo y contraseña', async () => {
    auth.isAdmin = true;
    await openEdit(row('auditora', ['AUDITOR']));

    expect(roleCheckbox('AUDITOR').disabled).toBe(false);
    expect(emailInput().disabled).toBe(false);
    expect(passwordInput().disabled).toBe(false);
    expect(inBody('[data-testid="auditor-role-hint"]')).toBeNull();
    expect(inBody('[data-testid="auditor-email-hint"]')).toBeNull();
  });

  const toggle = () => inBody<HTMLButtonElement>('[data-testid="toggle-user"]')!;
  const remove = () => inBody<HTMLButtonElement>('[data-testid="delete-user"]')!;
  const enabledCheckbox = () => inBody<HTMLInputElement>('[data-testid="enabled-checkbox"]')!;
  const STATUS_REASON =
    'Solo un administrador de la plataforma puede habilitar, deshabilitar o eliminar a un auditor';

  it.each([true, false])(
    'un responsable no puede habilitar, deshabilitar ni eliminar a un auditor (habilitado: %s)',
    async (enabled) => {
      const wrapper = await openEdit(row('auditora', ['AUDITOR'], { enabled }));

      expect(toggle().disabled).toBe(true);
      expect(toggle().title).toBe(STATUS_REASON);
      expect(remove().disabled).toBe(true);
      expect(remove().title).toBe(STATUS_REASON);
      expect(enabledCheckbox().disabled).toBe(true);
      expect(inBody('[data-testid="auditor-enabled-hint"]')?.textContent).toContain(STATUS_REASON);
      wrapper.unmount();
    },
  );

  it('a un usuario sin rol de auditor sí lo puede deshabilitar y eliminar', async () => {
    const wrapper = await openEdit(row('visor', ['VIEWER']));

    expect(toggle().disabled).toBe(false);
    expect(remove().disabled).toBe(false);
    expect(enabledCheckbox().disabled).toBe(false);
    expect(inBody('[data-testid="auditor-enabled-hint"]')).toBeNull();
    wrapper.unmount();
  });

  it('un administrador puede deshabilitar y eliminar a un auditor', async () => {
    auth.isAdmin = true;
    const wrapper = await openEdit(row('auditora', ['AUDITOR']));

    expect(toggle().disabled).toBe(false);
    expect(remove().disabled).toBe(false);
    expect(enabledCheckbox().disabled).toBe(false);
    wrapper.unmount();
  });
});
