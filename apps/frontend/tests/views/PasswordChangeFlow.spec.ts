import { describe, it, expect, vi, beforeEach } from 'vitest';
import { mount, flushPromises } from '@vue/test-utils';
import { setActivePinia, createPinia } from 'pinia';

const accountService = vi.hoisted(() => ({
  changePassword: vi.fn(),
  updateProfile: vi.fn(),
}));
const authStore = vi.hoisted(() => ({
  user: { id: 'u', email: 'a@prisma.local', firstName: 'Ana', lastName: 'P' },
  roles: ['VIEWER'],
  logout: vi.fn(),
  login: vi.fn(),
  patchProfile: vi.fn(),
}));

vi.mock('@/services/resources', () => ({ accountService }));
vi.mock('@/stores/auth', () => ({ useAuthStore: () => authStore }));

import AccountView from '@/views/account/AccountView.vue';

async function submitPasswordChange(current: string, next: string, confirm: string) {
  const wrapper = mount(AccountView);
  await flushPromises();
  const inputs = wrapper.findAll('input[type="password"]');
  await inputs[0].setValue(current);
  await inputs[1].setValue(next);
  await inputs[2].setValue(confirm);
  await wrapper.find('form[class*="space-y-4"]').trigger('submit');
  await flushPromises();
  return wrapper;
}

describe('cambio de contraseña → login con las credenciales nuevas (PRI-363)', () => {
  beforeEach(() => {
    setActivePinia(createPinia());
    vi.clearAllMocks();
    accountService.changePassword.mockResolvedValue({});
    authStore.logout.mockResolvedValue(undefined);
  });

  it('al cambiar la contraseña cierra la sesión (Keycloak vuelve al login)', async () => {
    await submitPasswordChange('Vieja123!', 'Nueva-Clave-1234', 'Nueva-Clave-1234');

    expect(accountService.changePassword).toHaveBeenCalledWith({
      currentPassword: 'Vieja123!',
      newPassword: 'Nueva-Clave-1234',
    });
    expect(authStore.logout).toHaveBeenCalledTimes(1);
  });

  it('si el cambio falla, no cierra la sesión', async () => {
    accountService.changePassword.mockRejectedValue(
      new Error('La contraseña actual no es correcta'),
    );

    await submitPasswordChange('Mala', 'Nueva-Clave-1234', 'Nueva-Clave-1234');

    expect(authStore.logout).not.toHaveBeenCalled();
  });

  it('una contraseña fuera de la política no llega al backend y se explica en el campo', async () => {
    const wrapper = await submitPasswordChange('Vieja123!', 'Corta-123', 'Corta-123');

    expect(wrapper.text()).toContain('al menos 12 caracteres');
    expect(accountService.changePassword).not.toHaveBeenCalled();
  });

  it('si la validación falla (no coinciden), no llama al backend ni cierra la sesión', async () => {
    await submitPasswordChange('Vieja123!', 'Nueva-Clave-1234', 'Otra12345!');

    expect(accountService.changePassword).not.toHaveBeenCalled();
    expect(authStore.logout).not.toHaveBeenCalled();
  });
});
