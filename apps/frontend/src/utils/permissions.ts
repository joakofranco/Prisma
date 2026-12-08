import type { UserRole } from '@/types';

/**
 * Roles que crean evaluaciones y le cambian el perfil a una sin comenzar: los mismos del
 * @PreAuthorize de POST /api/evaluations y PATCH /api/evaluations/{id}/profile. El backend limita
 * además a las organizaciones a las que accede cada usuario.
 */
export const EVALUATION_CREATOR_ROLES: UserRole[] = [
  'PRISMA_ADMIN',
  'ORG_RESPONSIBLE',
  'INTERNAL_EVALUATOR',
];
