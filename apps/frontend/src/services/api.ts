import axios from 'axios';
import type { AxiosInstance, AxiosError } from 'axios';
import { API_BASE_URL } from '@/utils/constants';
import { formDataBytes, uploadTimeoutMs } from '@/utils/uploadTimeout';
import { useAuthStore } from '@/stores/auth';
import { notifySessionLost } from '@/services/auth';

const apiClient: AxiosInstance = axios.create({
  baseURL: API_BASE_URL,
  timeout: 30000,
  headers: { 'Content-Type': 'application/json' },
});

apiClient.interceptors.request.use(async (config) => {
  const authStore = useAuthStore();
  // Todo envío de archivos tiene su propio plazo; el resto conserva los 30 s de arriba.
  const isUpload = config.data instanceof FormData;
  if (isUpload) {
    config.timeout = uploadTimeoutMs(formDataBytes(config.data));
  }
  if (authStore.isAuthenticated) {
    // Cubre un equipo suspendido o una pestaña en segundo plano, donde los timers no corrieron.
    // Si la renovación falla no se hace nada acá: la API responde 401 y se resuelve abajo.
    // En una subida se renueva siempre: NGINX entrega la petición recién cuando recibió el archivo
    // entero, y para entonces el token del encabezado tiene que seguir vigente.
    await authStore.refreshToken(isUpload ? -1 : 30);
  }
  const token = authStore.getAccessToken();
  if (token) {
    config.headers.Authorization = `Bearer ${token}`;
  }
  return config;
});

apiClient.interceptors.response.use(
  (response) => response,
  async (error: AxiosError) => {
    const authStore = useAuthStore();
    const originalRequest = error.config as
      (typeof error.config & { _retried?: boolean }) | undefined;
    const isSessionEvent = originalRequest?.url?.includes('/account/session-event') ?? false;
    if (
      error.response?.status === 401 &&
      authStore.isAuthenticated &&
      originalRequest &&
      !originalRequest._retried &&
      !isSessionEvent
    ) {
      originalRequest._retried = true;
      // Renovación forzada: la API rechazó el token aunque keycloak-js lo dé por válido.
      // refreshToken() nunca lanza, y con -1 devuelve false solo si no se pudo renovar.
      const renewed = await authStore.refreshToken(-1);
      if (!renewed) {
        // Se avisa antes, para contar el motivo al volver a ingresar.
        notifySessionLost();
        // Varias peticiones pueden llegar acá a la vez: logout() actúa una sola vez.
        await authStore.logout();
        return Promise.reject(error);
      }
      // El interceptor de petición adjunta el token nuevo. Si vuelve a dar 401, `_retried` hace
      // que se devuelva como error, sin cerrar la sesión.
      return apiClient(originalRequest);
    }
    return Promise.reject(error);
  },
);

export default apiClient;
