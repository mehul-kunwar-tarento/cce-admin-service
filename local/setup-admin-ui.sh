#!/usr/bin/env bash
#
# Adds what the admin console (cce-admin-ui) needs to a Keycloak that is already running:
#   1. the browser client "cce-admin-ui", if it does not exist yet
#   2. the realm's mail settings, so emails (password reset) go to Mailpit
#
# Keycloak reads local/keycloak/cce-realm-local.json only when the realm is new. This script
# copies the same two parts from that file into an existing realm, so local users and roles are
# kept. Not needed after a reset (docker compose down -v): the realm file then has both.
#
# Safe to re-run: an existing client is left as it is; the mail settings are set again, which
# changes nothing if they are already the same.
#
# Usage (from the repo root):   ./local/setup-admin-ui.sh

set -euo pipefail

CONTAINER=cce-admin-keycloak
REALM=cce
CLIENT_ID=cce-admin-ui
REALM_FILE=local/keycloak/cce-realm-local.json

# Run from the repo root, so .env and the realm file are found wherever the script is called from
cd "$(dirname "$0")/.."

# 1. Read the Keycloak admin login from .env
if [ ! -f .env ]; then
  echo "ERROR: .env not found. Run: cp .env.example .env  and fill in the values." >&2
  exit 1
fi
set -a        # every variable read from .env is exported
. ./.env
set +a

if [ -z "${KEYCLOAK_ADMIN_PASSWORD:-}" ]; then
  echo "ERROR: KEYCLOAK_ADMIN_PASSWORD is empty in .env" >&2
  exit 1
fi

# 2. Keycloak must be up and healthy
HEALTH=$(docker inspect -f '{{.State.Health.Status}}' "$CONTAINER" 2>/dev/null || echo "not running")
if [ "$HEALTH" != "healthy" ]; then
  echo "ERROR: Keycloak container is '$HEALTH'. Run: docker compose up -d  and wait until it is healthy." >&2
  exit 1
fi

# kcadm.sh runs inside the Keycloak container; it keeps its login in /tmp/kcadm.config there.
# kcadm_from_stdin is the same, for commands that read a JSON body from stdin (-f -).
kcadm() {
  docker exec "$CONTAINER" /opt/keycloak/bin/kcadm.sh "$@" --config /tmp/kcadm.config
}
kcadm_from_stdin() {
  docker exec -i "$CONTAINER" /opt/keycloak/bin/kcadm.sh "$@" --config /tmp/kcadm.config
}

# 3. Log kcadm in as the Keycloak admin (master realm)
kcadm config credentials \
  --server http://localhost:8080 \
  --realm master \
  --user "$KEYCLOAK_ADMIN_USER" \
  --password "$KEYCLOAK_ADMIN_PASSWORD" > /dev/null

# 4. Create the client only if it does not exist yet, with the settings from the realm file
EXISTING_ID=$(kcadm get clients -r "$REALM" -q clientId="$CLIENT_ID" --fields id --format csv --noquotes)

if [ -z "$EXISTING_ID" ]; then
  jq ".clients[] | select(.clientId == \"$CLIENT_ID\")" "$REALM_FILE" \
    | kcadm_from_stdin create clients -r "$REALM" -f - > /dev/null
  echo "Created client $CLIENT_ID"
else
  echo "Client $CLIENT_ID already exists (id $EXISTING_ID), not creating it again"
fi

# 5. Set the realm's mail settings from the realm file
jq '{smtpServer}' "$REALM_FILE" | kcadm_from_stdin update "realms/$REALM" -f -
echo "Mail settings set: emails go to Mailpit (read them at http://localhost:8025)"
