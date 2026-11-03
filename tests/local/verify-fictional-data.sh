#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."

# Fictional credentials apply only to this disposable verification project.
export POSTGRES_USER=test POSTGRES_PASSWORD=disposable-test-only
export COMPOSE_PROJECT_NAME=cruise-portal-f04-verification
compose=(docker compose --env-file tests/local/test.env -p "$COMPOSE_PROJECT_NAME"
  -f compose.yaml -f tests/local/compose.verify.yaml --profile test)
artifact=$(mktemp -d)

cleanup() {
  local result=$?
  "${compose[@]}" down --volumes --remove-orphans || result=1
  rm -rf "$artifact"
  exit "$result"
}
trap 'cleanup' EXIT

query() {
  "${compose[@]}" exec -T postgres psql -X -U test -d cruise_portal -At -v ON_ERROR_STOP=1 -c "$1"
}

"${compose[@]}" build backend backend-test
"${compose[@]}" up -d --wait postgres backend
ready=false
for ((attempt=0; attempt<60; attempt++)); do
  if [[ "$(query "SELECT count(*) FROM flyway_schema_history WHERE version = '2' AND success" 2>/dev/null || true)" == 1 ]]; then
    ready=true
    break
  fi
  sleep 1
done
if [[ "$ready" != true ]]; then
  "${compose[@]}" logs --no-color backend
  echo 'ERROR: The backend did not apply the F-04 migration' >&2
  exit 1
fi
[[ "$(query 'SELECT count(*) FROM voyage_ship')" == 0 ]]
[[ "$(query 'SELECT count(*) FROM passenger_passenger')" == 0 ]]

"${compose[@]}" cp backend:/app/app.jar "$artifact/backend.jar"
"${compose[@]}" run --rm --no-deps -v "$artifact:/artifact:ro" backend-test sh -eu -c '
  jar tf /artifact/backend.jar > /tmp/jar-entries
  if grep -Eq "fixtures/|F04__fictional|FoundationTests" /tmp/jar-entries; then
    echo "ERROR: Runtime artifact contains test fixtures or tests" >&2
    exit 1
  fi
  grep -q BOOT-INF/classes/db/migration/V2__create_voyage_and_passenger_foundation.sql /tmp/jar-entries
'

# Invoke the actual loader against the isolated local Compose database.
bash tests/local/load-fictional-data.sh
[[ "$(query 'SELECT count(*) FROM passenger_passenger')" == 5 ]]
if bash tests/local/load-fictional-data.sh >"$artifact/reload.log" 2>&1; then
  echo 'ERROR: The loader accepted a nonempty dataset' >&2
  exit 1
fi
grep -q 'empty foundation dataset' "$artifact/reload.log"
[[ "$(query 'SELECT count(*) FROM passenger_passenger')" == 5 ]]
if bash tests/local/load-fictional-data.sh external-database >"$artifact/argument.log" 2>&1; then
  echo 'ERROR: The loader accepted an external database argument' >&2
  exit 1
fi
grep -q 'accepts no arguments' "$artifact/argument.log"
echo 'PASS: empty startup, runtime fixture exclusion, explicit local loading, reload refusal, and argument refusal'
