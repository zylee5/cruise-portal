#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
if [[ ! -t 0 ]]; then
  echo 'Run the local loader from a terminal.' >&2
  exit 1
fi
IFS= read -r -s -p 'Audit-reader password: ' admin_password
echo
IFS= read -r -s -p 'Ordinary staff password: ' staff_password
echo
printf '%s\n' "$admin_password" "$staff_password" | docker compose run --rm -T staff-loader
unset admin_password staff_password
