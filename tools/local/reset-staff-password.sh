#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
if [[ $# != 1 ]]; then
  echo 'Usage: bash tools/local/reset-staff-password.sh STAFF_ID' >&2
  exit 1
fi
docker compose run --rm -T -e "STAFF_RESET_ID=$1" staff-loader
