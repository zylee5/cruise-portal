#!/usr/bin/env bash
# Runs the production staff operator CLI inside the local backend runtime image (OPS-01).
set -euo pipefail
cd "$(dirname "$0")/../.."

compose=(docker compose --project-directory "$PWD" -f "$PWD/compose.yaml" -p "${COMPOSE_PROJECT_NAME:-cruise-portal}")
if [[ -t 0 ]]; then
  exec "${compose[@]}" run --rm --no-deps backend cli "$@"
else
  exec "${compose[@]}" run --rm --no-deps -T backend cli "$@"
fi
