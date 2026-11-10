#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
if [[ $# != 2 ]]; then
  echo 'Usage: bash tests/local/complete-staff-data.sh AUDIT_READER_STAFF_ID ORDINARY_STAFF_ID' >&2
  exit 1
fi
docker compose run --rm -T -e "STAFF_SETUP_ADMIN_ID=$1" -e "STAFF_SETUP_ORDINARY_ID=$2" staff-loader
printf '%s\n' 'The ordinary demo account has dining.reservations.access at Fictional Coral Dining. Existing grants remain.'
