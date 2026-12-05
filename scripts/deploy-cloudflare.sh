#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."

ENV_FILE="${ENV_FILE:-.env}"
DOMINIO="${DOMINIO:-}"
PROD="${PROD:-0}"
BUILD="${BUILD:-0}"
PERFIL="${PERFIL:-full}"
ESPERA_S="${ESPERA_S:-300}"
SOLO_ENV=0

uso() {
  cat <<'EOF'
Uso: DOMINIO=prisma.tudominio.com scripts/deploy-cloudflare.sh [--solo-env]

Despliega PRISMA publicado con Cloudflare Tunnel (docker-compose.cloudflare.yml):
  1. Deja el .env coherente con el dominio: PUBLIC_BASE_URL, CORS_ALLOWED_ORIGINS,
     KEYCLOAK_TRUSTED_ISSUERS y KEYCLOAK_ISSUER_URL. Es idempotente y guarda antes una
     copia en .env.bak-<fecha>.
  2. Levanta el stack con docker-compose.yml (+ docker-compose.prod.yml si PROD=1) +
     docker-compose.cloudflare.yml.
  3. Espera a que backend-core quede sano y comprueba que el issuer que anuncia Keycloak
     por el dominio coincide con uno de confianza.

Variables: DOMINIO (obligatoria), ENV_FILE=.env, PROD=0|1, BUILD=0|1, PERFIL=full,
ESPERA_S=300. En el .env o en el entorno: INTERNAL_BIND_IP (obligatoria), TUNNEL_ORIGIN_PORT.
--solo-env solo actualiza el .env y no levanta nada.

Al empezar informa el entorno. Con PROD=0 (valor por defecto) manda ENV (del shell o del .env;
development si falta) y avisa si no es un despliegue de producción.
Guía: docs/operacion/Pasar-a-Produccion.md
EOF
}

for arg in "$@"; do
  case "$arg" in
    --solo-env) SOLO_ENV=1 ;;
    -h|--help) uso; exit 0 ;;
    *) echo "Parámetro desconocido: $arg" >&2; uso >&2; exit 2 ;;
  esac
done

fallar() { echo "ERROR: $*" >&2; exit 1; }

[ -n "$DOMINIO" ] || { uso >&2; fallar "falta DOMINIO (por ejemplo DOMINIO=prisma.tudominio.com)"; }
DOMINIO="${DOMINIO#https://}"
DOMINIO="${DOMINIO%/}"
[[ "$DOMINIO" =~ ^[A-Za-z0-9]([A-Za-z0-9-]*[A-Za-z0-9])?(\.[A-Za-z0-9]([A-Za-z0-9-]*[A-Za-z0-9])?)+$ ]] \
  || fallar "DOMINIO no es un nombre de host válido: $DOMINIO"
[ -f "$ENV_FILE" ] || fallar "no existe $ENV_FILE (copiar .env.example y completarlo)"

ORIGEN="https://$DOMINIO"
ISSUER="$ORIGEN/auth/realms/prisma"

valor_env() {
  local v
  v="$(grep -m1 "^$1=" "$ENV_FILE" | cut -d= -f2- | tr -d '\r' || true)"
  printf '%s' "${v:-}"
}

fijar() {
  local clave="$1" valor="$2"
  if grep -q "^$clave=" "$ENV_FILE"; then
    sed -i "s|^$clave=.*|$clave=$valor|" "$ENV_FILE"
  else
    printf '\n%s=%s\n' "$clave" "$valor" >> "$ENV_FILE"
  fi
}

agregar_a_lista() {
  local clave="$1" item="$2" actual
  actual="$(valor_env "$clave")"
  if [ -z "$actual" ]; then
    actual="$(grep -m1 "^$clave=" .env.example | cut -d= -f2- | tr -d '\r' || true)"
  fi
  case ",$actual," in
    *",$item,"*) fijar "$clave" "$actual" ;;
    *) fijar "$clave" "${actual:+$actual,}$item" ;;
  esac
}

