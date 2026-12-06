# 🔧 CI/CD y componentes de infraestructura

Este documento explica **cada workflow de CI/CD** y **cada contenedor del despliegue** para que el equipo entienda qué hace cada pieza.

---

## Parte 1 — Pipelines CI/CD

Todos los workflows están en `.github/workflows/`.

### 1. `ci.yml` — Integración continua principal

**Trigger:** push a `main`, `dev` y a las ramas `dev/**`, `feature/**`, `bugfix/**`, `hotfix/**` y `release/**`; PR contra `main` o `dev`.

**Componentes:**
| Job | Qué hace | Cuándo se ejecuta |
|---|---|---|
| **`changes`** | Usa `dorny/paths-filter` para detectar qué apps cambiaron y ejecutar sólo los jobs necesarios. Ahorra ~70% del tiempo en PRs pequeños. | Siempre |
| **`frontend`** | ESLint + vue-tsc (type-check) + Vitest (unit + coverage) + build Vite | Si cambió `apps/frontend/**` o es un PR |
| **`backend-core`** | Spotless (format) + Checkstyle + Compile + JUnit unit + Failsafe integration (con Testcontainers para Postgres real) + JaCoCo report | Si cambió `apps/backend-core/**` o es un PR |
| **`backend-ai`** | Ruff (lint) + Black (format) + mypy (types) + pytest + coverage | Si cambió `apps/backend-ai/**` o es un PR |
| **`version-sync`** | `scripts/version.sh check`: la versión de `pom.xml`, `package.json`, `version.py` y `sonar-project.properties` tiene que ser la misma. | Siempre |
| **`infra-validation`** | `docker compose config` + hadolint (Dockerfiles) + yamllint | Si cambió `infra/**` |
| **`ci-summary`** | Gate final. Falla el CI si alguno de los jobs anteriores falló. | Siempre |

**Cobertura y test reports:** Se suben como artifacts (`coverage-frontend`, `coverage-backend-core`, etc.) y se re-usan en SonarQube.

### 2. `security.yml` — Escaneo de seguridad

**Trigger:** push y PR a `dev`/`main`, semanal (domingo 03:00 UTC), manual.

| Job | Herramienta | Qué detecta |
|---|---|---|
| **`gitleaks`** | Gitleaks | Secretos, API keys, tokens filtrados en el histórico de git |
| **`trivy-fs`** | Trivy FS | Vulnerabilidades en dependencias del código fuente |
| **`trivy-images`** | Trivy Image | CVEs en las imágenes Docker construidas |
| **`owasp-dc`** | OWASP Dependency-Check | Vulnerabilidades conocidas en dependencias Java |
| **`snyk`** | Snyk (opcional) | Vuln en npm + pip + maven + IaC |
| **`codeql`** | GitHub CodeQL | SAST profundo (Java, Python, JS) |

**Resultado:** todos los findings se suben en formato SARIF al tab **Security → Code scanning** del repo.

### 3. `sonarqube.yml` — Calidad de código

**Trigger:** push y PR a `dev`/`main`.

Descarga los artifacts de cobertura del `ci.yml` y ejecuta `sonar-scanner`. **El Quality Gate es bloqueante:** si SonarQube dice `Failed`, el PR no puede mergearse.

Requiere secrets: `SONAR_TOKEN`, `SONAR_HOST_URL`.

### 4. `build-and-push.yml` — Publicación de imágenes

**Trigger:** push a `dev`/`main` y tags `v*`.

Usa **Docker Buildx multi-arch** (amd64 + arm64), publica en **GHCR** (`ghcr.io/<org>/prisma-*`), firma las imágenes con **cosign** y genera **SBOM** con Syft.

Tags automáticos:
- `push dev` → `dev`, `dev-<sha>`
- `push main` → `main`, `main-<sha>`, `latest`
- `tag v1.2.3` → `v1.2.3`, `1.2`, `1`, `latest`

### 5. `deploy.yml` — Despliegues

**Trigger:**
- merge a `dev` → deploy automático a `dev` (SSH + docker compose)
- tag `v*-rc*` → deploy a `staging` (SSH + docker compose)
- tag `v*` → deploy a `prod` (SSH + docker compose)
- `workflow_dispatch` → manual, con selección de entorno y tag

Usa **GitHub Environments** para forzar aprobaciones (2 reviewers obligatorios para `prod`).

### 6. `pr-checks.yml` — Validación de PRs

- Título del PR sigue Conventional Commits.
- Tamaño del PR (label XS/S/M/L/XL).
- Labels obligatorios (tipo).
- Rama al día con base.
- Descripción no vacía.
- **ESLint**: código Frontend sin errores de lint (`--max-warnings 0`).
- **Prettier**: formato e indentación correctos (`prettier --check`).

