// Objetivo según el perfil de la evaluación. La regla la resuelve el backend (MaturityTargets):
// acá solo se muestra. targetLevel null = el perfil no exige la subcategoría.
import type { MaturityResult } from '@/types';

export const NOT_REQUIRED = 'No exigido';

export function isRequired(result: Pick<MaturityResult, 'targetLevel'>): boolean {
  return result.targetLevel !== null;
}

/** «Objetivo: 2» o «No exigido». */
export function targetText(result: Pick<MaturityResult, 'targetLevel'>): string {
  return result.targetLevel === null ? NOT_REQUIRED : `Objetivo: ${result.targetLevel}`;
}

export interface FunctionRadarItem {
  name: string;
  current: number;
  target: number;
}

/**
 * Un punto del radar por función. Los dos promedios usan la misma base (todas las subcategorías de
 * la función; una no exigida suma 0 al objetivo), igual que el reporte ejecutivo: cumplir
 * exactamente el perfil iguala ambos valores. Una función sin nada exigido lo dice en la etiqueta.
 */
export function functionRadarItems(results: MaturityResult[]): FunctionRadarItem[] {
  const byFunction = new Map<string, MaturityResult[]>();
  for (const r of results) {
    const group = byFunction.get(r.functionId) ?? [];
    group.push(r);
    byFunction.set(r.functionId, group);
  }
  const avg = (nums: number[]) =>
    Math.round((nums.reduce((a, b) => a + b, 0) / nums.length) * 10) / 10;
  return [...byFunction.values()].map((group) => {
    const name = group[0]!.functionName;
    return {
      name: group.some(isRequired) ? name : `${name} (${NOT_REQUIRED})`,
      current: avg(group.map((r) => r.currentLevel)),
      target: avg(group.map((r) => r.targetLevel ?? 0)),
    };
  });
}
