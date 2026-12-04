// Registro de lo que puede tener cambios sin enviar, para vaciarlo antes de una acción que corta la
// sesión. Cada función intenta guardar y devuelve true si no quedó nada sin confirmar.
type PendingSave = () => Promise<boolean>;

const pending = new Set<PendingSave>();

/** Devuelve la función que anula el registro. */
export function registerPendingSave(save: PendingSave): () => void {
  pending.add(save);
  return () => pending.delete(save);
}

export async function flushPendingSaves(): Promise<boolean> {
  const results = await Promise.all([...pending].map((save) => save().catch(() => false)));
  return results.every(Boolean);
}

// La sesión se está cerrando sin que la persona lo pida (inactividad, token que no se renueva): el
// navegador no tiene que preguntar si quiere salir. Lo sin confirmar queda en el respaldo local.
let forcedExit = false;

export function setForcedExit(value: boolean): void {
  forcedExit = value;
}

export function isForcedExit(): boolean {
  return forcedExit;
}
