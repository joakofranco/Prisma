#!/usr/bin/env bash
# =====================================================================
# Diferencias entre los roles de Keycloak y los guardados en PRISMA (SOLO LECTURA)
# ---------------------------------------------------------------------
# backend-core concede únicamente los roles que están A LA VEZ en el token (Keycloak) y guardados en
# prisma.user_roles, y no deja pasar a las cuentas sin ficha o con la ficha deshabilitada (ver
# docs/SECURITY.md, "Permisos de la sesión"). Un rol asignado solo en la consola de Keycloak deja de
# valer: este script lista esos casos para resolverlos ANTES de desplegar. No modifica el realm ni la
# base.
#
# Uso:
#   scripts/keycloak/list-role-differences.sh
#
# Salida: 0 = nadie pierde permisos; 1 = hay cuentas que pierden roles o el acceso; 2 = no se pudo
# comprobar.
#
# Requisitos: contenedores de Keycloak y PostgreSQL levantados. No lee .env ni pide secretos: entra a
# Keycloak con las variables de administrador que ya tiene el propio contenedor. Si la contraseña del
# administrador se cambió después de la instalación, exportar PRISMA_KC_USER y PRISMA_KC_PASSWORD.
# Variables opcionales: REALM (prisma), KEYCLOAK_CONTAINER (prisma-keycloak),
# POSTGRES_CONTAINER (prisma-postgres).
# =====================================================================
set -euo pipefail

# Git Bash en Windows convierte rutas tipo /opt/... en argumentos de docker exec.
export MSYS_NO_PATHCONV=1

REALM="${REALM:-prisma}"
KC_CONTAINER="${KEYCLOAK_CONTAINER:-prisma-keycloak}"
PG_CONTAINER="${POSTGRES_CONTAINER:-prisma-postgres}"

fail() { echo "❌ $*" >&2; exit 2; }

[[ "$REALM" =~ ^[A-Za-z0-9._-]+$ ]] || fail "Nombre de realm no válido: $REALM"
for c in "$KC_CONTAINER" "$PG_CONTAINER"; do
  docker ps --format '{{.Names}}' | grep -x "$c" >/dev/null || fail "El contenedor $c no está corriendo."
done

kcadm() { docker exec "$KC_CONTAINER" /opt/keycloak/bin/kcadm.sh "$@"; }

# Las credenciales no salen del contenedor ni se imprimen.
docker exec -e PRISMA_KC_USER -e PRISMA_KC_PASSWORD "$KC_CONTAINER" sh -c '
  user="${PRISMA_KC_USER:-${KEYCLOAK_ADMIN:-${KC_BOOTSTRAP_ADMIN_USERNAME:-}}}"
  password="${PRISMA_KC_PASSWORD:-${KEYCLOAK_ADMIN_PASSWORD:-${KC_BOOTSTRAP_ADMIN_PASSWORD:-}}}"
  kcadm=/opt/keycloak/bin/kcadm.sh
  $kcadm config credentials --server http://localhost:8080/auth --realm master \
    --user "$user" --password "$password" >/dev/null 2>&1 && exit 0
  keytool -importcert -noprompt -alias prisma-internal-ca -file /opt/keycloak/conf/tls/ca.crt \
    -keystore /tmp/kcadm-truststore.p12 -storetype PKCS12 -storepass changeit >/dev/null 2>&1
  $kcadm config credentials --server https://localhost:8443/auth \
    --truststore /tmp/kcadm-truststore.p12 --trustpass changeit \
    --realm master --user "$user" --password "$password" >/dev/null 2>&1
' || fail "No se pudo iniciar sesión en Keycloak (¿PRISMA_KC_USER y PRISMA_KC_PASSWORD?)."

# Fichas: F|keycloak_id|correo|habilitada|roles
records="$(docker exec "$PG_CONTAINER" sh -c '
  PGOPTIONS="-c default_transaction_read_only=on" \
  psql -X -q -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" -At -F "|" -c "
    SELECT '\''F'\'', coalesce(u.keycloak_id::text, '\'''\''), u.email, u.enabled,
           coalesce(string_agg(r.role::text, '\'' '\'' ORDER BY r.role::text), '\'''\'')
      FROM prisma.users u LEFT JOIN prisma.user_roles r ON r.user_id = u.id
     GROUP BY u.id ORDER BY u.email"
