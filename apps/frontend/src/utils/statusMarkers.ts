// RF-VIZ-07 (PRI-321): cambios de estado que se marcan sobre el gráfico de avance. Cada uno lleva un
// número, que se explica en la lista de referencias de abajo; sobre el gráfico solo va el número.

import { periodIndexOf } from '@/utils/maturityTrend';
import type { EvaluationProgress, ProgressPeriod } from '@/types';

/** Color de la marca en tema claro (con texto blanco) y en tema oscuro (con texto oscuro). */
export interface MarkColor {
  light: string;
  dark: string;
}

export interface StatusMark {
  /** Número de referencia, correlativo en orden cronológico. */
  number: number;
  /** Período del gráfico en el que cae. */
  index: number;
  label: string;
  occurredAt: string;
  color: MarkColor;
}

const MARKS: Record<string, { label: string; color: MarkColor }> = {
  READY_FOR_AUDIT: { label: 'Enviada a auditoría', color: { light: '#7c3aed', dark: '#a78bfa' } },
  IN_AUDIT: { label: 'En auditoría', color: { light: '#6d28d9', dark: '#c4b5fd' } },
  RETURNED: { label: 'Devuelta con observaciones', color: { light: '#c2410c', dark: '#fb923c' } },
  IN_PROGRESS: { label: 'Reanudada', color: { light: '#0f766e', dark: '#2dd4bf' } },
  APPROVED: { label: 'Aprobada', color: { light: '#15803d', dark: '#4ade80' } },
};

const MIXED: MarkColor = { light: '#334155', dark: '#e2e8f0' };

/** El color común de las marcas, o uno neutro si son de distinto tipo. */
export function sharedColor(marks: StatusMark[]): MarkColor {
  const first = marks[0]?.color;
  return first && marks.every((m) => m.color.light === first.light) ? first : MIXED;
}

/**
 * Marcas numeradas en orden cronológico. El primer «En curso» es el inicio y no se marca; uno
 * posterior es una reanudación después de una devolución. Las que caen fuera del gráfico se omiten.
 */
export function statusMarks(
  events: EvaluationProgress['statusEvents'],
  periods: ProgressPeriod[],
): StatusMark[] {
  const ordered = [...events].sort(
    (a, b) => new Date(a.occurredAt).getTime() - new Date(b.occurredAt).getTime(),
  );
  const out: StatusMark[] = [];
  ordered.forEach((e, position) => {
    if (e.status === 'IN_PROGRESS' && position === 0) return;
    const mark = MARKS[e.status];
    const index = periodIndexOf(periods, e.occurredAt);
    if (mark && index >= 0) {
      out.push({ number: out.length + 1, index, occurredAt: e.occurredAt, ...mark });
    }
  });
  return out;
}

/** Rótulo numerado sobre el gráfico: de una marca («2») o de varias muy cercanas («1–3»). */
export interface MarkBadge {
  text: string;
  left: number;
  width: number;
  marks: StatusMark[];
}

const BADGE_MIN_WIDTH = 18;
const BADGE_PADDING = 10;
const BADGE_GAP = 2;

/**
 * Ubica los rótulos sin que se pisen: las marcas de un mismo período comparten uno, y los que se
 * superpondrían (períodos muy juntos, pantallas angostas) se unen en un rango. Ninguno se sale de
 * los límites horizontales. Las marcas llegan numeradas y en orden, así que cada rango es corrido.
 */
export function layoutBadges(
  marks: StatusMark[],
  xOf: (periodIndex: number) => number,
  measure: (text: string) => number,
  bounds: { left: number; right: number },
): MarkBadge[] {
  const place = (group: StatusMark[]): MarkBadge => {
    const first = group[0]!;
    const last = group[group.length - 1]!;
    const text = group.length === 1 ? `${first.number}` : `${first.number}–${last.number}`;
    const width = Math.max(BADGE_MIN_WIDTH, measure(text) + BADGE_PADDING);
    const center = (xOf(first.index) + xOf(last.index)) / 2;
    const left = Math.max(bounds.left, Math.min(center - width / 2, bounds.right - width));
    return { text, left, width, marks: group };
  };

  const periods = new Map<number, StatusMark[]>();
  for (const m of marks) periods.set(m.index, [...(periods.get(m.index) ?? []), m]);

  const badges: MarkBadge[] = [];
  for (const group of periods.values()) {
    let badge = place(group);
    let previous = badges[badges.length - 1];
    while (previous && badge.left < previous.left + previous.width + BADGE_GAP) {
      badges.pop();
      badge = place([...previous.marks, ...badge.marks]);
      previous = badges[badges.length - 1];
    }
    badges.push(badge);
  }
  return badges;
}
