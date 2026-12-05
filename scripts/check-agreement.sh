#!/usr/bin/env bash
# Avisa de forma visible si los términos de uso y la política de privacidad que trae el repositorio
# no son la versión definitiva: estado distinto de «aprobado» o campos [POR COMPLETAR]. Lo llaman los
# despliegues de producción. No corta el despliegue: termina con 0.
#
# Uso: scripts/check-agreement.sh [archivo]
set -euo pipefail

RAIZ="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ARCHIVO="${1:-$RAIZ/apps/backend-core/src/main/resources/agreement/agreement.md}"

recuadro() {
  local linea
  echo "!! ======================================================================" >&2
  for linea in "$@"; do echo "!! $linea" >&2; done
  echo "!! ======================================================================" >&2
}

if [ ! -r "$ARCHIVO" ]; then
  recuadro "ATENCIÓN: NO SE PUDO REVISAR EL TEXTO DE LOS TÉRMINOS DE USO" "Falta $ARCHIVO"
  exit 0
fi

# Valor de una clave del encabezado (entre las dos primeras líneas «---»).
encabezado() {
  tr -d '\r' < "$ARCHIVO" \
    | awk -v clave="$1" '/^---$/ { n++; next } n == 1 && index($0, clave ":") == 1 { sub(/^[^:]*:[ \t]*/, ""); gsub(/"/, ""); sub(/[ \t]+$/, ""); print; exit }'
}

VERSION="$(encabezado version)"
ESTADO="$(encabezado status)"
PENDIENTES="$({ grep -o '\[POR COMPLETAR' "$ARCHIVO" || true; } | wc -l | tr -d '[:space:]')"

if [ "$ESTADO" = aprobado ] && [ "$PENDIENTES" = 0 ]; then
  echo "Términos de uso: versión ${VERSION:-desconocida}, aprobada y sin campos pendientes"
  exit 0
fi

recuadro "ATENCIÓN: LOS TÉRMINOS DE USO Y PRIVACIDAD NO SON LA VERSIÓN DEFINITIVA" \
  "Versión ${VERSION:-desconocida}, estado «${ESTADO:-sin definir}», campos [POR COMPLETAR]: $PENDIENTES" \
  "Los usuarios de producción van a leer y aceptar ese texto." \
  "Reemplazar apps/backend-core/src/main/resources/agreement/agreement.md" \
  "por el texto aprobado, con una versión nueva, y volver a desplegar."
