import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router';
import { useAuthStore } from '@/stores/auth';
import { AGREEMENT_PATH } from '@/utils/agreement';
import type { UserRole } from '@/types';

const routes: RouteRecordRaw[] = [
  {
    path: '/',
    redirect: '/dashboard',
  },
  {
    path: '/login',
    redirect: '/dashboard',
  },
  {
    path: '/dashboard',
    name: 'Dashboard',
    component: () => import('@/views/dashboard/DashboardView.vue'),
    meta: { requiresAuth: true, title: 'Panel' },
  },
  {
    path: '/organizations',
    name: 'Organizations',
    component: () => import('@/views/organizations/OrganizationsView.vue'),
    meta: {
      requiresAuth: true,
      title: 'Organizaciones',
      roles: ['PRISMA_ADMIN', 'ORG_RESPONSIBLE'],
    },
  },
  {
    path: '/organizations/:id',
    name: 'OrganizationDetail',
    component: () => import('@/views/organizations/OrganizationDetailView.vue'),
    meta: { requiresAuth: true, title: 'Detalle Organización' },
  },
  {
    path: '/users',
    name: 'Users',
    component: () => import('@/views/users/UsersView.vue'),
    meta: { requiresAuth: true, title: 'Usuarios', roles: ['PRISMA_ADMIN', 'ORG_RESPONSIBLE'] },
  },
  {
    path: '/evaluations',
    name: 'Evaluations',
    component: () => import('@/views/evaluations/EvaluationsView.vue'),
    meta: { requiresAuth: true, title: 'Evaluaciones' },
  },
  {
    path: '/evaluations/new',
    name: 'NewEvaluation',
    component: () => import('@/views/evaluations/NewEvaluationView.vue'),
    meta: {
      requiresAuth: true,
      title: 'Nueva Evaluación',
      roles: ['PRISMA_ADMIN', 'ORG_RESPONSIBLE', 'INTERNAL_EVALUATOR'],
    },
  },
  {
    // RF-VIZ-06 (PRI-320): actores del RF (Responsable y Auditor) más el Administrador.
    path: '/evaluations/compare',
    name: 'EvaluationCompare',
    component: () => import('@/views/evaluations/EvaluationCompareView.vue'),
    meta: {
      requiresAuth: true,
      title: 'Comparar evaluaciones',
      roles: ['PRISMA_ADMIN', 'ORG_RESPONSIBLE', 'AUDITOR'],
    },
  },
  {
    path: '/evaluations/:id',
    name: 'EvaluationDetail',
    component: () => import('@/views/evaluations/EvaluationDetailView.vue'),
    meta: { requiresAuth: true, title: 'Detalle Evaluación' },
  },
  {
    path: '/evaluations/:id/overview',
    name: 'EvaluationOverview',
    component: () => import('@/views/evaluations/EvaluationOverviewView.vue'),
    meta: { requiresAuth: true, title: 'Estructura de la Evaluación' },
  },
  {
    path: '/evaluations/:id/respond',
    name: 'EvaluationRespond',
    component: () => import('@/views/evaluations/EvaluationRespondView.vue'),
    meta: {
      requiresAuth: true,
      title: 'Responder Evaluación',
      // El Responsable de Organización entra con las respuestas en solo lectura.
      roles: ['PRISMA_ADMIN', 'INTERNAL_EVALUATOR', 'ORG_RESPONSIBLE'],
    },
  },
  {
    path: '/catalog',
    name: 'Catalog',
    component: () => import('@/views/catalog/CatalogView.vue'),
    meta: { requiresAuth: true, title: 'Catálogos' },
  },
  {
    path: '/community-profiles',
    name: 'CommunityProfiles',
    component: () => import('@/views/profiles/CommunityProfilesView.vue'),
    meta: { requiresAuth: true, title: 'Perfiles Comunitarios', roles: ['PRISMA_ADMIN'] },
  },
  {
    path: '/evidence/:evaluationId',
    name: 'Evidence',
    component: () => import('@/views/evidence/EvidenceView.vue'),
    meta: { requiresAuth: true, title: 'Evidencias' },
  },
  {
    path: '/audit/:evaluationId',
    name: 'Audit',
    component: () => import('@/views/audit/AuditView.vue'),
    meta: { requiresAuth: true, title: 'Auditoría', roles: ['PRISMA_ADMIN', 'AUDITOR'] },
  },
  {
    path: '/activity',
    name: 'ActivityLog',
    component: () => import('@/views/activity/ActivityLogView.vue'),
    meta: {
      requiresAuth: true,
      title: 'Actividad del Sistema',
      roles: ['PRISMA_ADMIN', 'ORG_RESPONSIBLE'],
    },
  },
  {
    path: '/reports',
    name: 'Reports',
    component: () => import('@/views/reports/ReportsView.vue'),
    meta: {
      requiresAuth: true,
      title: 'Reportes',
      roles: ['PRISMA_ADMIN', 'ORG_RESPONSIBLE'],
    },
  },
  {
    path: '/improvement/:evaluationId',
    name: 'ImprovementPlan',
    component: () => import('@/views/improvement/ImprovementView.vue'),
    meta: { requiresAuth: true, title: 'Plan de Mejora' },
  },
  {
    path: '/services',
    name: 'Services',
    component: () => import('@/views/services/ServicesView.vue'),
    meta: { requiresAuth: true, title: 'Servicios', roles: ['PRISMA_ADMIN'] },
  },
  {
    path: '/settings',
    name: 'Settings',
    component: () => import('@/views/settings/SettingsView.vue'),
    meta: { requiresAuth: true, title: 'Configuración', roles: ['PRISMA_ADMIN'] },
  },
  {
    path: '/account',
    name: 'Account',
    component: () => import('@/views/account/AccountView.vue'),
    meta: { requiresAuth: true, title: 'Mi Cuenta' },
  },
  {
    // RNF-PRV-02: términos de uso y política de privacidad, legibles sin sesión.
    path: AGREEMENT_PATH,
    name: 'Agreement',
    component: () => import('@/views/agreement/AgreementView.vue'),
    meta: { requiresAuth: false, public: true, layout: 'blank', title: 'Términos y privacidad' },
  },
  {
    path: '/:pathMatch(.*)*',
    name: 'NotFound',
    component: () => import('@/views/errors/NotFoundView.vue'),
    meta: { layout: 'blank' },
  },
];

const router = createRouter({
  history: createWebHistory(),
  routes,
  scrollBehavior() {
    return { top: 0 };
  },
});

router.beforeEach(async (to, _from, next) => {
  // Las páginas públicas no inician Keycloak (ver main.ts).
  if (to.meta.public) {
    next();
    return;
  }

  const authStore = useAuthStore();

  if (!authStore.keycloakReady) {
    await authStore.init();
  }

  if (to.meta.requiresAuth !== false && !authStore.isAuthenticated) {
    await authStore.login();
    next(false);
    return;
  }

  const requiredRoles = to.meta.roles as UserRole[] | undefined;
  if (requiredRoles && requiredRoles.length > 0) {
    const hasAccess = authStore.hasAnyRole(...requiredRoles);
    if (!hasAccess) {
      next({ name: 'Dashboard' });
      return;
    }
  }

  next();
});

export default router;
