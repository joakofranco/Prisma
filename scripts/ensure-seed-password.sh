#!/usr/bin/env bash
# =====================================================================
# Clave inicial propia de cada instalación para la cuenta semilla (admin@prisma.local)
# ---------------------------------------------------------------------
# Si KEYCLOAK_SEED_ADMIN_PASSWORD está vacía en el .env, genera una al azar que cumple la política
# de contraseñas (RF-AUTH-02) y la guarda ahí. No la muestra: se lee del .env del equipo.
# Keycloak la usa solo al importar el realm por primera vez y obliga a cambiarla en el primer
# ingreso; en un entorno cuyo realm ya existe, la contraseña de la cuenta no cambia.
# Es idempotente: un valor ya definido (en el .env o en el entorno) se respeta.
#
# Uso: bash scripts/ensure-seed-password.sh        (ENV_FILE=/ruta/.env para otro archivo)
# =====================================================================
set -euo pipefail
export LC_ALL=C

cd "$(dirname "$0")/.."

ENV_FILE="${ENV_FILE:-.env}"
CLAVE=KEYCLOAK_SEED_ADMIN_PASSWORD

# docker compose da prioridad a la variable del entorno sobre la del .env.
if [ -n "${KEYCLOAK_SEED_ADMIN_PASSWORD:-}" ]; then
  echo "Cuenta semilla: $CLAVE ya está definida en el entorno; no se toca $ENV_FILE."
  exit 0
fi

if [ ! -f "$ENV_FILE" ]; then
  echo "ERROR: no existe $ENV_FILE (copiar .env.example y completarlo)" >&2
  exit 1
fi

actual="$(grep -E "^$CLAVE=" "$ENV_FILE" | tail -1 || true)"
actual="${actual#*=}"
actual="${actual%$'\r'}"
actual="${actual%%[[:space:]]#*}"
actual="${actual//[[:space:]\"\']/}"
case "$actual" in
  "" | \#* | [Cc][Hh][Aa][Nn][Gg][Ee]_[Mm][Ee]*) ;;
  *) exit 0 ;;
esac

aleatorio() {
  local largo="$1" valor=""
  while [ "${#valor}" -lt "$largo" ]; do
    if command -v openssl >/dev/null 2>&1; then
      valor="$valor$(openssl rand -base64 48 | tr -dc 'A-Za-z0-9')"
    else
      valor="$valor$(head -c 64 /dev/urandom | base64 | tr -dc 'A-Za-z0-9')"
    fi
  done
  printf '%s' "${valor:0:$largo}"
}

# Mayúscula, minúscula y dígito en la parte al azar; los guiones aportan el símbolo.
while :; do
  azar="$(aleatorio 24)"
  [[ "$azar" =~ [A-Z] && "$azar" =~ [a-z] && "$azar" =~ [0-9] ]] && break
done
nueva="${azar:0:6}-${azar:6:6}-${azar:12:6}-${azar:18:6}"

tmp="$ENV_FILE.tmp.$$"
cp -p "$ENV_FILE" "$tmp"
: > "$tmp"
hecho=0
while IFS= read -r linea || [ -n "$linea" ]; do
  if [ "${linea#"$CLAVE="}" != "$linea" ]; then
    # Todas las apariciones: compose se queda con la última.
    printf '%s=%s\n' "$CLAVE" "$nueva" >> "$tmp"
    hecho=1
  else
    printf '%s\n' "$linea" >> "$tmp"
  fi
done < "$ENV_FILE"
if [ "$hecho" = 0 ]; then
  printf '\n# Clave inicial de admin@prisma.local (solo se usa al importar el realm por primera vez).\n%s=%s\n' \
    "$CLAVE" "$nueva" >> "$tmp"
fi
chmod 600 "$tmp" 2>/dev/null || true
mv "$tmp" "$ENV_FILE"

echo "Cuenta semilla: se generó su clave inicial y quedó en $CLAVE de $ENV_FILE (no se muestra)."
echo "  Sirve para el primer ingreso de admin@prisma.local en una instalación nueva, donde Keycloak"
echo "  obliga a cambiarla. Si el realm ya existía, la contraseña de la cuenta no cambia."
