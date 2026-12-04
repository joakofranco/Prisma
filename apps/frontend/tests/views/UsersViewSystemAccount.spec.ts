import { describe, it, expect, vi, beforeEach } from 'vitest';
import { mount, flushPromises } from '@vue/test-utils';
import { setActivePinia, createPinia } from 'pinia';

const usersService = vi.hoisted(() => ({
  getAll: vi.fn(),
  create: vi.fn(),
  update: vi.fn(),
  delete: vi.fn(),
}));
const organizationsService = vi.hoisted(() => ({ getAll: vi.fn() }));
const notification = vi.hoisted(() => ({ success: vi.fn(), error: vi.fn(), warning: vi.fn() }));

vi.mock('@/services/resources', () => ({ usersService, organizationsService }));
vi.mock('@/composables/useUtils', async (orig) => ({
  ...(await orig<typeof import('@/composables/useUtils')>()),
  useNotification: () => notification,
}));
vi.mock('@/stores/auth', () => ({
  useAuthStore: () => ({
    isAdmin: true,
    // El `sub` de Keycloak no coincide con el id de ninguna ficha.
    user: { id: 'sub-de-keycloak' },
    hasAnyRole: () => true,
  }),
}));
vi.mock('vue-router', () => ({
  useRoute: () => ({ query: {} }),
  useRouter: () => ({ replace: vi.fn(), push: vi.fn() }),
}));

import UsersView from '@/views/users/UsersView.vue';

const row = (id: string, extra: Record<string, unknown> = {}) => ({
  id,
  firstName: 'Ana',
  lastName: 'Pérez',
  email: `${id}@prisma.local`,
  roles: ['PRISMA_ADMIN'],
  organizationIds: [],
  organizationNames: [],
  enabled: true,
  canLogin: true,
  systemAccount: false,
  ownAccount: false,
  ...extra,
});

const seed = (extra: Record<string, unknown> = {}) =>
  row('semilla', { email: 'admin@prisma.local', systemAccount: true, ...extra });

async function mountView(users: ReturnType<typeof row>[]) {
  usersService.getAll.mockResolvedValue({ data: { data: users, total: users.length } });
  const wrapper = mount(UsersView, {
    attachTo: document.body,
    global: { stubs: { RouterLink: true } },
  });
  await flushPromises();
  return wrapper;
}

type View = Awaited<ReturnType<typeof mountView>>;

const actions = (wrapper: View, index: number) => {
  const tr = wrapper.findAll('tbody tr')[index]!;
  return {
    edit: tr.find('[data-testid="edit-user"]').exists(),
    toggle: tr.find('[data-testid="toggle-user"]').exists(),
    remove: tr.find('[data-testid="delete-user"]').exists(),
  };
};

const inBody = <T extends Element = HTMLElement>(selector: string) =>
  document.body.querySelector<T>(selector);
const roleCheckbox = (value: string) => inBody<HTMLInputElement>(`input[value="${value}"]`)!;

async function openEdit(user: ReturnType<typeof row>) {
  const wrapper = await mountView([user]);
  await wrapper.find('[data-testid="edit-user"]').trigger('click');
  await flushPromises();
  return wrapper;
}

describe('UsersView: cuenta semilla y cuenta propia', () => {
  beforeEach(() => {
    setActivePinia(createPinia());
    vi.clearAllMocks();
    document.body.innerHTML = '';
    organizationsService.getAll.mockResolvedValue({ data: { data: [], total: 0 } });
  });

  it('otro administrador no puede editar, deshabilitar ni eliminar la cuenta semilla', async () => {
    const wrapper = await mountView([seed(), row('otra')]);

    expect(actions(wrapper, 0)).toEqual({ edit: false, toggle: false, remove: false });
    expect(actions(wrapper, 1)).toEqual({ edit: true, toggle: true, remove: true });
  });

  it('en la fila propia solo se ofrece editar', async () => {
    const wrapper = await mountView([row('mia', { ownAccount: true })]);

    expect(actions(wrapper, 0)).toEqual({ edit: true, toggle: false, remove: false });
  });

  it('la cuenta semilla puede editarse a sí misma, pero no deshabilitarse ni eliminarse', async () => {
    const wrapper = await mountView([seed({ ownAccount: true })]);

    expect(actions(wrapper, 0)).toEqual({ edit: true, toggle: false, remove: false });
  });

  it('al editarse, la cuenta semilla ve correo y rol de administrador bloqueados y por qué', async () => {
    await openEdit(seed({ ownAccount: true }));

    expect(inBody<HTMLInputElement>('input[type="email"]')!.disabled).toBe(true);
    expect(roleCheckbox('PRISMA_ADMIN').disabled).toBe(true);
    expect(roleCheckbox('PRISMA_ADMIN').checked).toBe(true);
    expect(inBody('[data-testid="system-email-hint"]')?.textContent).toContain(
      'su correo no se puede cambiar',
    );
    expect(inBody('[data-testid="system-role-hint"]')?.textContent).toContain(
      'no se le puede quitar el rol de administrador',
    );
  });

  it('en una cuenta común el correo y el rol de administrador se pueden cambiar', async () => {
    await openEdit(row('otra'));

    expect(inBody<HTMLInputElement>('input[type="email"]')!.disabled).toBe(false);
    expect(roleCheckbox('PRISMA_ADMIN').disabled).toBe(false);
    expect(inBody('[data-testid="system-email-hint"]')).toBeNull();
    expect(inBody('[data-testid="system-role-hint"]')).toBeNull();
  });

  it('al editar la cuenta propia no se puede destildar «Usuario habilitado»', async () => {
    await openEdit(row('mia', { ownAccount: true }));

    const enabled = Array.from(document.body.querySelectorAll('label')).find((l) =>
      l.textContent?.includes('Usuario habilitado'),
    )!;
    expect(enabled.querySelector('input')!.disabled).toBe(true);
  });
});
