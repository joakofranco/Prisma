// Lo que la sesión guarda en el navegador: la última actividad, compartida entre las pestañas
// (localStorage), y el motivo del cierre, para contarlo al volver a ingresar (sessionStorage).

export interface SessionRecord {
  /** Última actividad en cualquier pestaña (epoch ms). */
  at: number;
  /** Alguien cerró esta sesión: por inactividad o con «Cerrar sesión». */
  closed?: 'idle' | 'logout';
  /** Pestaña que se hizo cargo del cierre por inactividad. */
  by?: string;
}

const PREFIX = 'prisma:session-activity:';
/** Mayor que la duración máxima de una sesión: lo más viejo ya no es de ninguna sesión viva. */
const RECORD_TTL_MS = 24 * 60 * 60 * 1000;

export const sessionRecordKey = (sid: string) => `${PREFIX}${sid}`;

export function readSessionRecord(sid: string): SessionRecord | null {
  try {
    const parsed = JSON.parse(window.localStorage.getItem(sessionRecordKey(sid)) ?? 'null');
    return typeof parsed?.at === 'number' ? (parsed as SessionRecord) : null;
  } catch {
    return null;
  }
}

export function writeSessionRecord(sid: string, record: SessionRecord): void {
  try {
    window.localStorage.setItem(sessionRecordKey(sid), JSON.stringify(record));
  } catch {
    // Sin almacenamiento cada pestaña lleva su propia cuenta.
  }
}

export function purgeSessionRecords(currentSid: string | null): void {
  try {
    const storage = window.localStorage;
    const keys = Array.from({ length: storage.length }, (_, i) => storage.key(i));
    for (const key of keys) {
      if (!key?.startsWith(PREFIX) || key === sessionRecordKey(currentSid ?? '')) continue;
      const record = readSessionRecord(key.slice(PREFIX.length));
      if (!record || Date.now() - record.at > RECORD_TTL_MS) storage.removeItem(key);
    }
  } catch {
    // Sin acceso al almacenamiento no hay nada que limpiar.
  }
}

export type SessionEndReason = 'idle' | 'max' | 'renewal';

export interface SessionNotice {
  reason: SessionEndReason;
  /** Minutos de inactividad vigentes cuando se cerró. */
  idleMinutes?: number;
}

const NOTICE_KEY = 'prisma:session-notice';

export function readSessionNotice(): SessionNotice | null {
  try {
    const parsed = JSON.parse(window.sessionStorage.getItem(NOTICE_KEY) ?? 'null');
    return parsed?.reason ? (parsed as SessionNotice) : null;
  } catch {
    return null;
  }
}

export function writeSessionNotice(notice: SessionNotice): void {
  try {
    window.sessionStorage.setItem(NOTICE_KEY, JSON.stringify(notice));
  } catch {
    // Sin almacenamiento no hay aviso al volver.
  }
}

export function clearSessionNotice(): void {
  try {
    window.sessionStorage.removeItem(NOTICE_KEY);
  } catch {
    // Nada que borrar.
  }
}
