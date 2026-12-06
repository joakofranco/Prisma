import { describe, it, expect } from 'vitest';
import { functionRadarItems, isRequired, targetText } from '@/utils/maturityTarget';
import type { MaturityResult } from '@/types';

const result = (fn: string, current: number, target: number | null) =>
  ({
    functionId: fn,
    functionName: fn.toUpperCase(),
    currentLevel: current,
    targetLevel: target,
  }) as unknown as MaturityResult;

describe('maturityTarget', () => {
  it('distingue un objetivo 0 de «No exigido»', () => {
    expect(targetText(result('gv', 0, 0))).toBe('Objetivo: 0');
    expect(targetText(result('gv', 0, null))).toBe('No exigido');
    expect(isRequired(result('gv', 0, 0))).toBe(true);
    expect(isRequired(result('gv', 0, null))).toBe(false);
  });

  it('el radar promedia actual y objetivo sobre las mismas subcategorías', () => {
    const items = functionRadarItems([result('id', 2, 2), result('id', 0, null)]);

    expect(items).toEqual([{ name: 'ID', current: 1, target: 1 }]);
  });

  it('una función sin nada exigido lo indica en la etiqueta', () => {
    expect(functionRadarItems([result('de', 0, null)])).toEqual([
      { name: 'DE (No exigido)', current: 0, target: 0 },
    ]);
  });
});
