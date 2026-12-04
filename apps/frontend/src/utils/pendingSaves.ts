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
