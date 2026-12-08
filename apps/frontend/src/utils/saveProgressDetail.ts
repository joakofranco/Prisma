// Detalle de una entrada de bitácora SAVE_PROGRESS (lo arma EvaluationSaveService en el backend).

export interface SaveProgressDetail {
  origin: string;
  lines: string[];
}

interface Payload {
  origin?: string;
  controls?: {
    code?: string;
    from: boolean | null;
    to: boolean;
    observationsChanged?: boolean;
    automatic?: boolean;
    changedBy?: string[];
  }[];
  subcategoryComments?: { name?: string; change: string; changedBy?: string[] }[];
}

const ORIGINS: Record<string, string> = {
  MANUAL: 'Guardado manual',
  STATUS_CHANGE: 'Cambios pendientes registrados al cambiar el estado',
  DELETE: 'Cambios pendientes registrados al eliminar la evaluación',
};

const COMMENT_CHANGES: Record<string, string> = {
  ADDED: 'agregado',
  UPDATED: 'modificado',
  REMOVED: 'eliminado',
};

function answer(value: boolean | null): string {
  return value === null ? 'sin respuesta' : value ? 'Cumple' : 'No cumple';
}

const others = (changedBy?: string[]) => (changedBy ? ' (incluye cambios de otro usuario)' : '');

export function saveProgressDetail(payload?: string | null): SaveProgressDetail | null {
  let data: Payload | null;
  try {
    data = JSON.parse(payload || 'null');
  } catch {
    return null;
  }
  if (!data) return null;
  const controls = (data.controls ?? []).map((c) => {
    const parts: string[] = [];
    if (c.from !== c.to) {
      parts.push(`${answer(c.from)} → ${answer(c.to)}${c.automatic ? ' (automático)' : ''}`);
    }
    if (c.observationsChanged) parts.push('observación modificada');
    return `Control ${c.code ?? ''}: ${parts.join('; ')}${others(c.changedBy)}`;
  });
  const comments = (data.subcategoryComments ?? []).map(
    (c) =>
      `Comentario de «${c.name ?? ''}»: ${COMMENT_CHANGES[c.change] ?? c.change}${others(c.changedBy)}`,
  );
  return {
    origin: ORIGINS[data.origin ?? ''] ?? '',
    lines: [...controls, ...comments],
  };
}