valor_env_compose() {
  local v
  v="$(grep -E "^[[:space:]]*(export[[:space:]]+)?$1=" "$ENV_FILE" | tail -n 1 || true)"
  v="${v#*=}"
  v="${v%$'\r'}"
  case "${v#"${v%%[![:space:]]*}"}" in
    \"*) v="${v#*\"}"; v="${v%%\"*}" ;;
    \'*) v="${v#*\'}"; v="${v%%\'*}" ;;
    *) v="${v%%[[:space:]]#*}" ;;
  esac
  printf '%s' "$v"
}

# Calcula el APP_ENV que van a recibir los servicios: docker-compose.prod.yml lo fija en production;
# sin él vale ${ENV:-development}, y ENV del shell le gana al del archivo. Los alias son los de
# AppVersionService y app/version.py.
resolver_entorno() {
  local v
  if [ "$PROD" = 1 ]; then
    ENTORNO=production
    ORIGEN_ENTORNO="lo fija docker-compose.prod.yml"
    return
  fi
  if [ -n "${ENV+definida}" ]; then
    v="$ENV"
    ORIGEN_ENTORNO="ENV del shell"
  else
    v="$(valor_env_compose ENV)"
    ORIGEN_ENTORNO="ENV de $ENV_FILE"
  fi
  v="$(printf '%s' "$v" | tr '[:upper:]' '[:lower:]')"
  v="${v#"${v%%[![:space:]]*}"}"
  v="${v%"${v##*[![:space:]]}"}"
  case "$v" in
    "") v=development; ORIGEN_ENTORNO="sin ENV, valor por defecto" ;;
    dev|develop|local) v=development ;;
    stage) v=staging ;;
    prod) v=production ;;
  esac
  ENTORNO="$v"
}

recuadro() {
  local linea
  echo "!! ======================================================================" >&2
  for linea in "$@"; do echo "!! $linea" >&2; done
  echo "!! ======================================================================" >&2
}

informar_entorno() {
  echo "Entorno del despliegue: $ENTORNO (PROD=$PROD; $ORIGEN_ENTORNO)"
  if [ "$PROD" != 0 ] && [ "$PROD" != 1 ]; then
    echo "AVISO: PROD=$PROD no es 0 ni 1: se trata como 0 (sin docker-compose.prod.yml)" >&2
  fi
  [ "$PROD" = 1 ] && return 0
  local titulo detalle
  case "$ENTORNO" in
    development)
      titulo="ATENCIÓN: ESTE ES UN DESPLIEGUE DE DESARROLLO, NO DE PRODUCCIÓN"
      detalle="La web muestra el cartel «Entorno de desarrollo · datos de prueba»." ;;
    production)
      titulo="ATENCIÓN: ENV=production PERO PROD=0: NO ES UN DESPLIEGUE DE PRODUCCIÓN"
      detalle="La web se presenta como producción (sin cartel) y no lo es." ;;
    *)
      titulo="ATENCIÓN: ENTORNO «$ENTORNO»: NO ES UN DESPLIEGUE DE PRODUCCIÓN"
      detalle="La web muestra un cartel de entorno que no es producción." ;;
  esac
  recuadro "$titulo" \
    "$detalle" \
    "No se usa docker-compose.prod.yml." \
    "Para producción: make deploy-cloudflare DOMINIO=$DOMINIO PROD=1" \
    "Antes, leer docs/operacion/Pasar-a-Produccion.md"
}

resolver_entorno
informar_entorno

COPIA="$ENV_FILE.bak-$(date +%Y%m%d-%H%M%S)"
cp -p "$ENV_FILE" "$COPIA"
echo "Copia del $ENV_FILE en $COPIA"

BIND_IP="${INTERNAL_BIND_IP:-$(valor_env INTERNAL_BIND_IP)}"
PUERTO_TUNEL="${TUNNEL_ORIGIN_PORT:-$(valor_env TUNNEL_ORIGIN_PORT)}"
PUERTO_TUNEL="${PUERTO_TUNEL:-8443}"

fijar PUBLIC_BASE_URL "$ORIGEN"
fijar KEYCLOAK_ISSUER_URL "$ORIGEN/auth"
agregar_a_lista CORS_ALLOWED_ORIGINS "$ORIGEN"
agregar_a_lista KEYCLOAK_TRUSTED_ISSUERS "$ISSUER"
if [ -n "$BIND_IP" ] && [ "$BIND_IP" != "127.0.0.1" ]; then
  agregar_a_lista CORS_ALLOWED_ORIGINS "https://$BIND_IP"
  agregar_a_lista KEYCLOAK_TRUSTED_ISSUERS "https://$BIND_IP/auth/realms/prisma"
