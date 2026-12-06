import { createApp } from 'vue';
import { createPinia } from 'pinia';
import App from './App.vue';
import router from './router';
import { useAuthStore } from './stores/auth';
import { useThemeStore } from './stores/theme';
import './assets/styles/main.css';
import './plugins/chartjs';
import { initLogRocket } from './plugins/logrocket';
import { isAgreementPath } from './utils/agreement';
import { purgeExpiredDrafts } from './utils/evaluationDraft';

initLogRocket();

// Los respaldos de evaluación vencidos no quedan en el navegador, sea de quien sea.
purgeExpiredDrafts();

const app = createApp(App);
const pinia = createPinia();

app.use(pinia);

// Antes de montar: aplica la clase "dark" a <html> (o no) desde el arranque, para no pintar
// primero en claro y recién corregir a oscuro una vez montado el primer componente que lee el
// store (flash de tema incorrecto).
useThemeStore().init();

// El router debe instalarse (y disparar su navegación inicial) recién
// después de que Keycloak haya terminado de inicializarse. Si se instala
// antes, el guard de navegación corre con `isAuthenticated=false` por
// defecto y redirige a Keycloak, lo que reescribe la URL vía History API y
// destruye el fragmento `#state=...&code=...` que Keycloak necesita para
// completar el login al volver del redirect.
function mountApp() {
  app.use(router);
  app.mount('#app');
}

// La página de los términos se lee sin sesión (RNF-PRV-02): ahí no se inicia Keycloak, que
// mandaría al ingreso.
if (isAgreementPath(window.location.pathname)) {
  mountApp();
} else {
  useAuthStore().init().finally(mountApp);
}
