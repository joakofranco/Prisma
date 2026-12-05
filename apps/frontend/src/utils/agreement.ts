/** Página pública con los términos de uso y la política de privacidad (RNF-PRV-02). */
export const AGREEMENT_PATH = '/terminos';

export const AGREEMENT_LINK_LABEL = 'Términos de uso y privacidad';

/** La página del texto se lee sin sesión: la aplicación arranca ahí sin pedir el ingreso. */
export function isAgreementPath(pathname: string): boolean {
  return pathname.replace(/\/+$/, '') === AGREEMENT_PATH;
}