---

## Parte 2 — Componentes del despliegue (docker-compose)

Cada servicio en `docker-compose.yml` tiene un rol claro. Los perfiles (`--profile`) permiten encender sólo lo necesario.

### Perfil `app` — Aplicación core

| Servicio | Imagen | Rol |
|---|---|---|
| **`postgres`** | `postgres:17-alpine` | Base de datos relacional. Persiste catálogo MCU, evaluaciones, evidencias metadata, audit logs. Init SQL en `scripts/db/init.sql`. |
| **`redis`** | `redis:7-alpine` | Caché de sesiones, refresh tokens, rate limiting. Passworded, AOF activo. |
| **`backend-core`** | Build local Spring Boot | API principal. Endpoints REST, motor de cálculo de madurez, workflow de auditoría, RBAC. Actuator expuesto en `/actuator`. |
| **`backend-ai`** | Build local FastAPI | Servicio de IA que consulta a Ollama y hace RAG sobre la documentación MCU. |
| **`ollama`** | `ollama/ollama:0.40.6` | Motor de LLM local (Llama 3 8B por defecto). Corre inferencia sin salir a internet — cumple con requisito de privacidad. |
| **`clamav`** | `clamav/clamav:1.4` | Antivirus. `backend-core` le envía cada evidencia antes de guardarla (RNF-09). Corre con `AlertExceedsMax` y `AlertEncrypted`: lo que supera sus límites o tiene contenido cifrado queda en cuarentena. Se actualiza junto con `backend-core` (ver RUNBOOK). |
| **`frontend`** | Build local Nginx+Vue | SPA con dashboards, cuestionario, visor de evidencias. |

### Perfil `security` — IAM y almacenamiento

| Servicio | Imagen | Rol |
|---|---|---|
| **`keycloak`** | `quay.io/keycloak/keycloak:26.7` | Identity Provider. SSO, OAuth2, políticas de contraseña. Política de OTP/TOTP configurada a nivel de realm. La MFA obligatoria para `PRISMA_ADMIN` y `ORG_RESPONSIBLE` está funcional y validada, pero **no viene en el realm importado**: se activa en cada ambiente con `make mfa-enable` (`scripts/keycloak/enable-mfa.sh`, ver [`SECURITY.md`](../SECURITY.md)). Realm `prisma` importado automáticamente desde `infra/keycloak/realm-prisma.json`. |
| **`keycloak-db`** | `postgres:17-alpine` | BD dedicada de Keycloak (separada de la de la app). |
| **`rustfs`** | `rustfs/rustfs:1.0.3` | Storage S3-compatible para evidencias. El bucket lo crea `backend-core` en la primera subida (no hay job de init). |

### Perfil `observability` — Monitoreo

| Servicio | Imagen | Rol |
|---|---|---|
| **`prometheus`** | `prom/prometheus:v3.15.0` | Scrape de métricas de todos los servicios. Retención 30 días. Reglas de alerta en `infra/monitoring/prometheus/rules/`. |
| **`grafana`** | `grafana/grafana:13.2.4` | Dashboards de negocio (madurez global, cumplimiento) y de sistema (CPU, RAM, latencias). Datasources y dashboards provisionados. |
| **`loki`** | `grafana/loki:3.7.8` | Agregación de logs de contenedores. Consultables desde Grafana con LogQL. |
| **`promtail`** | `grafana/promtail:3.6.11` | Agente que envía los logs de los contenedores a Loki. |
| **`cadvisor`** | `ghcr.io/google/cadvisor:v0.60.6` | Métricas de recursos por contenedor. |
| **`node-exporter`** | `prom/node-exporter:v1.12.1` | Métricas del host (CPU, RAM, disco, red). |
| **`postgres-exporter`** | `prometheuscommunity/postgres-exporter:v0.20.1` | Métricas de PostgreSQL. |
| **`redis-exporter`** | `oliver006/redis_exporter:v1.94.0` | Métricas de Redis. |
| **`elasticsearch-exporter`** | `quay.io/prometheuscommunity/elasticsearch-exporter:v1.9.0` | Métricas de Elasticsearch. |
| **`blackbox-exporter`** | `prom/blackbox-exporter:v0.27.0` | Sondas de disponibilidad de los servicios. |
| **`alertmanager`** | `prom/alertmanager:v0.28.1` | Envía por correo las alertas de Prometheus. La configuración SMTP se administra desde Configuración → Alertas del sistema. `alertmanager-config-init` prepara el volumen de configuración. |
| **`mailpit`** | `axllent/mailpit:v1.27` | Buzón de pruebas: recibe las alertas mientras no se configura un servidor SMTP real. |

