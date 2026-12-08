#!/usr/bin/env bash
# =====================================================================
# Política de autenticación del realm "prisma": contraseñas, recuperación, bloqueo de cuenta y
# correo y usuario de cada cuenta
# ---------------------------------------------------------------------
# RF-AUTH-02 — Política de contraseñas: 12 caracteres como mínimo, con mayúscula, minúscula, número
#   y símbolo; distinta del usuario y del email; sin repetir las últimas 5 (incluida la actual); sin
#   vencimiento periódico. Reemplaza la política de contraseñas completa del realm. Solo se exige a
#   las contraseñas NUEVAS: las existentes siguen sirviendo hasta el próximo cambio y nadie queda
#   obligado a cambiarla. El historial se empieza a guardar desde que la política está aplicada.
#   Los mismos valores están en backend-core (PasswordPolicy.java) y en el frontend
#   (utils/password.ts): no son configurables por variable para que no se desalineen.
#   realm-prisma.json trae la misma política para los entornos nuevos; ahí la cuenta semilla se
#   importa con la clave inicial propia de la instalación (KEYCLOAK_SEED_ADMIN_PASSWORD, ver
#   scripts/ensure-seed-password.sh) y obligada a cambiarla en el primer ingreso.
#
# RF-AUTH-05 (PRI-230) — Vigencia del enlace de "¿Olvidaste tu contraseña?": 30 minutos.
#   Por defecto Keycloak lo deja en 5 minutos. Se fijan los dos ajustes que pueden aplicar:
#   el general de acciones iniciadas por el usuario (actionTokenGeneratedByUserLifespan) y el
#   específico de la recuperación (atributo actionTokenGeneratedByUserLifespan.reset-credentials).
#
# RF-AUTH-08 (PRI-233) — Bloqueo de cuenta: 10 intentos fallidos consecutivos en 15 minutos y
#   bloqueo de 15 minutos.
#     failureFactor       = 10   intentos fallidos que bloquean
#     maxDeltaTimeSeconds = 900  ventana en que se cuentan (15 min)
#     waitIncrementSeconds = maxFailureWaitSeconds = 900
#       En Keycloak la espera crece en múltiplos de waitIncrementSeconds hasta el máximo: con los
#       dos iguales el bloqueo es siempre de 900 s (15 min), sin espera progresiva.
#   NO se tocan minimumQuickLoginWaitSeconds / quickLoginCheckMilliSeconds (acceso rápido): dos
#   fallos con menos de 1 s de diferencia bloquean 60 s antes de llegar a los 10 intentos. Se dejó
#   así a propósito; --status los muestra para tenerlos presentes.
#
# Correo y nombre de usuario: solo los cambia un administrador (desde PRISMA o la consola de
#   administración de Keycloak). La persona los ve pero no los edita desde la consola de cuenta ni
#   desde «actualizar perfil»: se quita "user" de los permisos de edición de username y email en el
#   perfil de usuario del realm, sin tocar el resto del perfil. editUsernameAllowed queda en true:
#   con false Keycloak rechaza también el cambio de correo que hace backend-core a pedido de un
#   administrador.
#
# Ojo con el límite de Nginx (RNF-07): infra/nginx/conf.d/prisma-locations.inc deja pasar 5 POST de
# login por minuto por IP (burst=2). Los intentos que Nginx rechaza no llegan a Keycloak y no
# cuentan para el bloqueo: para llegar a 10 hay que espaciarlos (~12 s entre intentos).
#
# Uso (idempotente, se puede correr las veces que haga falta):
#   scripts/keycloak/apply-auth-policy.sh            # aplica la política y muestra el estado
#   scripts/keycloak/apply-auth-policy.sh --status   # solo muestra los valores vigentes
#   scripts/keycloak/apply-auth-policy.sh --check    # como --status, pero sale con 1 si difiere
#
# Requisitos: contenedor de Keycloak levantado y KEYCLOAK_ADMIN / KEYCLOAK_ADMIN_PASSWORD en .env
# o en el entorno. Variables opcionales: REALM (prisma), KEYCLOAK_CONTAINER (prisma-keycloak),
# RESET_LINK_LIFESPAN_SECONDS (1800), LOCKOUT_FAILURES (10), LOCKOUT_WINDOW_SECONDS (900),
# LOCKOUT_DURATION_SECONDS (900).
#
# SMTP del sistema (opcional): SMTP_HOST, SMTP_PORT (587), SMTP_FROM, SMTP_FROM_NAME, SMTP_USER,
# SMTP_PASSWORD, SMTP_STARTTLS (true), SMTP_SSL (false). Ver .env.example.
#
# Nota: --import-realm solo importa realm-prisma.json la PRIMERA vez que se crea el realm. Esos
# mismos valores están en el JSON para los entornos nuevos; en los que ya existen hay que correr
# este script.
# =====================================================================
set -euo pipefail

