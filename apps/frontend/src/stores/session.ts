// Cierre de sesión por inactividad (RF-AUTH-06), renovación fallida y duración máxima de la sesión.
import { defineStore } from 'pinia';
import { computed, ref } from 'vue';
import { useAuthStore } from '@/stores/auth';
import { getSessionClaims, setSessionListeners } from '@/services/auth';
import type { SessionClaims } from '@/services/auth';
import { sessionSettingsService } from '@/services/resources';
import { flushPendingSaves, setForcedExit } from '@/utils/pendingSaves';
import {
  DEFAULT_SESSION_SETTINGS,
  MAX_SESSION_FLUSH_MS,
  MAX_SESSION_WARNING_MS,
  createSessionEndEstimator,
  validateSessionSettings,
} from '@/utils/sessionPolicy';
import {
  clearSessionNotice,
  purgeSessionRecords,
  readSessionNotice,
  readSessionRecord,
  sessionRecordKey,
  writeSessionNotice,
  writeSessionRecord,
} from '@/utils/sessionState';
import type { SessionSettings } from '@/types';

export type SessionPhase = 'off' | 'active' | 'warning' | 'closing';

export const TICK_MS = 1000;
/** La actividad se comparte con las otras pestañas como mucho una vez por este tiempo. */
const SHARE_EVERY_MS = 1000;
/** Espera máxima del vaciado del autoguardado antes de cerrar. */
export const FLUSH_TIMEOUT_MS = 10_000;
/** Cuánto espera una pestaña a que cierre la que se hizo cargo, antes de recargarse. */
export const FOLLOWER_RELOAD_MS = 20_000;
const SETTINGS_RETRY_MS = 60_000;

// Sin `scroll`: también lo dispara la página sola (contenido que se actualiza) y la sesión no
// vencería nunca. El desplazamiento de la persona llega por rueda, tacto, puntero o teclado.
const ACTIVITY_EVENTS = [
  'pointerdown',
  'pointermove',
  'keydown',
  'input',
  'wheel',
  'touchstart',
] as const;

