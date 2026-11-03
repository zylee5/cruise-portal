#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."

if (( $# != 0 )); then
  echo 'ERROR: This loader accepts no arguments. Use the local Compose database.' >&2
  exit 1
fi

# Pin the configuration, service, and database. A project name permits isolated verification.
docker compose --project-directory "$PWD" -f "$PWD/compose.yaml" \
  -p "${COMPOSE_PROJECT_NAME:-cruise-portal}" exec -T postgres sh -eu -c '
    exec psql -X --username "$POSTGRES_USER" --dbname cruise_portal \
      --set ON_ERROR_STOP=1 --single-transaction --file=-
  ' < backend/src/test/resources/fixtures/F04__fictional_foundation.sql
