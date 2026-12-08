import type { NotAnalyzableCause } from '@/types';

// Lo que se dice de una evidencia que el antivirus no puede revisar entera, según el motivo.
const NOT_ANALYZABLE_TEXTS: Record<
  NotAnalyzableCause,
  { why: string; example: string; blocked: string; fix: string }
> = {
  LIMITS: {
    why: 'supera sus límites',
    example:
      ' (por ejemplo, un comprimido que se expande demasiado, con demasiados archivos o muy anidado)',
    blocked: 'supera los límites del antivirus',
    fix: 'suba un archivo más chico o dividido en partes',
  },
  ENCRYPTED: {
    why: 'tiene contenido cifrado o protegido',
    example: ' (por ejemplo, un PDF o un documento de Office con contraseña, solo o en un ZIP)',
    blocked: 'tiene contenido cifrado o protegido',
    fix: 'suba una copia sin contraseña ni protección',
  },
  UNREADABLE: {
    why: 'tiene un comprimido que no puede abrir',
    example: ' (con un método de compresión no admitido, como LZMA, en formato ZIP64 o dañado)',
    blocked: 'tiene un comprimido que el antivirus no puede abrir',
    fix: 'vuelva a comprimir los archivos en un ZIP común (método Deflate, sin ZIP64) y súbalos',
  },
};

export function notAnalyzableText(cause?: NotAnalyzableCause | null) {
  const text = NOT_ANALYZABLE_TEXTS[cause ?? 'LIMITS'];
  return { ...text, why: text.why + text.example, short: text.why };
}
