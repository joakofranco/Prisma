const UPPER = 'ABCDEFGHJKLMNPQRSTUVWXYZ'; // sin I ni O: se confunden con 1 y 0 al leerlas
const LOWER = 'abcdefghijkmnopqrstuvwxyz'; // sin l
const DIGITS = '23456789'; // sin 0 ni 1
const SYMBOLS = '!@#$%^&*()-_=+?';
const ALL = UPPER + LOWER + DIGITS + SYMBOLS;

// Política de contraseñas (RF-AUTH-02). La hace cumplir el realm de Keycloak (passwordPolicy en
// infra/keycloak/realm-prisma.json); backend-core (PasswordPolicy.java) y estas funciones repiten
// lo que se puede revisar antes de enviar. El historial (no repetir las últimas 5) solo lo conoce
// Keycloak. Se aplica únicamente a contraseñas nuevas.
export const PASSWORD_MIN_LENGTH = 12;

export const PASSWORD_REQUIREMENTS_MESSAGE =
  'La contraseña debe tener al menos 12 caracteres e incluir una mayúscula, una minúscula, un número y un símbolo';
export const PASSWORD_SAME_AS_EMAIL_MESSAGE = 'La contraseña no puede ser igual al email';
/** Texto de ayuda para los formularios donde se fija una contraseña. */
export const PASSWORD_HINT =
  'Mínimo 12 caracteres, con mayúscula, minúscula, número y símbolo. No puede ser igual al email ni repetir las últimas 5.';

// Las mismas clases que cuenta Keycloak: las letras con tilde y la ñ valen como mayúscula o
// minúscula, y es símbolo todo lo que no sea letra ni dígito.
const REQUIRED_CLASSES = [/\p{Lu}/u, /\p{Ll}/u, /\p{Nd}/u, /[^\p{L}\p{Nd}]/u];

export function meetsPasswordRequirements(password: string): boolean {
  return password.length >= PASSWORD_MIN_LENGTH && REQUIRED_CLASSES.every((c) => c.test(password));
}

/** El primer motivo por el que una contraseña nueva no sirve, o '' si pasa. */
export function passwordError(password: string, email?: string): string {
  if (!meetsPasswordRequirements(password)) return PASSWORD_REQUIREMENTS_MESSAGE;
  const mail = email?.trim().toLowerCase();
  if (mail && password.toLowerCase() === mail) return PASSWORD_SAME_AS_EMAIL_MESSAGE;
  return '';
}

/** Largo por defecto de las contraseñas generadas. */
export const GENERATED_PASSWORD_LENGTH = 16;

/** Entero uniforme en [0, max) con crypto.getRandomValues, descartando valores que sesgarían el
 * resultado (rejection sampling). */
function randomInt(max: number): number {
  const limit = Math.floor(0x100000000 / max) * max;
  const buf = new Uint32Array(1);
  do {
    crypto.getRandomValues(buf);
  } while (buf[0] >= limit);
  return buf[0] % max;
}

function pick(chars: string): string {
  return chars[randomInt(chars.length)];
}

/**
 * Genera una contraseña aleatoria con una fuente criptográficamente segura. Incluye siempre al
 * menos una mayúscula, una minúscula, un número y un símbolo, para cumplir la política de
 * complejidad desde el inicio.
 */
export function generatePassword(length = GENERATED_PASSWORD_LENGTH): string {
  if (length < PASSWORD_MIN_LENGTH) {
    throw new Error(`La contraseña generada debe tener al menos ${PASSWORD_MIN_LENGTH} caracteres`);
  }
  const chars = [pick(UPPER), pick(LOWER), pick(DIGITS), pick(SYMBOLS)];
  while (chars.length < length) chars.push(pick(ALL));
  // Fisher-Yates: que las posiciones de las cuatro clases obligatorias no sean predecibles.
  for (let i = chars.length - 1; i > 0; i--) {
    const j = randomInt(i + 1);
    [chars[i], chars[j]] = [chars[j], chars[i]];
  }
  return chars.join('');
}