fi
echo "$ENV_FILE actualizado para $ORIGEN"

[ "$SOLO_ENV" = 1 ] && exit 0

[ -n "$BIND_IP" ] || fallar "falta INTERNAL_BIND_IP en $ENV_FILE o en el entorno: es la IP (de la VPN) donde queda publicado NGINX para los administradores. Con 127.0.0.1 solo se entra desde el propio servidor"

# En producción, avisa al terminar (aunque el despliegue falle) si los términos siguen sin versión
# definitiva.
if [ "$PROD" = 1 ] || [ "${ENV:-$(valor_env ENV)}" = production ]; then
  trap 'bash scripts/check-agreement.sh || true' EXIT
fi

# Instalación nueva: sin esta clave Keycloak no importa el realm.
ENV_FILE="$ENV_FILE" bash scripts/ensure-seed-password.sh

ARCHIVOS=(-f docker-compose.yml)
[ "$PROD" = 1 ] && ARCHIVOS+=(-f docker-compose.prod.yml)
ARCHIVOS+=(-f docker-compose.cloudflare.yml)

if command -v systemctl >/dev/null 2>&1; then
  systemctl is-active --quiet cloudflared \
    || echo "AVISO: el servicio cloudflared no figura activo en este equipo" >&2
fi

echo "NGINX quedará en 127.0.0.1:$PUERTO_TUNEL (túnel) y en $BIND_IP:443 (administración)"
echo "El servicio del túnel en Cloudflare debe ser https://localhost:$PUERTO_TUNEL con No TLS Verify"

OPCIONES=(--profile "$PERFIL" up -d --remove-orphans)
[ "$BUILD" = 1 ] && OPCIONES+=(--build)
docker compose --env-file "$ENV_FILE" "${ARCHIVOS[@]}" "${OPCIONES[@]}"

echo "Esperando a que backend-core quede sano (máximo ${ESPERA_S}s)..."
FIN=$(( $(date +%s) + ESPERA_S ))
ESTADO=""
while [ "$(date +%s)" -lt "$FIN" ]; do
  ESTADO="$(docker inspect prisma-backend-core --format '{{.State.Health.Status}}' 2>/dev/null || true)"
  [ "$ESTADO" = healthy ] && break
  sleep 5
done
[ "$ESTADO" = healthy ] || fallar "backend-core no quedó sano (estado: ${ESTADO:-desconocido})"

ISSUER_ANUNCIADO="$(curl -sk -m 15 -H "Host: $DOMINIO" \
  "https://127.0.0.1:$PUERTO_TUNEL/auth/realms/prisma/.well-known/openid-configuration" \
  | sed -n 's/.*"issuer":"\([^"]*\)".*/\1/p' || true)"
[ -n "$ISSUER_ANUNCIADO" ] || fallar "no se pudo leer el issuer de Keycloak por 127.0.0.1:$PUERTO_TUNEL con Host $DOMINIO (¿NGINX levantó?)"
case ",$(valor_env KEYCLOAK_TRUSTED_ISSUERS)," in
  *",$ISSUER_ANUNCIADO,"*) ;;
  *) fallar "Keycloak anuncia el issuer $ISSUER_ANUNCIADO y no está en KEYCLOAK_TRUSTED_ISSUERS: la API respondería 401" ;;
esac

CODIGO="$(curl -sk -o /dev/null -m 15 -w '%{http_code}' -H "Host: $DOMINIO" "https://127.0.0.1:$PUERTO_TUNEL/" || true)"
[ "$CODIGO" = 200 ] || fallar "NGINX respondió HTTP $CODIGO en 127.0.0.1:$PUERTO_TUNEL (se esperaba 200)"

echo "Listo: $ORIGEN, issuer $ISSUER_ANUNCIADO de confianza, origen local en HTTP 200"
[ "$PROD" = 1 ] || echo "AVISO: quedó desplegado SIN docker-compose.prod.yml (PROD=$PROD, entorno $ENTORNO): no es producción" >&2
echo "Entorno desplegado: $ENTORNO"
