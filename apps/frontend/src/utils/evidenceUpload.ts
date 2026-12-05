// Validación previa y errores de la carga de evidencias, comunes a «Evidencias» y al cuestionario.
import { getErrorMessage } from '@/utils/helpers';
import { isAllowedExtension, tooLargeMessage, unsupportedFormatMessage } from './evidenceFormats';

/**
 * Por qué el archivo elegido no se puede enviar, o '' si se puede. Sin reglas cargadas (lista vacía,
 * tamaño 0) no se restringe: decide el servidor. La extensión se mira antes que el tamaño: un .exe de
 * cualquier peso tiene que decir que el tipo no está permitido (PRI-355), no que es muy grande.
 */
export function evidenceFileProblem(
  file: File | undefined,
  allowedExtensions: string[],
  maxSizeBytes: number,
): string {
  if (!file) return '';
  if (allowedExtensions.length > 0 && !isAllowedExtension(file.name, allowedExtensions)) {
    return unsupportedFormatMessage(allowedExtensions);
  }
  if (maxSizeBytes > 0 && file.size > maxSizeBytes) {
    return tooLargeMessage(maxSizeBytes);
  }
  return '';
}

interface UploadErrorBody {
  code?: string;
  message?: string;
  details?: Record<string, string[]>;
}

function errorResponse(err: unknown) {
  return (err as { response?: { status?: number; data?: UploadErrorBody } })?.response;
}

export interface MalwareRejection {
  message: string;
  signature: string;
}

/** El rechazo del antivirus, si el error de la carga es ese. */
export function malwareRejection(err: unknown): MalwareRejection | null {
  const response = errorResponse(err);
  if (response?.status !== 422 || response.data?.code !== 'MALWARE_DETECTED') return null;
  return {
    message: response.data.message ?? 'El archivo fue rechazado: se detectó contenido malicioso.',
    signature: response.data.details?.signature?.[0] ?? '',
  };
}

/** Para cuando no hubo respuesta (ver isUnconfirmedUpload): evita que se suba dos veces. */
export function unconfirmedUploadMessage(fileName: string): string {
  return `No se pudo confirmar la subida de «${fileName}»: la conexión se cortó o el servidor tardó demasiado. Puede que el archivo se haya guardado igual: espere unos minutos, actualice la página y vuelva a subirlo solo si no aparece en la lista.`;
}

// Un 413 que corta Nginx (por encima de su límite) llega sin el JSON del backend: sin esto el
// usuario vería «Error al subir la evidencia» sin saber que el problema es el tamaño.
export function uploadErrorMessage(err: unknown, maxSizeBytes: number): string {
  const response = errorResponse(err);
  if (response?.status === 413 && !response.data?.message && maxSizeBytes > 0) {
    return tooLargeMessage(maxSizeBytes);
  }
  return getErrorMessage(err, 'Error al subir la evidencia');
}
