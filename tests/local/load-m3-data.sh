#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
if (( $# != 0 )); then
  echo 'ERROR: This loader accepts no arguments. Use the local Compose database.' >&2
  exit 1
fi
env_options=()
if [[ "${M3_FIXTURE_DISPOSABLE_VERIFY:-false}" == true && "${COMPOSE_PROJECT_NAME:-}" == cruise-portal-ci ]]; then
  env_options=(--env-file tests/local/test.env)
fi
umask 077
mkdir -p .local
# The existing staff loader supplies the database connection and protected identity keys.
# Only the Java tool writes credentials. Container output never contains generated values.
docker compose ${env_options[@]+"${env_options[@]}"} --project-directory "$PWD" -f "$PWD/compose.yaml" \
  -p "${COMPOSE_PROJECT_NAME:-cruise-portal}" build staff-loader >/dev/null 2>&1
docker compose ${env_options[@]+"${env_options[@]}"} --project-directory "$PWD" -f "$PWD/compose.yaml" \
  -p "${COMPOSE_PROJECT_NAME:-cruise-portal}" run --rm --no-deps -T \
  -e PASSENGER_PIN_LOOKUP_KEY_FILE=/run/secrets/passenger-pin-lookup.key \
  -v "$PWD/.local:/m3" staff-loader sh -ec \
  'mvn -q test-compile dependency:build-classpath -Dmdep.outputFile=/tmp/m3-classpath >/dev/null 2>&1; exec java -cp "target/test-classes:target/classes:$(cat /tmp/m3-classpath)" com.cruiseportal.fixtures.M3FixtureLoader'
printf '%s\n' "$PWD/.local/m3-demo-credentials.md"
