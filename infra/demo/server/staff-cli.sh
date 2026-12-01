#!/usr/bin/env bash
# Runs the production staff operator CLI inside the deployed backend runtime image (OPS-01).
# Run from an interactive operator shell so one-time temporary passwords are not written to automation logs.
set -euo pipefail

readonly APP_DIR="${APP_DIR:-/opt/cruise-portal}"
readonly ENV_FILE="$APP_DIR/demo.env"
readonly COMPOSE_FILE="$APP_DIR/compose.yaml"

[[ -f "$ENV_FILE" ]] || { echo 'ERROR: No deploy found. Run the Deploy workflow first.' >&2; exit 1; }
[[ -f "$COMPOSE_FILE" ]] || { echo "ERROR: $COMPOSE_FILE is missing." >&2; exit 1; }

if [[ -t 0 ]]; then
  exec docker compose --env-file "$ENV_FILE" -f "$COMPOSE_FILE" run --rm --no-deps backend cli "$@"
else
  exec docker compose --env-file "$ENV_FILE" -f "$COMPOSE_FILE" run --rm --no-deps -T backend cli "$@"
fi