### Perfil `elastic` — Logs centralizados (Elasticsearch)

Segunda vía de logs, aparte de Loki/Grafana de arriba (no lo reemplaza): pensada para
búsqueda/investigación libre entre TODOS los servicios (seguridad: Keycloak/nginx; base de datos:
Postgres/keycloak-db; aplicaciones: backend-core/backend-ai/frontend), con Kibana como UI. Config
de Filebeat en `infra/monitoring/filebeat/filebeat.yml`.

| Servicio | Imagen | Rol |
|---|---|---|
| **`elasticsearch`** | `docker.elastic.co/elasticsearch/elasticsearch:9.5.3` | Motor de indexado/búsqueda, nodo único. Seguridad (`xpack.security`) habilitada, usuario `elastic`. |
| **`kibana-init`** | `docker.elastic.co/elasticsearch/elasticsearch:9.5.3` | Job one-shot (job one-shot) que le setea password al usuario de servicio `kibana_system`. Kibana rechaza arrancar (loop de restart) si se le da el superusuario `elastic` en cambio. |
| **`kibana`** | `docker.elastic.co/kibana/kibana:9.5.3` | UI para buscar/filtrar/armar dashboards sobre los logs indexados. Se conecta a Elasticsearch como `kibana_system`, no como `elastic`. Healthcheck contra `/api/status` (no basta con que el contenedor esté "Up": tarda ~30-40s en levantar sus plugins). |
| **`kibana-dashboards-init`** | `curlimages/curl:8.11.0` | Job one-shot que importa `infra/monitoring/kibana/dashboards.ndjson` (data view + 4 dashboards, ver abajo) apenas Kibana está sano, para no tener que rearmarlos a mano en cada ambiente nuevo. |
| **`filebeat`** | `docker.elastic.co/beats/filebeat:9.5.3` | Agente que descubre los contenedores del proyecto (por nombre, `prisma-*`) y les manda los logs, igual rol que Promtail para Loki. Usa el input `filestream` con el parser `container` (`infra/monitoring/filebeat/filebeat.yml`) — el input `container` a secas, deprecado desde Beats 8.x, Filebeat 9.x directamente lo rechaza ("won't start runner") sin tumbar el contenedor ni loguear el error a stdout, así que el síntoma es "arranca sano pero no indexa nada". |

```bash
docker compose --profile elastic up -d   # sólo esto, sin el resto de la app
```

Acceso: http://localhost:5601 (Kibana), usuario `elastic` / valor de `ELASTIC_PASSWORD` en tu
`.env`. Los logs quedan en el data stream `filebeat-*` que Filebeat gestiona solo (con su propia
política de ILM — no se fuerza un nombre de índice propio a propósito, ver el comentario en
`filebeat.yml`).

**Dashboards ya armados** (Kibana → Dashboards), importados automáticamente por
`kibana-dashboards-init` desde `infra/monitoring/kibana/dashboards.ndjson`:

| Dashboard | Contenido |
|---|---|
| **PRISMA - Overview** | Volumen de logs de TODOS los servicios en el tiempo, tabla de top servicios por volumen, y una tabla con los logs más recientes de todo el stack. |
| **PRISMA - Seguridad** | Igual, filtrado a Keycloak, nginx y RustFS. |
| **PRISMA - Base de Datos** | Igual, filtrado a Postgres, Redis, keycloak-db y sonar-db. |
| **PRISMA - Aplicaciones** | Igual, filtrado a backend-core, backend-ai y frontend. |

Si agregás un panel nuevo o editás uno existente desde la UI de Kibana y querés versionarlo,
re-exportalo:

```bash
curl -u elastic:$ELASTIC_PASSWORD -X POST 'http://localhost:5601/api/saved_objects/_export' \
  -H 'kbn-xsrf: true' -H 'Content-Type: application/json' \
  -d '{"objects":[
    {"type":"dashboard","id":"prisma-dashboard-overview"},
    {"type":"dashboard","id":"prisma-dashboard-seguridad"},
    {"type":"dashboard","id":"prisma-dashboard-bd"},
    {"type":"dashboard","id":"prisma-dashboard-apps"}
  ],"includeReferencesDeep":true}' \
  -o infra/monitoring/kibana/dashboards.ndjson
```

Para filtrar manualmente en vez de por dashboard: `container.name` (todos arrancan con `prisma-`)
o `docker.container.labels.com_docker_compose_service` acotan a un servicio puntual.

### Perfil `quality` — Calidad de código

