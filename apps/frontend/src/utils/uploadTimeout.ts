// Espera de las subidas de archivos. El plazo de axios (XHR) cubre la petición entera, incluida la
// transferencia, así que depende del peso. Orden que tiene que cumplirse: antivirus (CLAMAV_TIMEOUT,
// 60 s) < proxy_read_timeout de NGINX (130 s, corre desde que recibió el archivo) <
// UPLOAD_SERVER_WAIT_MS. Ver docs/arquitectura/Arquitectura.md, «Tiempos de una subida».

/** Margen para que el servidor conteste (o el proxy corte) una vez recibido el archivo. */
export const UPLOAD_SERVER_WAIT_MS = 150_000;

/** Subida más lenta que se contempla: 1 Mbit/s. Con ella, 100 MB tardan unos 14 minutos. */
export const UPLOAD_MIN_BYTES_PER_SECOND = 125_000;

export function uploadTimeoutMs(bytes: number): number {
  return UPLOAD_SERVER_WAIT_MS + Math.ceil((bytes / UPLOAD_MIN_BYTES_PER_SECOND) * 1000);
}

/** Peso de los archivos de un formulario; los campos de texto no cuentan. */
export function formDataBytes(form: FormData): number {
  let bytes = 0;
  form.forEach((value) => {
    if (value instanceof Blob) bytes += value.size;
  });
  return bytes;
}

// ERR_NETWORK incluye la conexión cortada después de enviar el archivo.
const NO_ANSWER_CODES = ['ECONNABORTED', 'ETIMEDOUT', 'ERR_NETWORK'];
// El proxy se rindió o perdió al servidor: backend-core puede haber seguido y guardado.
const PROXY_STATUSES = [502, 504, 524];

/** No hubo una respuesta de la aplicación: no se sabe si lo enviado se llegó a procesar. */
export function isUnconfirmedUpload(err: unknown): boolean {
  const error = err as { code?: string; response?: { status?: number } } | null | undefined;
  if (error?.response) return PROXY_STATUSES.includes(error.response.status ?? 0);
  return NO_ANSWER_CODES.includes(error?.code ?? '');
}
