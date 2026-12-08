#!/usr/bin/env bash
#
# Starts gateway-service, unchanged, on http://localhost:8095 in front of this service, and waits until
# it answers. Local only. It keeps running in the background; its log goes to build/gateway.log.
#
# Needs:
#   - gateway-service checked out next to this repo (../gateway-service), or GATEWAY_DIR set to its folder
#   - Postgres and Keycloak up (docker compose up -d) and this service on :8085
#   - nothing else on :8095: stop the stand-in (java local/FakeGateway.java) first
#
# Settings: local/gateway.env.example, with the passwords taken from .env.
#
# To stop it, by its port:   ss -ltnp 'sport = :8095'   then   kill <pid>
#
# Usage (from the repo root):   ./local/start-gateway.sh

set -euo pipefail

PORT=8095
HEALTH_URL=http://localhost:$PORT/actuator/health
WAIT_SECONDS=120

# Run from the repo root, so .env is found wherever the script is called from
cd "$(dirname "$0")/.."
REPO_DIR=$(pwd)
LOG=$REPO_DIR/build/gateway.log
GATEWAY_DIR=${GATEWAY_DIR:-../gateway-service}

if [ ! -f .env ]; then
  echo "ERROR: .env not found. Run: cp .env.example .env  and fill in the values." >&2
  exit 1
fi
if [ ! -x "$GATEWAY_DIR/gradlew" ]; then
  echo "ERROR: gateway-service not found at $GATEWAY_DIR. Clone it there, or set GATEWAY_DIR." >&2
  exit 1
fi

# Something already on the port: the stand-in, or a gateway that is already running
if [ -n "$(ss -ltnH "sport = :$PORT")" ]; then
  echo "ERROR: something already listens on :$PORT. See it with: ss -ltnp 'sport = :$PORT'" >&2
  exit 1
fi

# .env first, then the gateway's settings, which refer to values from .env
set -a        # every variable read here is exported, so the gateway sees it
. ./.env
. ./local/gateway.env.example
set +a

# A fresh log for every start. When an earlier gateway is stopped, the Gradle run that started it writes
# "BUILD FAILED" into its log a moment later; removing the file first sends that line to the old, deleted file,
# so the check below only ever reads this start's output.
mkdir -p build
rm -f "$LOG"

# Start in the background; nohup keeps it running after this script ends
cd "$GATEWAY_DIR"
nohup ./gradlew bootRun > "$LOG" 2>&1 &
cd "$REPO_DIR"

echo "Starting gateway-service on :$PORT (log: build/gateway.log) …"
for second in $(seq 1 "$WAIT_SECONDS"); do
  STATUS=$(curl -s -o /dev/null -w '%{http_code}' "$HEALTH_URL" || true)
  if [ "$STATUS" = "200" ]; then
    echo "Gateway up on http://localhost:$PORT after ${second}s"
    exit 0
  fi
  if grep -q -e 'APPLICATION FAILED TO START' -e 'BUILD FAILED' "$LOG"; then
    echo "ERROR: gateway did not start. Last lines of build/gateway.log:" >&2
    tail -n 30 "$LOG" >&2
    exit 1
  fi
  sleep 1
done

echo "ERROR: gateway did not answer within ${WAIT_SECONDS}s. See build/gateway.log" >&2
exit 1
