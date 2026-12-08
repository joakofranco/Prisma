/**
 * Intérprete mínimo de Markdown para el texto de los términos. No genera HTML: devuelve una
 * estructura que el componente dibuja con nodos de Vue, así que nada del archivo puede inyectar
 * etiquetas ni scripts. Admite títulos, párrafos (una línea terminada en «\» o en dos espacios
 * corta el renglón), listas, tablas, separadores, negrita, cursiva, código y enlaces http, https,
 * mailto o internos. Lo que no reconoce se muestra como texto.
 */

export type Inline =
  | { type: 'text'; text: string }
  | { type: 'code'; text: string }
  | { type: 'break' }
  | { type: 'strong'; children: Inline[] }
  | { type: 'em'; children: Inline[] }
  | { type: 'link'; href: string; children: Inline[] };

export type Block =
  | { type: 'heading'; level: number; content: Inline[] }
  | { type: 'paragraph'; content: Inline[] }
  | { type: 'list'; ordered: boolean; items: Inline[][] }
  | { type: 'table'; header: Inline[][]; rows: Inline[][][] }
  | { type: 'rule' };

const HEADING = /^(#{1,6})\s+(.*)$/;
const RULE = /^\s*([-*_])(\s*\1){2,}\s*$/;
const BULLET = /^\s*[-*+]\s+(.*)$/;
const NUMBERED = /^\s*\d{1,9}[.)]\s+(.*)$/;
const TABLE_ROW = /^\s*\|.*\|\s*$/;
const TABLE_SEPARATOR = /^\s*\|(\s*:?-+:?\s*\|)+\s*$/;
const HARD_BREAK = /(\\| {2,})$/;

const INLINE =
  /`([^`]+)`|\[([^\]]+)\]\(([^()\s]+)\)|\*\*(.+?)\*\*|(?<!\*)\*(?!\s)([^*]+?)(?<!\s)\*(?!\*)/;

/** Solo destinos que no ejecutan nada. */
export function isSafeHref(href: string): boolean {
  return /^(https?:\/\/|mailto:)/i.test(href) || /^\/(?![/\\])/.test(href);
}

export function parseInline(text: string): Inline[] {
  const out: Inline[] = [];
  let rest = text;
  while (rest) {
    const match = INLINE.exec(rest);
    if (!match) break;
    const [whole, code, label, href, strong, em] = match;
    if (match.index > 0) out.push({ type: 'text', text: rest.slice(0, match.index) });
    if (code !== undefined) {
      out.push({ type: 'code', text: code });
    } else if (label !== undefined) {
      if (isSafeHref(href)) out.push({ type: 'link', href, children: parseInline(label) });
      else out.push({ type: 'text', text: whole });
    } else if (strong !== undefined) {
      out.push({ type: 'strong', children: parseInline(strong) });
    } else {
      out.push({ type: 'em', children: parseInline(em) });
    }
    rest = rest.slice(match.index + whole.length);
  }
  if (rest) out.push({ type: 'text', text: rest });
  return out;
}

function cells(line: string): Inline[][] {
  return line
    .trim()
    .slice(1, -1)
    .split('|')
    .map((cell) => parseInline(cell.trim()));
}

function startsBlock(line: string): boolean {
  return [HEADING, RULE, BULLET, NUMBERED, TABLE_ROW].some((pattern) => pattern.test(line));
}

function paragraph(lines: string[]): Inline[] {
  const out: Inline[] = [];
  let pending = '';
  lines.forEach((line, index) => {
    const last = index === lines.length - 1;
    const breaks = !last && HARD_BREAK.test(line);
    pending += (breaks ? line.replace(HARD_BREAK, '') : line.trimEnd()).trimStart();
    if (breaks) {
      out.push(...parseInline(pending), { type: 'break' });
      pending = '';
    } else if (!last) {
      pending += ' ';
    }
  });
  out.push(...parseInline(pending));
  return out;
}

export function parseMarkdown(source: string): Block[] {
  const lines = source.replace(/\r\n?/g, '\n').split('\n');
  const blocks: Block[] = [];
  let i = 0;
  while (i < lines.length) {
    const line = lines[i];
    const heading = HEADING.exec(line);
    if (!line.trim()) {
      i++;
    } else if (heading) {
      blocks.push({
        type: 'heading',
        level: heading[1].length,
        content: parseInline(heading[2].trim()),
      });
      i++;
    } else if (RULE.test(line)) {
      blocks.push({ type: 'rule' });
      i++;
    } else if (TABLE_ROW.test(line) && TABLE_SEPARATOR.test(lines[i + 1] ?? '')) {
      const header = cells(line);
      const rows: Inline[][][] = [];
      for (i += 2; i < lines.length && TABLE_ROW.test(lines[i]); i++) rows.push(cells(lines[i]));
      blocks.push({ type: 'table', header, rows });
    } else if (BULLET.test(line) || NUMBERED.test(line)) {
      const ordered = !BULLET.test(line);
      const pattern = ordered ? NUMBERED : BULLET;
      const items: string[] = [];
      while (i < lines.length) {
        const item = pattern.exec(lines[i]);
        if (item) items.push(item[1].trim());
        // Renglón sangrado: continúa el punto anterior.
        else if (/^\s+\S/.test(lines[i]) && !startsBlock(lines[i]))
          items[items.length - 1] += ` ${lines[i].trim()}`;
        else break;
        i++;
      }
      blocks.push({ type: 'list', ordered, items: items.map(parseInline) });
    } else {
      const text = [line];
      for (i++; i < lines.length && lines[i].trim() && !startsBlock(lines[i]); i++)
        text.push(lines[i]);
      blocks.push({ type: 'paragraph', content: paragraph(text) });
    }
  }
  return blocks;
}