')" || fail "No se pudieron leer las fichas de la base."

# Cuentas: C|id|correo|verificado|habilitada
accounts="$(kcadm get users -r "$REALM" -q max=100000 --format csv --noquotes \
  --fields id,email,emailVerified,enabled)" || fail "No se pudieron listar las cuentas de Keycloak."
accounts="$(printf '%s\n' "$accounts" | tr -d '\r' | awk -F, 'NF >= 4 { print "C|" $1 "|" $2 "|" $3 "|" $4 }')"
[ -n "$accounts" ] || fail "Keycloak no devolvió ninguna cuenta en el realm $REALM."

# Roles efectivos de cada cuenta (directos, compuestos y heredados de grupos), que son los que viajan
# en el token. R|id|rol
roles="$(printf '%s\n' "$accounts" | cut -d'|' -f2 |
  docker exec -i -e REALM="$REALM" "$KC_CONTAINER" sh -c '
    while read -r id; do
      echo "@$id"
      /opt/keycloak/bin/kcadm.sh get "users/$id/role-mappings/realm/composite" -r "$REALM" \
        --fields name --format csv --noquotes </dev/null || exit 1
    done')" || fail "No se pudieron leer los roles de las cuentas de Keycloak."
roles="$(printf '%s\n' "$roles" | tr -d '\r' | awk '/^@/ { id = substr($0, 2); next } NF { print "R|" id "|" $0 }')"

printf '%s\n%s\n%s\n' "$records" "$accounts" "$roles" | tr -d '\r' | awk -F'|' '
  BEGIN { split("PRISMA_ADMIN ORG_RESPONSIBLE INTERNAL_EVALUATOR AUDITOR VIEWER", list, " ")
          for (i in list) prisma[list[i]] = 1 }
  $1 == "F" { n++; key[n] = $2; mail[n] = $3; on[n] = ($4 == "t"); stored[n] = $5
              if ($2 != "") { linked[$2]++; byid[$2] = n } else bymail[$3] = n }
  $1 == "C" { c++; cid[c] = $2; cmail[c] = $3; verified[c] = ($4 == "true"); con[c] = ($5 == "true") }
  $1 == "R" && ($3 in prisma) { has[$2, $3] = 1; kroles[$2] = kroles[$2] " " $3 }
  function lose(text) { losses[++nl] = text }
  function note(text) { notes[++nn] = text }
  END {
    for (i = 1; i <= c; i++) {
      id = cid[i]; who = (cmail[i] == "" ? id : cmail[i]); r = 0
      if (linked[id] > 1) { if (con[i]) lose(who ": cuenta vinculada a varias fichas, no resuelve ninguna"); continue }
      if (id in byid) r = byid[id]
      else if (verified[i] && (cmail[i] in bymail) && on[bymail[cmail[i]]]) r = bymail[cmail[i]]
      if (r) seen[r] = 1
      if (!con[i]) continue
      if (!r) { if (kroles[id] != "") lose(who ": sin ficha que le corresponda, pierde el acceso (roles en Keycloak:" kroles[id] ")"); continue }
      if (!on[r]) { lose(who ": ficha deshabilitada con la cuenta de Keycloak habilitada, pierde el acceso"); continue }
      split("", mine); m = split(stored[r], s, " ")
      for (j = 1; j <= m; j++) mine[s[j]] = 1
      for (name in prisma) {
        if (((id, name) in has) && !(name in mine)) lose(who ": " name " está en Keycloak y no en la ficha, deja de valer")
        if ((name in mine) && !((id, name) in has)) note(who ": " name " está en la ficha y no en Keycloak, no concede nada")
      }
    }
    for (i = 1; i <= n; i++)
      if (!(i in seen) && on[i]) note(mail[i] ": ficha habilitada sin una cuenta de Keycloak que la alcance")
    printf "Cuentas de Keycloak: %d. Fichas de PRISMA: %d.\n\n", c, n
    print "Pierden roles o el acceso al desplegar: " nl + 0
    for (i = 1; i <= nl; i++) print "  - " losses[i]
    print "\nOtras diferencias, sin cambio de permisos: " nn + 0
    for (i = 1; i <= nn; i++) print "  - " notes[i]
    exit (nl > 0 ? 1 : 0)
  }'
