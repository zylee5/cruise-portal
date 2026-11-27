#!/usr/bin/env bash
# Source this file from a script that runs in the repository root.
REPORT_ROOT="$PWD/reports"
compose=(docker compose --env-file tests/verify/test.env -p cruise-portal-ci
  -f compose.yaml -f tests/verify/compose.verify.yaml --profile test)

# Collect output from stopped containers before removing them.
# A collection or removal error must not replace the original failure code.
run_service() {
  local label="$1" service="$2" source="$3"
  shift 3
  local container="cruise-portal-ci-${label//\//-}" result=0
  local destination="$REPORT_ROOT/$label"
  mkdir -p "$destination"
  "${compose[@]}" run --no-deps --name "$container" "$service" "$@" >"$destination/command.log" 2>&1 || result=$?
  cat "$destination/command.log"
  if ! docker cp "$container:$source/." "$destination/"; then
    if (( result == 0 )); then result=1; fi
  fi
  if [[ "$service" == browser-test ]]; then
    if ! docker cp "$container:/tests/playwright-report" "$destination/playwright-report"; then
      if (( result == 0 )); then result=1; fi
    fi
  fi
  if ! docker rm -f "$container" >/dev/null; then
    if (( result == 0 )); then result=1; fi
  fi
  return "$result"
}
