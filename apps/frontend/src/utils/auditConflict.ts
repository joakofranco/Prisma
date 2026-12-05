/**
 * Conflicto de interés: quien es responsable de una organización y además auditor no la audita. Lo
 * decide el backend (`Evaluation.auditConflict`); acá está solo la explicación que ve la persona.
 */
export const AUDIT_CONFLICT_REASON =
  'No podés auditar esta evaluación porque sos responsable de la organización (conflicto de ' +
  'interés).';

/** Por qué no se puede asignar la combinación (mismo criterio que UserService). */
export const ROLE_COMBINATION_REASON =
  'Un usuario no puede ser a la vez responsable de organización y auditor: quien responde por una ' +
  'organización no puede auditarla (conflicto de interés).';

export function combinesResponsibleAndAuditor(roles: readonly string[]): boolean {
  return roles.includes('ORG_RESPONSIBLE') && roles.includes('AUDITOR');
}
