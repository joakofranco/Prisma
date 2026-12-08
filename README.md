# 🛡️ PRISMA — Plataforma de Revisión Integral de Seguridad y Marcos de Auditorías

> Monorepo oficial del proyecto de grado — Licenciatura en Tecnologías de la Información (UTEC)
> Basado en el **Marco de Ciberseguridad de AGESIC v5.0 (MCU 5.0)**.

[![CI/CD](https://github.com/joakofranco/Prisma/actions/workflows/ci.yml/badge.svg)](https://github.com/joakofranco/Prisma/actions)
[![License](https://img.shields.io/badge/license-Academic-blue.svg)](LICENSE)

> El análisis de código estático corre sobre una instancia propia de **SonarQube CE** (contenedor
> `sonarqube`, ver [Herramientas de infraestructura](#herramientas-de-infraestructura-desplegadas)),
> no sobre SonarCloud: el job `sonarqube.yml` en CI es opcional y solo se ejecuta si el repositorio
> tiene configurada la variable `SONAR_HOST_URL` apuntando a un servidor accesible.

---

## 👥 Equipo

| Integrante | Rol (según el anteproyecto, `docs/proyecto/Proyecto.md`) |
|---|---|
| **Luis Araujo** | Arquitecto de Software y Desarrollador Full Stack |
| **Federico De Armas** | Analista Funcional y QA Tester |
| **Joaquín Franco** | PM y QA Tester |

Los tres integrantes contribuyen al repositorio mediante ramas cortas y Pull Requests; ver
[Estrategia de branching](#estrategia-de-branching).

---

## 📚 Índice

1. [¿Qué hace PRISMA?](#qué-hace-prisma)
2. [Arquitectura general](#arquitectura-general)
3. [Estructura del monorepo](#estructura-del-monorepo)
4. [Stack tecnológico](#stack-tecnológico)
5. [Requisitos previos](#requisitos-previos)
6. [Puesta en marcha local](#puesta-en-marcha-local-quickstart)
7. [Ambientes: de desarrollo local a producción](#ambientes-de-desarrollo-local-a-producción)
8. [Estrategia de branching](#estrategia-de-branching)
9. [Flujo CI/CD](#flujo-cicd)
10. [Herramientas de infraestructura](#herramientas-de-infraestructura-desplegadas)
11. [Comandos útiles](#comandos-útiles)
12. [Documentación adicional](#documentación-adicional)

---

## ¿Qué hace PRISMA?

Plataforma web para que una organización autoevalúe su madurez en ciberseguridad contra el
**Marco de Ciberseguridad de AGESIC v5.0**, con seguimiento de auditoría y plan de mejora. Roles
del sistema (multi-tenant, aislado por organización): `PRISMA_ADMIN`, `ORG_RESPONSIBLE`,
`INTERNAL_EVALUATOR`, `AUDITOR` y `VIEWER`.

Funcionalidades operativas:

- **Catálogo MCU 5.0** cargado desde el marco real de AGESIC (funciones → categorías →
  subcategorías → requisitos → controles), con **perfiles comunitarios** (subconjuntos curados del
  catálogo) para acotar una evaluación. Un `PRISMA_ADMIN` puede además dar de alta **nuevas
  versiones de catálogo completas** desde Configuración → Catálogo, importando un JSON o un CSV
  (con plantillas de ejemplo descargables) o armándolas a mano con un editor de árbol; la versión
  nueva queda disponible de inmediato para evaluar y auditar.
- **Evaluaciones guiadas por control**, con cálculo automático de madurez (modelo acumulativo,
  niveles 1-4) y de brechas por función/categoría/subcategoría, y un **ciclo de vida** con estados
  Borrador → En Curso → Lista para Auditoría → En Auditoría → Aprobada / Devuelta → Archivada
  (con stepper visual y glosario de estados en el detalle de cada evaluación).
- **Evidencias**: carga de documentos asociados a un control, analizados con ClamAV y almacenados
  en RustFS (S3-compatible); la descarga pasa por `backend-core`, que valida el acceso en cada una.
- **Asistente de IA sobre evidencia (RAG)**: dado un control, busca en la evidencia ya cargada por
  esa organización y cita el fragmento relevante indicando documento, página y sección (heurística
  de encabezados sobre PDF/DOCX/TXT), vía FastAPI + LangChain + Ollama (modelo local, sin salir
  de la infraestructura propia).
- **Auditoría**: observaciones de auditoría por control, y auditores **acotados explícitamente** a
  las organizaciones que un `PRISMA_ADMIN` les asigna (no ven ni auditan el resto).
- **Planes de mejora**: sugerencias automáticas generadas a partir de las brechas detectadas, más
  seguimiento manual de acciones, responsables y vencimientos.
- **Reportes** ejecutivos/técnicos exportables (PDF y Excel) y **dashboard** con indicadores
  agregados por organización (o por el conjunto de organizaciones que audita un `AUDITOR`).
- **Cuenta propia**: cualquier usuario puede cambiar su contraseña desde "Mi Cuenta", verificando
  la actual contra Keycloak antes de aceptar la nueva.
- **Administración**: gestión de organizaciones/usuarios, configuración global de SMTP (para el
  email de "¿Olvidaste tu contraseña?" de Keycloak), bitácora de auditoría de acciones sensibles.
- **Seguridad**: autenticación/SSO vía Keycloak (JWT), HTTPS same-origin forzado, aislamiento
  multi-tenant validado en cada operación del backend.

Explícitamente **fuera de alcance** (ver `docs/proyecto/Proyecto.md`): PRISMA no reemplaza el trabajo
profesional de un auditor, no realiza auditorías formales ni emite certificaciones oficiales de
madurez.

---

## Arquitectura general

PRISMA se implementa como un conjunto de **servicios contenerizados**, con separación clara de responsabilidades. Nginx es la única puerta de entrada; el resto se comunica por la red interna de Docker.

```mermaid
flowchart TB
  usuario([Navegador]) -->|HTTPS| nginx

  subgraph borde["Borde"]
    nginx["Nginx<br/>reverse proxy, TLS,<br/>límite de tasa"]
    fail2ban["fail2ban<br/>bloqueo de IPs"]
    fail2ban -. lee el log y bloquea .-> nginx
  end

  subgraph app["Aplicación"]
    frontend["Frontend<br/>Vue 3 + Vite"]
    core["Backend Core<br/>Spring Boot"]
    ai["Backend AI<br/>FastAPI + RAG"]
  end

  subgraph datos["Datos y servicios de apoyo"]
    postgres[("PostgreSQL<br/>Flyway")]
    rustfs[("RustFS<br/>evidencias, S3")]
    chroma[("ChromaDB<br/>embebida en backend-ai")]
    keycloak["Keycloak<br/>SSO, RBAC, MFA"]
    clamav["ClamAV<br/>antivirus"]
    ollama["Ollama<br/>Llama 3 local"]
    redis[("Redis<br/>sin uso activo")]
  end

  subgraph obs["Observabilidad y operación"]
    prometheus["Prometheus<br/>+ exporters"]
    alertmanager["Alertmanager<br/>alertas por correo"]
    grafana["Grafana"]
    loki["Loki + Promtail"]
    elastic["Elasticsearch<br/>+ Kibana + Filebeat"]
    backups["Respaldos diarios<br/>Ofelia + backup-runner"]
  end

  nginx --> frontend
  nginx -->|/api| core
  nginx -->|/auth| keycloak
  core --> postgres
  core --> rustfs
  core --> keycloak
  core --> clamav
  core -->|red interna| ai
  ai --> ollama
  ai --> chroma
  ai --> rustfs
  prometheus --> alertmanager
  prometheus --> grafana
  loki --> grafana
  backups --> postgres
  backups --> rustfs
```

Además del diagrama: **SonarQube** (calidad de código), **Portainer** y **pgAdmin** (gestión), **Watchtower** (actualización de imágenes) y **Mailpit** (buzón de pruebas de las alertas). El detalle de cada componente está en [`docs/arquitectura/Arquitectura.md`](docs/arquitectura/Arquitectura.md) y [`docs/operacion/CI-CD-Infra.md`](docs/operacion/CI-CD-Infra.md).

---


## Estructura del monorepo

```
prisma/
├── apps/                          # Código fuente de las aplicaciones
│   ├── frontend/                  # Vue 3 + Vite + Tailwind + Pinia
│   ├── backend-core/              # Spring Boot 4.0 (JDK 25) — API principal
│   └── backend-ai/                # FastAPI + LangChain + Ollama (RAG)
│
├── infra/                         # Infraestructura como código (IaC)
│   ├── docker/                    # Dockerfiles multi-stage por servicio
│   ├── fail2ban/                  # Jails y filtros que bloquean IPs abusivas en nginx
│   ├── keycloak/                  # Realm import (realm-prisma.json), temas y configuración SSO
│   ├── monitoring/                # Prometheus, Alertmanager, Grafana, Loki, Promtail, Filebeat y Kibana
│   ├── nginx/                     # Reverse proxy + certificado TLS local
│   ├── postgres/                  # Configuración de PostgreSQL
│   └── tls/                       # CA interna y certificados por servicio (TLS entre contenedores)
│
├── perf/                          # Pruebas de performance con JMeter: planes, casos y scripts
├── scripts/                       # Backups, Keycloak (MFA, política de acceso), certificados, secretos de producción, MCU 5.0, versión
│
├── .github/
│   ├── workflows/                 # Pipelines CI/CD (GitHub Actions)
│   ├── ISSUE_TEMPLATE/
│   ├── PULL_REQUEST_TEMPLATE/
│   ├── CODEOWNERS                 # Reviewers obligatorios
│   └── branch-protection.yml      # Reglas de protección de ramas
│
├── docs/                          # Documentación técnica y funcional
│   ├── arquitectura/              # Arquitectura, código, API, modelo de datos y diagramas
│   ├── desarrollo/                # Entorno local y testing
│   ├── operacion/                 # Runbook, despliegue, CI/CD, TLS, correo y publicación
│   ├── proyecto/                  # Anteproyecto, historias de usuario y entregas académicas
│   └── mcu-5.0/                   # Marco de Ciberseguridad (fuente del catálogo y base de conocimiento del RAG)
├── sonar-project.properties       # Config de SonarQube/SonarScanner (raíz del repo)
│
├── docker-compose.yml             # Orquestación completa (perfiles: app/security/observability/quality/management/proxy/full)
├── docker-compose.dev.yml         # Overrides de desarrollo
├── docker-compose.mvp.yml         # Stack mínimo sin LLM (`make mvp-up`)
├── docker-compose.prod.yml        # Overrides producción-like
├── docker-compose.cloudflare.yml  # Publicación con Cloudflare Tunnel (ver docs/operacion/PUBLICACION-CLOUDFLARE.md)
├── docker-stack.yml               # Despliegue en Docker Swarm con réplicas (`make swarm-deploy`)
├── .env.example                   # Plantilla de variables de entorno
├── Makefile                       # Atajos: `make up`, `make test`, etc.
└── README.md                      # (este archivo)
```

---

## Stack tecnológico

| Capa | Tecnología | Notas |
|---|---|---|
| **Frontend** | Vue 3 + Vite 6 + Tailwind 4 + Pinia + Vue Router + Chart.js | SPA con dashboards, formularios y gráficos (`chart.js`/`vue-chartjs`). |
| **Backend Core** | Spring Boot 4.0.10, JDK 25 (bytecode target 21) + JPA/Hibernate + Flyway | APIs REST, seguridad, RBAC, cálculo de madurez. |
| **Backend IA** | FastAPI + LangChain + Ollama (Llama 3) + ChromaDB | RAG sobre evidencia cargada y sobre la documentación del MCU 5.0. |
| **BD Relacional** | PostgreSQL 17 | Esquema versionado con Flyway (`apps/backend-core/src/main/resources/db/migration`). |
| **Caché / sesiones** | Redis 7 | Dependencia declarada en el stack; sin uso activo todavía en el código (no hay sesiones ni rate-limiting implementados sobre Redis a la fecha). |
| **Almacenamiento** | RustFS (S3-compatible) | Evidencias; la descarga se sirve por `backend-core`. |
| **SSO / IAM** | Keycloak 26 | Servido bajo `/auth` (`KC_HTTP_RELATIVE_PATH`), JWT, RBAC. |
| **Reverse Proxy** | Nginx 1.30 | HTTPS con certificado local (ver `docs/operacion/Certificados-TLS.md`). |
| **Antivirus** | ClamAV | Analiza cada evidencia antes de guardarla. |
| **Protección de borde** | Límite de tasa de Nginx + fail2ban | Bloqueo temporal de IPs por abuso, fuerza bruta en el login o escaneo. Ver `docs/operacion/RUNBOOK.md`. |
| **Monitoreo** | Prometheus + Alertmanager + Grafana + Loki + Promtail + cAdvisor + blackbox/node/postgres/redis/elasticsearch-exporter | Métricas, logs centralizados y alertas por correo (Mailpit como buzón de pruebas). |
| **Respaldos** | Ofelia (`backup-scheduler`) + `backup-runner` | Backup diario de PostgreSQL y evidencias; `make backup` / `make restore`. |
| **Logs centralizados (alt.)** | Elasticsearch + Kibana + Filebeat (perfil `elastic`) | Segunda vía de logs para búsqueda libre entre seguridad/BD/apps — no reemplaza a Loki, corre aparte. Ver `docs/operacion/CI-CD-Infra.md`. |
| **Monitoreo de frontend** | LogRocket (SaaS, opcional) | Session replay, errores JS y performance real de usuario. Apagado por defecto (requiere cuenta propia y `VITE_LOGROCKET_APP_ID`), ver `apps/frontend/src/plugins/logrocket.ts`. |
| **Calidad de código** | SonarQube CE (self-hosted) | SAST + cobertura + code smells; ver nota sobre `sonarqube.yml` más arriba. |
| **Seguridad SCA** | Trivy (FS + imágenes) + OWASP Dependency-Check + Gitleaks + CodeQL + Snyk (opcional) | Ver [Flujo CI/CD](#flujo-cicd). |
| **Gestión de contenedores** | Portainer CE | UI web para los contenedores de Docker Compose. |
| **Auto-update** | Watchtower | Refresco de imágenes locales cuando cambia el tag. |
| **Orquestación** | Docker Compose; Docker Swarm de un nodo para alta disponibilidad (`docker-stack.yml`) | Ver `docs/operacion/RUNBOOK.md`. Una migración a Kubernetes se analizó y no se implementó: `docs/proyecto/Kubernetes-Analisis-Viabilidad.md`. |
| **CI/CD** | GitHub Actions | Ver [Flujo CI/CD](#flujo-cicd). |

---

## Requisitos previos

Cada desarrollador debe tener instalado localmente:

- **Docker Desktop** ≥ 24.0 (incluye Docker Compose v2)
- **Git** ≥ 2.40
- **Make** (opcional, para los atajos del `Makefile`)
- **Node.js 24** (solo si desea correr el frontend fuera de Docker — misma versión que usan el Dockerfile y CI)
- **JDK 25** + **Maven 3.9** (solo si desea correr backend-core fuera de Docker)
- **Python 3.13** + **pip** (misma versión que corre en el contenedor; CI además valida contra Python 3.14)
- ≥ 16 GB de RAM y ≥ 50 GB de disco libres (Ollama + toda la stack consume recursos)

---

## Puesta en marcha local (Quickstart)

```bash
# 1) Clonar el repo
git clone https://github.com/joakofranco/Prisma.git
cd Prisma

# 2) Copiar variables de entorno y ajustar contraseñas/puertos locales
cp .env.example .env

# 3) Generar el certificado TLS autofirmado de nginx (una vez; sin esto el contenedor
#    de nginx no arranca -- ver docs/operacion/Certificados-TLS.md)
make certs      # también genera la CA interna que cifra nginx/backend-core -> Keycloak

# 4) Levantar TODA la stack (frontend, backends, BD, IAM, monitoreo, etc.)
make up
# equivalente a: docker compose --profile full up -d --build --remove-orphans

# 5) Descargar el modelo Llama 3 (primera vez, ~4.7 GB)
make pull-llm

# 6) Verificar que todo esté OK
make health
```

### Arranque mínimo (MVP, sin LLM)

Para una demo liviana — entrar al sistema, cargar catálogos y hacer evaluaciones — sin
levantar Ollama/LLM ni la observabilidad, SonarQube, Elastic, Portainer, etc.:

```bash
cp .env.example .env
make certs
make mvp-up     # postgres, redis, keycloak(+db), backend-core, backend-ai, frontend, nginx
```

`make up`, `make up-core` y `make mvp-up` generan en el `.env` la clave inicial de
`admin@prisma.local` (`KEYCLOAK_SEED_ADMIN_PASSWORD`, propia de cada instalación) si todavía no está.

Queda **afuera**: el LLM (`ollama` y el modelo de ~4.7 GB — no se descarga), la subida de
archivos de evidencia (necesita RustFS) y las funciones de RAG (citas de evidencia y tips de
remediación degradan sin romper). `backend-ai` se levanta ocioso sólo para que nginx arranque.
Comandos: `make mvp-ps`, `make mvp-logs`, `make mvp-down`.

No hace falta un paso manual de "seed": el catálogo MCU 5.0 y el usuario administrador semilla
(`admin@prisma.local`) se cargan solos vía migraciones Flyway al arrancar `backend-core`, y el
índice RAG de `backend-ai` se arma solo al arrancar ese servicio.

Una vez arriba, las URLs por defecto son (los puertos se pueden cambiar en `.env`):

| Servicio | URL | Credenciales por defecto |
|---|---|---|
| **Frontend PRISMA** | http://localhost:8080 | `admin@prisma.local` / valor de `KEYCLOAK_SEED_ADMIN_PASSWORD` en tu `.env` (clave inicial propia de cada instalación: Keycloak obliga a cambiarla en el primer login por una que cumpla la [política](docs/SECURITY.md#política-de-contraseñas-rf-auth-02); ver [cómo se genera](docs/SECURITY.md#clave-inicial-de-la-cuenta-semilla)) |
| **Backend Core (Swagger)** | http://localhost:8081/swagger-ui | — |
| **Backend AI (docs)** | http://localhost:8000/docs | — |
| **Keycloak** | http://localhost:8180/auth | `admin` / valor de `KEYCLOAK_ADMIN_PASSWORD` en tu `.env` |
| **Portainer** | http://localhost:9000 | `admin` / contenido de `.secrets/portainer_admin_password` (ver `docs/operacion/RUNBOOK.md`) |
| **Mailpit** (buzón de alertas) | http://localhost:8025 | — |
| **SonarQube** | http://localhost:9003 | `admin` / `admin` (Sonar pide cambiarla al primer login) |
| **Grafana** | http://localhost:3000 | `admin` / valor de `GF_SECURITY_ADMIN_PASSWORD` en tu `.env` |
| **Prometheus** | http://localhost:9090 | — |
| **Kibana** | http://localhost:5601 | `elastic` / valor de `ELASTIC_PASSWORD` en tu `.env` |
| **RustFS Console** | http://localhost:9002 | `RUSTFS_ACCESS_KEY` / `RUSTFS_SECRET_KEY` de tu `.env` |
| **pgAdmin** | http://localhost:5050 | `admin@prisma.uy` / `admin` |
| **Ollama API** | http://localhost:11434 | — |
| **Nginx (HTTPS)** | https://localhost | certificado local autofirmado, ver `docs/operacion/Certificados-TLS.md` |

---

## Ambientes: de desarrollo local a producción

Hay cuatro niveles, cada uno con un mecanismo de despliegue distinto:

| Ambiente | Cómo se levanta | Trigger | Infraestructura |
|---|---|---|---|
| **Local** | `make up` (`docker compose --profile full up -d --build`) | Manual, en tu máquina | Docker Compose, todo en un host |
| **Dev remoto** | Automático | `push`/merge a la rama `dev` | Servidor único, Docker Compose (vía SSH) |
| **Staging** | Automático | Tag `v*.*.*-rc*` (ej. `v1.2.0-rc1`) | Servidor de staging, Docker Compose (vía SSH) |
| **Producción** | Automático, con aprobación | Tag `v*.*.*` (ej. `v1.2.0`) | Servidor de producción, Docker Compose (vía SSH) |

Los tres ambientes remotos (dev, staging, prod) los despliega el workflow **`deploy.yml`** una vez
configurados — no hace falta correr nada a mano en el día a día. Pero cada uno necesita una puesta
a punto manual la primera vez (servidor + secrets de GitHub, contraseñas de producción generadas
con `make prod-up`, configuración de Keycloak). La guía paso a paso de **cómo instalar cada uno desde cero**,
pensada para alguien que nunca lo hizo, vive en
[`docs/operacion/Ambientes-Despliegue.md`](docs/operacion/Ambientes-Despliegue.md); el detalle de cada job del workflow
que los dispara está en [`docs/operacion/CI-CD-Infra.md`](docs/operacion/CI-CD-Infra.md) (sección "5. `deploy.yml`").

---

## Estrategia de branching

En la práctica, el repositorio usa **trunk-based con ramas cortas por PR**, no un GitFlow con ramas
personales por integrante:

- **`main`** — protegida, historial de release.
- **`dev`** — rama de integración.
- **`fix/<descripción>`** / **`feat/<descripción>`** / **`chore/<descripción>`** — ramas de corta
  duración creadas desde `dev` y mergeadas de vuelta a `dev` vía Pull Request; `dev` se promueve a
  `main` (ver `.github/CODEOWNERS` y `.github/branch-protection.yml` para las reglas de protección
  reales).

No existen (todavía) ramas personales `dev/<nombre>` por integrante ni ramas `release/*`.

### Convención de nombres

- `feat/RF-AUD-10-ciclos-auditoria`
- `feat/PRI-362-boton-test-smtp`
- `fix/correo-cuenta-sistema`

### Convención de commits

Adoptamos **[Conventional Commits](https://www.conventionalcommits.org/)**, como puede verse en el historial real del repositorio:

```
feat(admin): configuración global de email SMTP para recuperar contraseña
fix(auth): hostname dinámico en Keycloak -- el login rompía al entrar por un host distinto al configurado
fix(ci): repara el pipeline roto por incompatibilidades con JDK 25
test(backend-core): cubre uy.edu.prisma.infrastructure para cumplir el gate de cobertura JaCoCo
```

---

## Flujo CI/CD

Cada `push` y cada `pull request` dispara pipelines automáticos definidos en `.github/workflows/`.

### Pipelines

| Workflow | Trigger | Qué hace |
|---|---|---|
| **`ci.yml`** | `push` + `PR` | Detecta qué apps cambiaron y corre en paralelo: lint + type-check + tests + coverage + build de frontend, backend-core (spotless/checkstyle/spotbugs/pmd + JUnit + Testcontainers) y backend-ai (ruff/black/mypy + pytest); valida además `docker-compose`, Dockerfiles (hadolint) y YAML (yamllint). |
| **`security.yml`** | `push`/`PR` a `main` y `dev` + semanal (cron) + manual | Gitleaks (secretos), Trivy (filesystem + imágenes de los 3 servicios), OWASP Dependency-Check, CodeQL, y Snyk (opcional, solo si está seteada la variable de repo `ENABLE_SNYK`). |
| **`sonarqube.yml`** | `push`/`PR` a `main` y `dev` | Análisis SAST contra la instancia de SonarQube configurada — **opcional**, solo corre si la variable de repo `SONAR_HOST_URL` está seteada. |
| **`build-and-push.yml`** | `push` a `main`/`dev` + tags `v*.*.*` + manual | Construye las imágenes de las 3 apps y las publica en GHCR. |
| **`deploy.yml`** | `push` a `dev`, tags `v*.*.*`/`v*-rc*`, o manual (`workflow_dispatch`) | Único workflow de despliegue: determina el entorno destino (dev automático, staging/prod manual con aprobación vía GitHub Environments) según el trigger. |
| **`pr-checks.yml`** | Apertura/actualización de PR | Título (Conventional Commits), tamaño del PR, labels requeridas, rama al día con la base, ESLint (`--max-warnings 0`) y Prettier del frontend. |

### Gates de calidad relevantes

- ✅ Tests unitarios y de integración (JUnit + Testcontainers, Vitest, pytest)
- ✅ ESLint / Checkstyle+Spotless+SpotBugs+PMD / Ruff+Black+mypy sin errores
- ✅ Cobertura JaCoCo con umbral mínimo (gate del propio build de backend-core)
- ✅ Sin secretos filtrados (Gitleaks)
- ✅ Título del PR en formato Conventional Commits

---

## Herramientas de infraestructura desplegadas

Todas las herramientas del stack se levantan con Docker Compose usando **profiles**, así cada dev puede elegir qué encender:

```bash
# Instalación nueva y sin make: generar antes la clave inicial de la cuenta semilla
bash scripts/ensure-seed-password.sh

# Solo la aplicación (rápido, ligero)
docker compose --profile app up -d

# App + IAM + almacenamiento
docker compose --profile app --profile security up -d

# Todo (incluye monitoreo, sonar, portainer, watchtower)
docker compose --profile full up -d
```

### Perfiles definidos

- `app` → frontend, backend-core, backend-ai, postgres, redis, ollama, clamav
- `security` → keycloak, keycloak-db, rustfs, nginx, fail2ban
- `observability` → prometheus, alertmanager, grafana, loki, promtail, cadvisor, mailpit, blackbox-exporter, node-exporter, postgres-exporter, redis-exporter, elasticsearch-exporter
- `elastic` → elasticsearch, kibana, filebeat (logs de seguridad/BD/apps, aparte de Loki)
- `quality` → sonarqube, sonar-db
- `management` → portainer, watchtower, pgadmin, backup-runner, backup-scheduler
- `proxy` → nginx (con TLS local), fail2ban
- `full` → todos los anteriores

---

## Comandos útiles

Todos los comandos comunes están en el `Makefile` (correr `make help` para verlos con su descripción):

```bash
make help              # Muestra todos los comandos disponibles
make up                # Levanta todo el stack (perfil full)
make mvp-up            # Stack mínimo MVP: front, back, keycloak, postgres (+redis, nginx) — sin LLM
make up-app            # Solo la app (frontend, backend-core, backend-ai, postgres, redis, ollama)
make down              # Detiene todo (preserva volúmenes)
make logs              # Sigue logs de todos los servicios
make logs-core / logs-ai / logs-front / logs-elastic   # Logs de un servicio puntual
make ps                # Lista contenedores activos
make build / rebuild    # Reconstruye las imágenes locales (rebuild = sin caché)
make test               # Ejecuta TODAS las suites (frontend + backend-core + backend-ai)
make test-frontend      # Solo tests del frontend (Vitest)
make test-e2e           # E2E con Playwright (necesita la stack levantada)
make test-core          # Solo tests del backend-core (JUnit + Testcontainers)
make test-ai            # Solo tests del backend-ai (pytest)
make lint               # ESLint + Checkstyle/Spotless + Ruff/Black
make format             # Auto-formateo (Prettier + Spotless + Black/Ruff)
make pull-llm           # Descarga Llama 3 + el modelo de embeddings en Ollama
make backup / restore   # Backup y restauración diarios de Postgres + evidencias (RNF-13)
make sonar               # Corre el scanner de SonarQube local contra el contenedor propio
make security-scan       # Trivy local (filesystem)
make certs / certs-force # Genera/regenera el certificado TLS local de nginx
make internal-ca         # Genera la CA interna y los certificados TLS por servicio
make mfa-enable / mfa-status / mfa-disable   # MFA obligatoria en Keycloak para los roles administrativos
make role-differences                        # solo lectura: roles de Keycloak que no están guardados en PRISMA (antes de desplegar)
make auth-policy / auth-policy-status        # Vigencia del enlace de recuperación y bloqueo por intentos fallidos
make swarm-deploy / swarm-ps / swarm-down    # Despliegue con réplicas en Docker Swarm (docker-stack.yml)
make prod-up / prod-secrets                  # Producción: generar las contraseñas al azar, mostrarlas y levantar el stack
make perf-setup / perf CASO=... / perf-all   # Pruebas de performance con JMeter (ver docs/desarrollo/PERFORMANCE.md)
make vuln-scan                               # Escaneo de vulnerabilidades (Trivy) con tablero en Grafana (ver docs/operacion/Vulnerabilidades.md)
make health              # Verifica que frontend/backend-core/backend-ai respondan OK
make clean / nuke        # Baja la stack; `nuke` además borra volúmenes (¡destructivo!)
```

No hace falta sembrar datos ni correr `make migrate`: las migraciones de base de datos las aplica
automáticamente Flyway al arrancar `backend-core` (`spring-boot-starter-flyway`), y el catálogo
MCU 5.0 se carga como parte de esas mismas migraciones.

---

## Documentación adicional

El índice completo, ordenado por área, está en [`docs/README.md`](docs/README.md).

### Arquitectura y código

- 📄 [`docs/arquitectura/Arquitectura.md`](docs/arquitectura/Arquitectura.md) — Detalles de la arquitectura.
- 📄 [`docs/arquitectura/Codigo.md`](docs/arquitectura/Codigo.md) — Catálogo de módulos y clases del monorepo.
- 📄 [`docs/arquitectura/API.md`](docs/arquitectura/API.md) — Contratos de las APIs.

### Modelo de datos y diagramas UML

- 📄 [`docs/proyecto/HistoriasDeUsuario.md`](docs/proyecto/HistoriasDeUsuario.md) — Historias de usuario del sistema completo, con criterios de aceptación.
- 📄 [`docs/arquitectura/diagramas/casos-de-uso.md`](docs/arquitectura/diagramas/casos-de-uso.md) — Actores y casos de uso.
- 📄 [`docs/arquitectura/diagramas/diagrama-clases.md`](docs/arquitectura/diagramas/diagrama-clases.md) — Diagrama de clases (UML) del dominio.
- 📄 [`docs/arquitectura/diagramas/modelo-entidad-relacion.md`](docs/arquitectura/diagramas/modelo-entidad-relacion.md) — Modelo entidad-relación completo.
- 📄 [`docs/arquitectura/diagramas/normalizacion-bd.md`](docs/arquitectura/diagramas/normalizacion-bd.md) — Normalización (1FN/2FN/3FN) de la base de datos.
- 📄 [`docs/arquitectura/mapeo-jpa.md`](docs/arquitectura/mapeo-jpa.md) — Mapeo objeto-relacional (JPA/Hibernate) de cada entidad.

### Seguridad y operación

- 📄 [`docs/SECURITY.md`](docs/SECURITY.md) — Modelo de amenazas, controles OWASP y endurecimientos recientes.
- 📄 [`docs/desarrollo/Testing.md`](docs/desarrollo/Testing.md) — Las 4 suites automatizadas (JUnit/Testcontainers, pytest, Vitest, Playwright) + metodología de QA manual contra el stack real.
- 📄 [`apps/frontend/e2e/README.md`](apps/frontend/e2e/README.md) — Cómo correr las pruebas E2E con Playwright.
- 📄 [`docs/desarrollo/PERFORMANCE.md`](docs/desarrollo/PERFORMANCE.md) — Pruebas de performance con JMeter e informe en PDF.
- 📄 [`docs/operacion/Certificados-TLS.md`](docs/operacion/Certificados-TLS.md) — HTTPS, certificado autofirmado y su renovación.
- 📄 [`docs/operacion/Notificaciones-Email.md`](docs/operacion/Notificaciones-Email.md) — Configurar el SMTP para el email de "¿Olvidaste tu contraseña?".
- 📄 [`docs/operacion/Gmail-SMTP.md`](docs/operacion/Gmail-SMTP.md) — Usar una cuenta de Gmail como servidor SMTP.
- 📄 [`docs/operacion/PUBLICACION-CLOUDFLARE.md`](docs/operacion/PUBLICACION-CLOUDFLARE.md) — Publicar PRISMA en internet con un VPS y Cloudflare Tunnel.
- 📄 [`docs/operacion/RUNBOOK.md`](docs/operacion/RUNBOOK.md) — Operación, incidentes y recuperación.
- 📄 [`docs/operacion/CI-CD-Infra.md`](docs/operacion/CI-CD-Infra.md) — Pipelines de CI/CD e infraestructura.
- 📄 [`docs/operacion/Ambientes-Despliegue.md`](docs/operacion/Ambientes-Despliegue.md) — Instructivo paso a paso para levantar PRISMA en cada ambiente (local, dev remoto, staging, producción).
- 📄 [`docs/proyecto/Kubernetes-Analisis-Viabilidad.md`](docs/proyecto/Kubernetes-Analisis-Viabilidad.md) — Análisis de viabilidad de una eventual migración a Kubernetes (no implementada).

### Contribución y contexto del proyecto

- 📄 [`docs/CONTRIBUTING.md`](docs/CONTRIBUTING.md) — Cómo contribuir + convenciones.
- 📄 [`docs/desarrollo/Dev-Config.md`](docs/desarrollo/Dev-Config.md) — Setup detallado por SO (Windows/Mac/Linux).
- 📄 [`docs/proyecto/Proyecto.md`](docs/proyecto/Proyecto.md) — Anteproyecto de grado (UTEC): equipo, alcance, viabilidad y objetivos.
- 📄 [`docs/mcu-5.0/`](docs/mcu-5.0/) — Marco de Ciberseguridad AGESIC v5.0 (fuente del catálogo).

---

## Licencia

Proyecto de grado académico — Universidad Tecnológica (UTEC), Uruguay — Licenciatura en Tecnologías de la Información — 2026.
