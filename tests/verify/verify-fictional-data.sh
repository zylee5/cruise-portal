#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."

# Fictional credentials apply only to this disposable verification project.
set -a
source tests/verify/test.env
set +a
export COMPOSE_PROJECT_NAME=cruise-portal-f04-verification
compose=(docker compose --env-file tests/verify/test.env -p "$COMPOSE_PROJECT_NAME"
  -f compose.yaml -f tests/verify/compose.verify.yaml --profile test)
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
  if grep -Eq "fixtures/|F04__fictional|FoundationTests|cruiseportal/demo/|DemoSeeder" /tmp/jar-entries; then
    echo "ERROR: Runtime artifact contains test fixtures or tests" >&2
    exit 1
  fi
  grep -q BOOT-INF/classes/db/migration/V2__create_voyage_and_passenger_foundation.sql /tmp/jar-entries
'

# Invoke the demo seeder against the isolated local Compose database (F-10 contract, Decision 10).
"${compose[@]}" build demo-seeder
counts() {
  query "SELECT (SELECT count(*) FROM staff_account) || '/' || (SELECT count(*) FROM passenger_passenger) || '/' ||
    (SELECT count(*) FROM dining_session) || '/' || (SELECT count(*) FROM dining_reservation)"
}
DEMO_DATA_CONFIRM=RESET bash tools/local/load-demo-data.sh >"$artifact/seed.log"
grep -q '^Seeded ' "$artifact/seed.log"
first=$(counts)
[[ "$(query "SELECT string_agg(staff_id, ',' ORDER BY staff_id) FROM staff_account WHERE staff_id <= 'STAFF-000006'")" \
  == STAFF-000001,STAFF-000002,STAFF-000003,STAFF-000004,STAFF-000005,STAFF-000006 ]]
# A second run replaces the data with the same counts and the same published Staff IDs.
DEMO_DATA_CONFIRM=RESET bash tools/local/load-demo-data.sh >"$artifact/reseed.log"
[[ "$(counts)" == "$first" ]]
[[ "$(query "SELECT count(*) FROM staff_account WHERE staff_id = 'STAFF-000001'")" == 1 ]]
if grep -Eq 'RoyalMariner-|[0-9]{6}' "$artifact/seed.log" "$artifact/reseed.log"; then
  echo 'ERROR: The seeder output contains a password or a PIN' >&2
  exit 1
fi
if bash tools/local/load-demo-data.sh </dev/null >"$artifact/unconfirmed.log" 2>&1; then
  echo 'ERROR: The loader ran without confirmation' >&2
  exit 1
fi
if DEMO_DATA_CONFIRM=RESET bash tools/local/load-demo-data.sh external-database >"$artifact/argument.log" 2>&1; then
  echo 'ERROR: The loader accepted an argument' >&2
  exit 1
fi
grep -q 'accepts no arguments' "$artifact/argument.log"
echo 'PASS: empty startup, runtime exclusion of fixtures and the seeder, demo seeding, repeat seeding, no secrets in output, and confirmation and argument refusal'