# Git Bash en Windows convierte rutas tipo /opt/... en argumentos de docker exec.
export MSYS_NO_PATHCONV=1

REALM="${REALM:-prisma}"
KC_CONTAINER="${KEYCLOAK_CONTAINER:-prisma-keycloak}"
RESET_LINK_LIFESPAN="${RESET_LINK_LIFESPAN_SECONDS:-1800}"
LOCKOUT_FAILURES="${LOCKOUT_FAILURES:-10}"
LOCKOUT_WINDOW="${LOCKOUT_WINDOW_SECONDS:-900}"
LOCKOUT_DURATION="${LOCKOUT_DURATION_SECONDS:-900}"
RESET_ATTR="actionTokenGeneratedByUserLifespan.reset-credentials"
PASSWORD_POLICY="length(12) and upperCase(1) and lowerCase(1) and digits(1) and specialChars(1) and notUsername(undefined) and notEmail(undefined) and passwordHistory(5)"

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
if [ -f "$ROOT_DIR/.env" ]; then
  # Solo se leen las variables que hacen falta (.env no siempre es "sourceable").
  : "${KEYCLOAK_ADMIN:=$(grep -E '^KEYCLOAK_ADMIN=' "$ROOT_DIR/.env" | head -1 | cut -d= -f2- | tr -d '"\r')}"
  : "${KEYCLOAK_ADMIN_PASSWORD:=$(grep -E '^KEYCLOAK_ADMIN_PASSWORD=' "$ROOT_DIR/.env" | head -1 | cut -d= -f2- | tr -d '"\r')}"
  for v in SMTP_HOST SMTP_PORT SMTP_FROM SMTP_FROM_NAME SMTP_USER SMTP_PASSWORD SMTP_STARTTLS SMTP_SSL; do
    if [ -z "${!v:-}" ]; then
      val="$(grep -E "^${v}=" "$ROOT_DIR/.env" | head -1 | cut -d= -f2- | tr -d '"\r' || true)"
      [ -n "$val" ] && export "$v=$val"
    fi
  done
fi
: "${KEYCLOAK_ADMIN:?Falta KEYCLOAK_ADMIN (en .env o en el entorno)}"
: "${KEYCLOAK_ADMIN_PASSWORD:?Falta KEYCLOAK_ADMIN_PASSWORD (en .env o en el entorno)}"

kcadm() { docker exec "$KC_CONTAINER" /opt/keycloak/bin/kcadm.sh "$@"; }

login() {
  if ! docker ps --format '{{.Names}}' | grep -qx "$KC_CONTAINER"; then
    echo "❌ El contenedor $KC_CONTAINER no está corriendo." >&2; exit 1
  fi
  if kcadm config credentials --server http://localhost:8080/auth --realm master \
    --user "$KEYCLOAK_ADMIN" --password "$KEYCLOAK_ADMIN_PASSWORD" >/dev/null 2>&1; then
    return 0
  fi
  docker exec "$KC_CONTAINER" sh -c 'keytool -importcert -noprompt -alias prisma-internal-ca -file /opt/keycloak/conf/tls/ca.crt -keystore /tmp/kcadm-truststore.p12 -storetype PKCS12 -storepass changeit >/dev/null 2>&1 || true'
  kcadm config credentials --server https://localhost:8443/auth --truststore /tmp/kcadm-truststore.p12 --trustpass changeit \
    --realm master --user "$KEYCLOAK_ADMIN" --password "$KEYCLOAK_ADMIN_PASSWORD" >/dev/null
}

# Valor de un campo del JSON de `kcadm get`: busca la clave exacta y devuelve su valor sin comillas.
json_value() {  # json clave
  printf '%s\n' "$1" | grep -F "\"$2\"" | head -1 | sed -E 's/^[^:]*:[[:space:]]*//; s/[",[:space:]]//g'
}

# Para recorrer el JSON de `kcadm get users/profile` línea por línea (el host no tiene por qué tener
# jq): recuerda a qué atributo pertenece cada bloque por su "name".
AWK_ATTRIBUTE='/"name"[[:space:]]*:/ { name = $0; sub(/.*"name"[[:space:]]*:[[:space:]]*"/, "", name); sub(/".*/, "", name) }'

