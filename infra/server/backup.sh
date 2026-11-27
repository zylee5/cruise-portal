#!/usr/bin/env bash
# Back up the demo database and its three keys (F-10 contract, Decisions 7 and 11).
set -euo pipefail
umask 077

readonly APP_DIR="${APP_DIR:-/opt/cruise-portal}"
readonly REGION='ap-southeast-1'
readonly BACKUP_BUCKET='cruise-portal-backups-ba4468'
readonly KEYS_DIR="$APP_DIR/secrets/backend"
readonly -a KEY_FILES=(staff-encryption.key staff-matching.key passenger-pin-lookup.key)

fail() {
  echo "ERROR: $*" >&2
  exit 1
}

[[ -f "$APP_DIR/cloud.env" && -f "$APP_DIR/compose.cloud.yaml" ]] \
  || fail 'No deploy found. Run the Deploy workflow first.'
for key in "${KEY_FILES[@]}"; do
  [[ -f "$KEYS_DIR/$key" && -s "$KEYS_DIR/$key" && ! -L "$KEYS_DIR/$key" ]] \
    || fail "Cannot back up $key. Check the deployed key file."
done

# Use the encrypted server disk. Keep the dump and archive private and remove them on exit.
work=$(mktemp -d "$APP_DIR/.backup.XXXXXXXXXX")
trap 'rm -rf -- "$work"' EXIT
trap 'exit 1' HUP INT TERM
archive="$work/backup.tar"
object="postgres/$(date -u +%Y%m%dT%H%M%SZ)-${work##*.}.tar"

# Use the deployed PostgreSQL client and the container's credentials for the dump.
docker compose --env-file "$APP_DIR/cloud.env" -f "$APP_DIR/compose.cloud.yaml" exec -T postgres sh -ec '
  PGPASSWORD="$POSTGRES_PASSWORD" exec pg_dump --host=127.0.0.1 --username="$POSTGRES_USER" \
    --dbname="$POSTGRES_DB" --format=custom --no-password
' >"$work/database.dump" 2>/dev/null || fail 'Cannot dump the database. Check the PostgreSQL service.'
[[ -s "$work/database.dump" ]] || fail 'The database dump is empty.'

tar -cf "$archive" -C "$work" database.dump -C "$KEYS_DIR" "${KEY_FILES[@]}" 2>/dev/null \
  || fail 'Cannot create the backup archive. Check free disk space and the deployed keys.'
aws s3 cp "$archive" "s3://$BACKUP_BUCKET/$object" --region "$REGION" --sse AES256 --only-show-errors \
  >/dev/null 2>&1 || fail 'Cannot upload the backup. Check S3 access and the network.'
echo "BACKUP_OBJECT=$object"

aws cloudwatch put-metric-data --namespace CruisePortal --metric-name BackupSuccess --value 1 --unit Count \
  --region "$REGION" >/dev/null 2>&1 || fail 'S3 stored the backup. Cannot publish the CloudWatch success metric.'
echo 'BACKUP_RESULT=success'