| Servicio | Imagen | Rol |
|---|---|---|
| **`sonarqube`** | `sonarqube:26.10.0.133078-community` | Análisis SAST, cobertura, code smells, deuda técnica. Quality Gate configurable. |
| **`sonar-db`** | `postgres:17-alpine` | BD dedicada de SonarQube. |

### Perfil `management` — Gestión

| Servicio | Imagen | Rol |
|---|---|---|
| **`portainer`** | `portainer/portainer-ce:2.45.2` | UI web para gestionar contenedores, imágenes, volúmenes y redes. Alternativa gráfica a la CLI de Docker. |
| **`watchtower`** | `containrrr/watchtower:1.7.1` | Auto-update de contenedores cuando aparece una nueva imagen en el registry. Sólo actúa sobre los que tienen la label `com.centurylinklabs.watchtower.enable=true`. |
| **`pgadmin`** | `dpage/pgadmin4:9.18.0` | Cliente web para PostgreSQL. Servers preconfigurados en `scripts/db/pgadmin-servers.json`. |
| **`backup-runner`** | imagen propia | Ejecuta el respaldo y la restauración de PostgreSQL y evidencias (`scripts/backup/`). |
| **`backup-scheduler`** | `mcuadros/ofelia` | Dispara el respaldo diario en `backup-runner` (RNF-13). |

### Perfil `proxy`

| Servicio | Imagen | Rol |
|---|---|---|
| **`nginx`** | `nginx:1.30-alpine` | Reverse proxy HTTPS. Termina TLS, rutea `/api/*` → backend-core, `/auth/*` → Keycloak, `/*` → frontend. Rate limiting, headers de seguridad. |
| **`fail2ban`** | imagen propia (`infra/fail2ban`) | Lee el log de nginx y bloquea temporalmente las IPs que superan el límite de tasa, fallan el login repetidamente o escanean rutas. También forma parte del perfil `security`. |

---

## Parte 3 — Deployment por ambiente (Docker Compose vía SSH)

Los tres ambientes remotos se despliegan con el mismo paso del workflow `deploy.yml`: conexión por
SSH al servidor del ambiente y `docker compose` con las imágenes publicadas en GHCR. Cada ambiente
usa sus propios secrets de GitHub: `DEV_*`, `STAGING_*` y `PROD_*` (cada uno con `HOST`, `USER` y
`SSH_KEY`).

**Cómo se despliega cada ambiente** (ver también la tabla resumen en el README, sección
"Ambientes: de desarrollo local a producción", y la guía paso a paso completa en
[`Ambientes-Despliegue.md`](Ambientes-Despliegue.md)):

| Ambiente | Trigger de `deploy.yml` | Mecanismo |
|---|---|---|
| **dev** | `push`/merge a la rama `dev` | SSH a un único servidor + `git pull origin dev` + `docker compose --profile full up -d` |
| **staging** | tag `v*.*.*-rc*` | SSH al servidor de staging + `docker compose -f docker-compose.yml -f docker-compose.prod.yml` con `TAG` = el tag |
| **prod** | tag `v*.*.*` (semver, sin `-rc`) | Igual que staging contra el servidor de producción; requiere 2 aprobadores en el Environment `prod` de GitHub |

> **Sobre la rama `dev`:** es la rama de integración del equipo: las ramas cortas (`feat/*`,
> `fix/*`, `chore/*`) se mergean a `dev` por Pull Request — ver
> [`README.md` → Estrategia de branching](../../README.md#estrategia-de-branching) y
> [`CONTRIBUTING.md`](../CONTRIBUTING.md).

Una eventual migración a Kubernetes es viable pero no está implementada: el análisis está en
[`proyecto/Kubernetes-Analisis-Viabilidad.md`](../proyecto/Kubernetes-Analisis-Viabilidad.md).

---

## Parte 4 — Governance del repo

| Elemento | Archivo | Efecto |
|---|---|---|
| **CODEOWNERS** | `.github/CODEOWNERS` | Reviewers automáticos por path. `require_code_owner_reviews` bloquea el merge si no aprueban. |
| **Branch protection** | `.github/branch-protection.yml` + `scripts/apply-branch-protection.sh` | `main`, `dev`, `release/*` y `hotfix/*`: 1 aprobación + los checks obligatorios de cada una. |
| **PR template** | `.github/PULL_REQUEST_TEMPLATE/` | Formato consistente para descripción, checklist, capturas. |
| **Issue templates** | `.github/ISSUE_TEMPLATE/` | Bug reports y feature requests estructurados. |
| **Environments** | Configurados vía script | `prod` requiere 2 aprobadores + rama protegida. |