export const useSessionStore = defineStore('session', () => {
  const settings = ref<SessionSettings>({ ...DEFAULT_SESSION_SETTINGS });
  const phase = ref<SessionPhase>('off');
  /** Tiempo que falta para el cierre por inactividad. */
  const remainingMs = ref(0);
  const waitingConnection = ref(false);
  const renewalFailed = ref(false);
  /** Fin estimado de la sesión por duración máxima (reloj del navegador, epoch ms). */
  const maxEndsAt = ref<number | null>(null);
  const maxRemainingMs = ref<number | null>(null);
  const nearMaxSession = computed(
    () => maxRemainingMs.value !== null && maxRemainingMs.value <= MAX_SESSION_WARNING_MS,
  );

  const tabId = `${Date.now()}-${Math.random().toString(36).slice(2)}`;
  let sid: string | null = null;
  let lastActivity = 0;
  let lastShared = 0;
  let timer: ReturnType<typeof setInterval> | undefined;
  let followerTimer: ReturnType<typeof setTimeout> | undefined;
  let settingsRetryAt: number | null = null;
  let estimateEnd = createSessionEndEstimator();
  let flushedBeforeMax = false;
  // Cambia con cada start/stop: lo que quedó esperando de una vuelta anterior no sigue.
  let run = 0;
  let starting = false;

  const idleMs = () => settings.value.idleTimeoutMinutes * 60_000;
  const warningMs = () => settings.value.warningSeconds * 1000;

  function claims(): SessionClaims | null {
    try {
      return getSessionClaims();
    } catch {
      return null;
    }
  }

  function share() {
    lastShared = Date.now();
    if (sid) writeSessionRecord(sid, { at: lastActivity });
  }

  function useSettings(value: SessionSettings) {
    const valid = Object.keys(validateSessionSettings(value)).length === 0;
    settings.value = valid ? { ...value } : { ...DEFAULT_SESSION_SETTINGS };
  }

  async function loadSettings() {
    settingsRetryAt = null;
    try {
      const { data } = await sessionSettingsService.get();
      useSettings(data);
    } catch (err) {
      // Mientras tanto rigen los valores que haya (al arrancar, los iniciales).
      console.error('Error loading session settings:', err);
      settingsRetryAt = Date.now() + SETTINGS_RETRY_MS;
    }
  }

  /** El administrador cambió la configuración: en su pestaña vale enseguida. */
  function applySettings(value: SessionSettings) {
    useSettings(value);
    tick();
  }

  // ---- Inactividad ----

  function tick() {
    if (phase.value !== 'active' && phase.value !== 'warning') return;
    const now = Date.now();
    const shared = sid ? readSessionRecord(sid) : null;
    if (shared?.closed === 'idle' && shared.by !== tabId) {
      void close();
      return;
    }
    if (shared && shared.at > lastActivity) lastActivity = shared.at;
    if (settingsRetryAt !== null && now >= settingsRetryAt) void loadSettings();
    const left = lastActivity + idleMs() - now;
    remainingMs.value = Math.max(0, left);
    if (left <= 0) {
      void close();
      return;
    }
    if (left > warningMs()) {
      phase.value = 'active';
    } else if (phase.value !== 'warning') {
      phase.value = 'warning';
      // Se guarda ya, sin esperar al cierre.
      void flushPendingSaves();
    }
    checkMaxSession(now);
  }

  function onActivity() {
    if (phase.value !== 'active') return;
    // Al volver de una suspensión el primer movimiento no tiene que revivir una sesión vencida.
    if (lastActivity + idleMs() - Date.now() <= warningMs()) {
      tick();
      if ((phase.value as SessionPhase) !== 'active') return;
    }
    lastActivity = Date.now();
    remainingMs.value = idleMs();
    if (lastActivity - lastShared >= SHARE_EVERY_MS) {
      if (sid && readSessionRecord(sid)?.closed) return;
      share();
    }
  }

  /** «Seguir conectado»: es la única forma de salir del aviso final. */
  async function stayConnected() {
    if (phase.value !== 'warning') return;
    tick();
    if ((phase.value as SessionPhase) === 'closing') return;
    lastActivity = Date.now();
    remainingMs.value = idleMs();
    share();
    phase.value = 'active';
    if (!(await useAuthStore().refreshToken(-1))) renewalFailed.value = true;
  }

  function flushWithTimeout(): Promise<boolean> {
    return new Promise((resolve) => {
      const limit = setTimeout(() => resolve(false), FLUSH_TIMEOUT_MS);
      void flushPendingSaves().then((ok) => {
        clearTimeout(limit);
        resolve(ok);
      });
    });
  }

  /** Una sola pestaña registra el cierre y cierra en Keycloak. */
  async function claimClose(takeOver: boolean): Promise<boolean> {
    if (!sid) return true;
    const id = sid;
    const claim = () => {
      const record = readSessionRecord(id);
      if (!takeOver && record?.closed === 'idle' && record.by !== tabId) return false;
      writeSessionRecord(id, { at: record?.at ?? lastActivity, closed: 'idle', by: tabId });
      return true;
    };
    if (!navigator.locks) return claim();
    return navigator.locks.request(sessionRecordKey(id), claim);
  }

  function whenOnline(): Promise<void> {
    return new Promise((resolve) =>
      window.addEventListener('online', () => resolve(), { once: true }),
    );
  }

  async function close({ takeOver = false } = {}) {
    if (phase.value === 'closing') return;
    phase.value = 'closing';
    const current = run;
    remainingMs.value = 0;
    detach();
    setForcedExit(true);
    writeSessionNotice({ reason: 'idle', idleMinutes: settings.value.idleTimeoutMinutes });

    await flushWithTimeout();
    // Sin conexión no se puede registrar el cierre ni salir de Keycloak: la pantalla queda tapada
    // hasta que vuelva.
    while (navigator.onLine === false) {
      waitingConnection.value = true;
      await whenOnline();
      if (current !== run) return;
      waitingConnection.value = false;
      await flushWithTimeout();
    }
    if (current !== run) return;

    if (!(await claimClose(takeOver))) {
      followerTimer = setTimeout(() => window.location.reload(), FOLLOWER_RELOAD_MS);
      return;
    }
    try {
      await useAuthStore().logout('SESSION_TIMEOUT');
    } catch (err) {
      console.error('Error closing idle session:', err);
      window.location.reload();
    }
  }

  // ---- Duración máxima ----

  function checkMaxSession(now: number) {
    const c = claims();
    const end = c ? estimateEnd(c.authTime, c.refresh) : null;
    maxEndsAt.value = c && end ? (end + c.timeSkew) * 1000 : null;
    maxRemainingMs.value = maxEndsAt.value === null ? null : Math.max(0, maxEndsAt.value - now);
    if (maxRemainingMs.value === null || maxRemainingMs.value > MAX_SESSION_FLUSH_MS) {
      flushedBeforeMax = false;
    } else if (!flushedBeforeMax) {
      flushedBeforeMax = true;
      void flushPendingSaves();
    }
  }

  /** «Volver a ingresar»: antes de llegar al límite, en el momento que elija la persona. */
  async function signInAgain() {
    const saved = await flushWithTimeout();
    if (
      !saved &&
      !window.confirm(
        'Hay cambios que el servidor todavía no confirmó. Quedan guardados en este navegador.' +
          ' ¿Volver a ingresar de todos modos?',
      )
    ) {
      return;
    }
    setForcedExit(true);
    await useAuthStore().logout();
  }

  // ---- Lo que avisa Keycloak ----

  function onRenewed() {
    renewalFailed.value = false;
  }

  function onRenewalFailed() {
    renewalFailed.value = true;
  }

  function onLost() {
    setForcedExit(true);
    useAuthStore().forgetLogin();
    if (phase.value === 'closing') return;
    const record = sid ? readSessionRecord(sid) : null;
    // La cerraron a propósito desde otra pestaña: no hay nada que explicar.
    if (record?.closed === 'logout') return;
    const idle =
      record?.closed === 'idle' ||
      (lastActivity > 0 && Math.max(lastActivity, record?.at ?? 0) + idleMs() <= Date.now());
    const max = maxEndsAt.value !== null && maxEndsAt.value - Date.now() <= MAX_SESSION_FLUSH_MS;
    writeSessionNotice(
      idle
        ? { reason: 'idle', idleMinutes: settings.value.idleTimeoutMinutes }
        : { reason: max ? 'max' : 'renewal' },
    );
  }

  function onLogout() {
    // Con un aviso pendiente el cierre no lo pidió la persona.
    if (readSessionNotice() || !sid) return;
    writeSessionRecord(sid, { at: lastActivity, closed: 'logout' });
  }

  function onStorage(event: StorageEvent) {
    if (!sid || event.key !== sessionRecordKey(sid)) return;
    if (readSessionRecord(sid)?.closed === 'logout') void flushPendingSaves();
    else tick();
  }

  // ---- Arranque ----

  function attach() {
    for (const name of ACTIVITY_EVENTS) {
      window.addEventListener(name, onActivity, { capture: true, passive: true });
    }
    window.addEventListener('storage', onStorage);
    // Al volver a la pestaña se revisa enseguida, sin esperar al intervalo.
    document.addEventListener('visibilitychange', tick);
    timer = setInterval(tick, TICK_MS);
  }

  function detach() {
    for (const name of ACTIVITY_EVENTS) {
      window.removeEventListener(name, onActivity, { capture: true });
    }
    window.removeEventListener('storage', onStorage);
    document.removeEventListener('visibilitychange', tick);
    clearInterval(timer);
    timer = undefined;
  }

  async function start() {
    if (starting || phase.value !== 'off') return;
    starting = true;
    const current = ++run;
    setForcedExit(false);
    sid = claims()?.sid ?? null;
    setSessionListeners({
      renewed: onRenewed,
      renewalFailed: onRenewalFailed,
      lost: onLost,
      logout: onLogout,
    });
    await loadSettings();
    starting = false;
    if (current !== run) return;

    purgeSessionRecords(sid);
    const record = sid ? readSessionRecord(sid) : null;
    const now = Date.now();
    phase.value = 'active';
    // Keycloak puede restaurar en silencio una sesión que ya había vencido por inactividad (pestaña
    // cerrada, cierre que no llegó a completarse).
    if (record && (record.closed === 'idle' || now - record.at >= idleMs())) {
      lastActivity = record.at;
      await close({ takeOver: true });
      return;
    }
    lastActivity = now;
    share();
    attach();
    tick();
  }

  function stop() {
    run++;
    starting = false;
    detach();
    clearTimeout(followerTimer);
    setSessionListeners({});
    setForcedExit(false);
    phase.value = 'off';
    waitingConnection.value = false;
    renewalFailed.value = false;
    maxEndsAt.value = null;
    maxRemainingMs.value = null;
    lastActivity = 0;
    lastShared = 0;
    flushedBeforeMax = false;
    estimateEnd = createSessionEndEstimator();
    settings.value = { ...DEFAULT_SESSION_SETTINGS };
  }

  /** El aviso del cierre anterior se muestra una sola vez. */
  function takeNotice() {
    const notice = readSessionNotice();
    clearSessionNotice();
    return notice;
  }

  return {
    settings,
    phase,
    remainingMs,
    waitingConnection,
    renewalFailed,
    maxEndsAt,
    maxRemainingMs,
    nearMaxSession,
    start,
    stop,
    stayConnected,
    signInAgain,
    applySettings,
    takeNotice,
  };
});
