#!/usr/bin/env bash
# Replaces all data in the local Compose database with the demo dataset (F-10 contract, Decision 10).
# The seeder deletes everything first, in one transaction. A failed run changes nothing.
# Interactive use asks for confirmation. Scripts can set DEMO_DATA_CONFIRM=RESET.
set -euo pipefail
cd "$(dirname "$0")/../.."

if (( $# != 0 )); then
  echo 'ERROR: This loader accepts no arguments. It uses the local Compose database.' >&2
  exit 1
fi
if [[ "${DEMO_DATA_CONFIRM:-}" != RESET ]]; then
  if [[ ! -t 0 ]]; then
    echo 'ERROR: Run from a terminal, or set DEMO_DATA_CONFIRM=RESET.' >&2
    exit 1
  fi
  IFS= read -r -p 'This deletes all local data and loads the demo dataset. Type RESET to continue: ' answer
  if [[ "$answer" != RESET ]]; then
    echo 'Nothing changed.'
    exit 1
  fi
fi
compose=(docker compose --project-directory "$PWD" -f "$PWD/compose.yaml" -p "${COMPOSE_PROJECT_NAME:-cruise-portal}")
"${compose[@]}" build -q demo-seeder
"${compose[@]}" run --rm -T demo-seeder
