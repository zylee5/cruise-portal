#!/usr/bin/env bash
# Replaces all data on the cloud server with the demo dataset (F-10 contract, Decision 10).
# The systemd timer runs it at 08:35, 12:35, and 16:35 Asia/Kuala_Lumpur on running days.
# The "Reset demo data" workflow runs it through Systems Manager. The seeder runs in one transaction:
# a failure changes nothing. The script never prints a password, a PIN, or a key.
set -euo pipefail
umask 077

readonly APP_DIR="${APP_DIR:-/opt/cruise-portal}"
readonly NETWORK='cruise-portal-cloud_default'
readonly SEEDER_UID=10001 # USER of the fixtures image, the same user as the backend

env_file="$APP_DIR/cloud.env"
[[ -f "$env_file" ]] || { echo 'ERROR: No deploy found. Run the Deploy workflow first.' >&2; exit 1; }
value() { sed -n "s|^$1=||p" "$env_file" | head -n 1; }
image=$(value FIXTURES_IMAGE)
[[ -n "$image" ]] || { echo 'ERROR: The deploy did not record a fixtures image. Run the Deploy workflow again.' >&2; exit 1; }

# The database password goes to the container in a private file, not as a command argument.
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
{
  echo 'SPRING_DATASOURCE_URL=jdbc:postgresql://postgres:5432/cruise_portal'
  echo "SPRING_DATASOURCE_USERNAME=$(value POSTGRES_USER)"
  echo "SPRING_DATASOURCE_PASSWORD=$(value POSTGRES_PASSWORD)"
  echo 'STAFF_IDENTITY_ENCRYPTION_KEY_FILE=/run/secrets/staff-encryption.key'
  echo 'STAFF_IDENTITY_MATCHING_KEY_FILE=/run/secrets/staff-matching.key'
  echo 'PASSENGER_PIN_LOOKUP_KEY_FILE=/run/secrets/passenger-pin-lookup.key'
  echo "STAFF_IDENTITY_ZONE=$(value STAFF_IDENTITY_ZONE)"
} >"$work/seeder.env"

echo "Reset started at $(date -u +%Y-%m-%dT%H:%MZ)."
docker run --rm --network "$NETWORK" --user "$SEEDER_UID:$SEEDER_UID" --env-file "$work/seeder.env" \
  -v "$(value BACKEND_SECRETS_DIR):/run/secrets:ro" "$image"
echo 'RESET_RESULT=success'
