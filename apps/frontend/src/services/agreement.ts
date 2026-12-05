import axios from 'axios';
import apiClient from './api';

export interface AgreementDocument {
  version: string;
  status: string;
  preliminary: boolean;
  /** Markdown. */
  content: string;
}

export interface AgreementStatus {
  version: string;
  status: string;
  accepted: boolean;
  acceptedAt: string | null;
}

/** Código con el que la API rechaza todo mientras falte aceptar la versión vigente. */
export const AGREEMENT_REQUIRED = 'AGREEMENT_REQUIRED';

export const agreementService = {
  document: () => apiClient.get<AgreementDocument>('/agreement'),
  status: () => apiClient.get<AgreementStatus>('/agreement/status'),
  accept: (version: string) =>
    apiClient.post<AgreementStatus>('/agreement/acceptance', { version }),
};

/** Avisa cuando la API rechaza una petición por falta de aceptación (p. ej. versión nueva). */
export function onAgreementRequired(handler: () => void): void {
  apiClient.interceptors.response.use(
    (response) => response,
    (error: unknown) => {
      if (
        axios.isAxiosError(error) &&
        error.response?.status === 403 &&
        (error.response.data as { code?: string } | undefined)?.code === AGREEMENT_REQUIRED
      ) {
        handler();
      }
      return Promise.reject(error);
    },
  );
}
