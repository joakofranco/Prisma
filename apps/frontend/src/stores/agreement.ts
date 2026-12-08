// Aceptación de los términos de uso y la política de privacidad (RNF-PRV-03). El control está en
// la API; acá solo se decide qué pantalla mostrar.
import { defineStore } from 'pinia';
import { ref } from 'vue';
import axios from 'axios';
import { agreementService, onAgreementRequired } from '@/services/agreement';
import type { AgreementDocument } from '@/services/agreement';

export type AgreementState = 'unknown' | 'checking' | 'pending' | 'accepted' | 'error';

export const useAgreementStore = defineStore('agreement', () => {
  const state = ref<AgreementState>('unknown');
  const document = ref<AgreementDocument | null>(null);
  const accepting = ref(false);
  const acceptError = ref<string | null>(null);
  /**
   * Ya hubo aceptación en esta carga de la página: si después se publica otra versión, las vistas
   * abiertas se ocultan pero no se destruyen, para no perder lo que se estaba escribiendo.
   */
  const wasAccepted = ref(false);

  function setAccepted() {
    wasAccepted.value = true;
    acceptError.value = null;
    state.value = 'accepted';
  }

  async function loadDocument() {
    const { data } = await agreementService.document();
    document.value = data;
  }

  async function check() {
    if (state.value === 'checking') return;
    state.value = 'checking';
    try {
      const { data } = await agreementService.status();
      if (data.accepted) {
        setAccepted();
        return;
      }
      await loadDocument();
      state.value = 'pending';
    } catch (err) {
      console.error('Error checking the agreement:', err);
      state.value = 'error';
    }
  }

  /** Acepta la versión que está en pantalla. */
  async function accept() {
    if (!document.value || accepting.value) return;
    accepting.value = true;
    acceptError.value = null;
    try {
      await agreementService.accept(document.value.version);
      setAccepted();
    } catch (err) {
      const response = axios.isAxiosError(err) ? err.response : undefined;
      acceptError.value =
        (response?.data as { message?: string } | undefined)?.message ??
        'No se pudo registrar la aceptación. Probá de nuevo.';
      // El texto cambió mientras se leía: se muestra el vigente.
      if (response?.status === 409) await loadDocument().catch(() => undefined);
    } finally {
      accepting.value = false;
    }
  }

  onAgreementRequired(() => {
    if (state.value === 'accepted') void check();
  });

  return { state, document, accepting, acceptError, wasAccepted, check, accept };
});
