import { describe, expect, it, vi } from 'vitest';
import { createPinia, setActivePinia } from 'pinia';

const auth = vi.hoisted(() => ({
  keycloakReady: false,
  isAuthenticated: false,
  init: vi.fn(),
  login: vi.fn(),
  hasAnyRole: vi.fn(() => true),
}));
vi.mock('@/stores/auth', () => ({ useAuthStore: () => auth }));
vi.mock('@/views/agreement/AgreementView.vue', () => ({
  default: { template: '<div />' },
}));

import router from '@/router';

describe('ruta pública de los términos', () => {
  it('se abre sin iniciar Keycloak ni pedir el ingreso', async () => {
    setActivePinia(createPinia());
    window.scrollTo = vi.fn();

    await router.push('/terminos');

    expect(router.currentRoute.value.name).toBe('Agreement');
    expect(auth.init).not.toHaveBeenCalled();
    expect(auth.login).not.toHaveBeenCalled();
  });
});