# Quiénes pueden editar un atributo del perfil de usuario, p. ej. "admin,user".
profile_editors() {  # json atributo
  printf '%s\n' "$1" | awk -v wanted="$2" "$AWK_ATTRIBUTE"'
    name == wanted && /"edit"[[:space:]]*:/ { sub(/^[^[]*\[/, ""); sub(/\].*/, ""); gsub(/[" ]/, ""); editors = $0 }
    END { print editors }'
}

# Deja username y email editables solo por administradores; el resto del perfil queda igual.
lock_identity() {
  local profile
  profile="$(kcadm get users/profile -r "$REALM")"
  printf '%s\n' "$profile" | awk "$AWK_ATTRIBUTE"'
    (name == "username" || name == "email") && /"edit"[[:space:]]*:/ { sub(/\[[^]]*\]/, "[ \"admin\" ]") }
    { print }' |
    docker exec -i "$KC_CONTAINER" /opt/keycloak/bin/kcadm.sh update users/profile -r "$REALM" -f -
  profile="$(kcadm get users/profile -r "$REALM")"
  if [ "$(profile_editors "$profile" email)" != admin ] || [ "$(profile_editors "$profile" username)" != admin ]; then
    echo "❌ No se pudo restringir la edición del correo y el usuario en el realm '$REALM'." >&2
    exit 1
  fi
}

# passwordPolicy tal cual (json_value no sirve: le quitaría los espacios entre las reglas).
password_policy_of() {  # json
  printf '%s\n' "$1" | grep -F '"passwordPolicy"' | head -1 | sed -E 's/^[^:]*:[[:space:]]*"//; s/",?[[:space:]]*$//' || true
}

# Una regla por línea.
policy_rules() {  # política
  printf '%s\n' "$1" | sed 's/ and /\n/g' | grep -v '^[[:space:]]*$' || true
}

DRIFT=0
row() {  # etiqueta clave-actual valor-esperado
  local mark="✅"
  if [ "$2" != "$3" ]; then mark="❌"; DRIFT=1; fi
  printf '  %s %-52s vigente=%-6s esperado=%s\n' "$mark" "$1" "${2:-(sin valor)}" "$3"
}

show_password_policy() {  # json del realm
  local current rule found
  current="$(password_policy_of "$1")"
  echo "Contraseñas (RF-AUTH-02):"
  while IFS= read -r rule; do
    if policy_rules "$current" | grep -qxF "$rule"; then found="$rule"; else found="no"; fi
    row "Regla $rule" "$found" "$rule"
  done < <(policy_rules "$PASSWORD_POLICY")
  # Cualquier otra regla es una diferencia: p.ej. forceExpiredPasswordChange sería un vencimiento.
  while IFS= read -r rule; do
    if ! policy_rules "$PASSWORD_POLICY" | grep -qxF "$rule"; then
      row "Regla no prevista" "$rule" "(ninguna)"
    fi
  done < <(policy_rules "$current")
}

show_status() {
  local realm profile
  # Se lee el realm completo: con --fields, kcadm muestra los objetos anidados (attributes) vacíos
  # aunque tengan valores.
  realm="$(kcadm get "realms/$REALM")"
  echo "Realm '$REALM':"
  show_password_policy "$realm"
  echo "Recuperación de contraseña (RF-AUTH-05):"
  row "Vigencia del enlace, general (s)" "$(json_value "$realm" actionTokenGeneratedByUserLifespan)" "$RESET_LINK_LIFESPAN"
  row "Vigencia del enlace, recuperación (s)" "$(json_value "$realm" "$RESET_ATTR")" "$RESET_LINK_LIFESPAN"
  echo "Bloqueo de cuenta (RF-AUTH-08):"
  row "Protección contra fuerza bruta" "$(json_value "$realm" bruteForceProtected)" "true"
  row "Bloqueo permanente" "$(json_value "$realm" permanentLockout)" "false"
  row "Intentos fallidos que bloquean" "$(json_value "$realm" failureFactor)" "$LOCKOUT_FAILURES"
  row "Ventana en que se cuentan (s)" "$(json_value "$realm" maxDeltaTimeSeconds)" "$LOCKOUT_WINDOW"
  row "Incremento de espera (s)" "$(json_value "$realm" waitIncrementSeconds)" "$LOCKOUT_DURATION"
  row "Espera máxima (s)" "$(json_value "$realm" maxFailureWaitSeconds)" "$LOCKOUT_DURATION"
  # Tema de login con el texto del error que explica el bloqueo (infra/keycloak/themes/prisma/login).
  row "Tema de login (texto del error de bloqueo)" "$(json_value "$realm" loginTheme)" "prisma"
  profile="$(kcadm get users/profile -r "$REALM")"
  echo "Correo y usuario de cada cuenta:"
  row "Quién edita el correo" "$(profile_editors "$profile" email)" "admin"
  row "Quién edita el nombre de usuario" "$(profile_editors "$profile" username)" "admin"
  row "Cambio de usuario permitido (a administradores)" "$(json_value "$realm" editUsernameAllowed)" "true"
  echo "Acceso rápido (no se modifica):"
  printf '  ℹ️  minimumQuickLoginWaitSeconds=%s quickLoginCheckMilliSeconds=%s\n' \
    "$(json_value "$realm" minimumQuickLoginWaitSeconds)" "$(json_value "$realm" quickLoginCheckMilliSeconds)"
}

apply_policy() {
  local previous
  previous="$(password_policy_of "$(kcadm get "realms/$REALM")")"
  echo "ℹ️  Política de contraseñas anterior: ${previous:-(ninguna)}"
  # kcadm update con -s hace merge con el realm actual: no pisa el resto de los atributos.
  kcadm update "realms/$REALM" \
    -s "passwordPolicy=$PASSWORD_POLICY" \
    -s "actionTokenGeneratedByUserLifespan=$RESET_LINK_LIFESPAN" \
    -s "attributes.\"$RESET_ATTR\"=$RESET_LINK_LIFESPAN" \
    -s bruteForceProtected=true \
    -s permanentLockout=false \
    -s "failureFactor=$LOCKOUT_FAILURES" \
    -s "maxDeltaTimeSeconds=$LOCKOUT_WINDOW" \
    -s "waitIncrementSeconds=$LOCKOUT_DURATION" \
    -s "maxFailureWaitSeconds=$LOCKOUT_DURATION" \
    -s loginTheme=prisma \
    -s editUsernameAllowed=true \
    -s internationalizationEnabled=true \
    -s 'supportedLocales=["es"]' \
    -s defaultLocale=es
  echo "✅ Política aplicada al realm '$REALM'."
}

# Cuenta de correo propia del sistema (no un buzón de usuario): el SMTP del realm sale de SMTP_*
# (.env). Sin SMTP_HOST no se toca la configuración que ya tenga el realm. El service account
# prisma-backend recibe como email la dirección del sistema: el "correo de prueba" de Keycloak
# (testSMTPConnection) se envía al email del usuario autenticado, es decir, a esa cuenta.
apply_smtp() {
  if [ -z "${SMTP_HOST:-}" ] || [ -z "${SMTP_FROM:-}" ]; then
    echo "ℹ️  SMTP_HOST/SMTP_FROM sin definir: no se modifica el SMTP del realm."
    return 0
  fi
  local args=(-s "smtpServer.host=$SMTP_HOST" -s "smtpServer.port=${SMTP_PORT:-587}"
    -s "smtpServer.from=$SMTP_FROM" -s "smtpServer.starttls=${SMTP_STARTTLS:-true}"
    -s "smtpServer.ssl=${SMTP_SSL:-false}")
  [ -n "${SMTP_FROM_NAME:-}" ] && args+=(-s "smtpServer.fromDisplayName=$SMTP_FROM_NAME")
  if [ -n "${SMTP_USER:-}" ]; then
    args+=(-s smtpServer.auth=true -s "smtpServer.user=$SMTP_USER" -s "smtpServer.password=${SMTP_PASSWORD:-}")
  else
    args+=(-s smtpServer.auth=false)
  fi
  kcadm update "realms/$REALM" "${args[@]}"
  local sa
  sa="$(kcadm get users -r "$REALM" -q username=service-account-prisma-backend --fields id --format csv --noquotes | head -n1 | tr -d '\r')"
  if [ -n "$sa" ]; then
    kcadm update "users/$sa" -r "$REALM" -s "email=$SMTP_FROM" -s emailVerified=true
  fi
  echo "✅ SMTP del sistema aplicado ($SMTP_FROM vía $SMTP_HOST)."
}

MODE="${1:-apply}"
case "$MODE" in
  apply|--apply)    login; lock_identity; apply_policy; apply_smtp; show_status ;;
  --status)         login; show_status ;;
  --check)          login; show_status; if [ "$DRIFT" -ne 0 ]; then echo "❌ La política vigente difiere de la esperada."; exit 1; fi ;;
  -h|--help)        sed -n '2,/^# =====/p' "$0" | sed '$d' | sed 's/^# \{0,1\}//' ;;
  *) echo "Opción desconocida: $MODE (usar --status, --check o sin argumentos)" >&2; exit 2 ;;
esac
