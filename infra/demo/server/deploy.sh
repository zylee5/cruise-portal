#!/usr/bin/env bash
# Deploy on the demo server (F-10 contract, Decisions 7, 9, and 14). The Deploy workflow runs this script as root
# through Systems Manager Run Command. The workflow first writes this script and compose.yaml to APP_DIR.
#
# Required environment:
#   DEPLOY_TAG  The image tag: the full commit SHA of the deployed commit.
#   REGISTRY    The ECR registry host, for example <account>.dkr.ecr.ap-southeast-1.amazonaws.com.
#
# Order of work:
#   1. Read all six parameters into a new private folder. Any failure stops the script before a container changes.
#   2. Sign in to ECR, pull the three images with the new env file, and sign out. A failure stops the script.
#   3. Delete the old cruise-portal-cloud project once (ENV-01). Move the new env file and secret files into place,
#      and start the services.
#   4. Wait until the backend health check passes through the passenger nginx.
#   5. Install the demo reset and backup timers (F-10 contract, Decisions 10 and 11).
#   6. Configure the CloudWatch agent (F-10 contract, Decision 11).
# The script never prints a parameter value.
set -euo pipefail
umask 077

readonly REGION='ap-southeast-1'
readonly PREFIX='/cruise-portal/demo'
readonly APP_DIR="${APP_DIR:-/opt/cruise-portal}"
readonly MENU_STORAGE_BUCKET='cruise-portal-menus-ba4468'
readonly STAFF_IDENTITY_ZONE='Asia/Kuala_Lumpur'
readonly BACKEND_UID=10001     # USER of backend/Dockerfile
readonly CLOUDFLARED_UID=65532 # USER of the pinned cloudflared image
readonly HEALTH_WAIT_SECONDS="${HEALTH_WAIT_SECONDS:-240}"

fail() {
  echo "ERROR: $*" >&2
  exit 1
}

[[ "${DEPLOY_TAG:-}" =~ ^[0-9a-f]{40}$ ]] || fail 'DEPLOY_TAG must be a full commit SHA.'
[[ "${REGISTRY:-}" =~ ^[0-9]{12}\.dkr\.ecr\.ap-southeast-1\.amazonaws\.com$ ]] || fail 'REGISTRY must be the ECR registry host.'
[[ -f "$APP_DIR/compose.yaml" ]] || fail "$APP_DIR/compose.yaml is missing."
[[ -f "$APP_DIR/reset-demo.sh" ]] || fail "$APP_DIR/reset-demo.sh is missing."
[[ -f "$APP_DIR/backup.sh" ]] || fail "$APP_DIR/backup.sh is missing."
[[ -f "$APP_DIR/cloudwatch-agent.json" ]] || fail "$APP_DIR/cloudwatch-agent.json is missing."

env_file="$APP_DIR/demo.env"
# The env file of the cruise-portal-cloud project before ENV-01. The first ENV-01 deploy deletes it.
old_env_file="$APP_DIR/cloud.env"
compose_with() { # env file, then compose arguments
  local file=$1
  shift
  docker compose --env-file "$file" -f "$APP_DIR/compose.yaml" "$@"
}

previous_tag=''
for file in "$env_file" "$old_env_file"; do
  if [[ -f "$file" ]]; then
    previous_tag=$(sed -n 's|^BACKEND_IMAGE=.*:\([0-9a-f]\{40\}\)$|\1|p' "$file")
    break
  fi
done
echo "PREVIOUS_TAG=${previous_tag:-none}"
echo "DEPLOY_TAG=$DEPLOY_TAG"

# 1. Read the parameters. The values stay in files with mode 0400 and never go to the output.
staging=$(mktemp -d "$APP_DIR/.staging.XXXXXX")
trap 'rm -rf -- "$staging"' EXIT
if ! aws ssm get-parameters-by-path --region "$REGION" --path "$PREFIX" --with-decryption \
    --query 'Parameters[].[Name,Value]' --output text >"$staging/parameters" 2>"$staging/error"; then
  fail 'Cannot read the parameters from Parameter Store. Nothing changed.'
fi

declare -A value=()
while IFS=$'\t' read -r name content; do
  value["${name#"$PREFIX"/}"]=$content
done <"$staging/parameters"
rm -f -- "$staging/parameters" "$staging/error"

missing=()
for name in postgres-user postgres-password staff-encryption-key staff-matching-key passenger-pin-lookup-key cloudflare-tunnel-token; do
  [[ -n "${value[$name]:-}" ]] || missing+=("$name")
done
(( ${#missing[@]} == 0 )) || fail "Missing parameters: ${missing[*]}. Nothing changed."

mkdir -p "$staging/backend" "$staging/tunnel"
write_secret() { # file, owner uid, value
  printf '%s\n' "$3" >"$1"
  chown "$2:$2" "$1"
  chmod 0400 "$1"
}
write_secret "$staging/backend/staff-encryption.key" "$BACKEND_UID" "${value[staff-encryption-key]}"
write_secret "$staging/backend/staff-matching.key" "$BACKEND_UID" "${value[staff-matching-key]}"
write_secret "$staging/backend/passenger-pin-lookup.key" "$BACKEND_UID" "${value[passenger-pin-lookup-key]}"
write_secret "$staging/tunnel/token" "$CLOUDFLARED_UID" "${value[cloudflare-tunnel-token]}"
chmod 0500 "$staging/backend" "$staging/tunnel"
chown "$BACKEND_UID:$BACKEND_UID" "$staging/backend"
chown "$CLOUDFLARED_UID:$CLOUDFLARED_UID" "$staging/tunnel"

cat >"$staging/demo.env" <<ENV
BACKEND_IMAGE=$REGISTRY/cruise-portal-backend:$DEPLOY_TAG
PASSENGER_IMAGE=$REGISTRY/cruise-portal-passenger:$DEPLOY_TAG
STAFF_IMAGE=$REGISTRY/cruise-portal-staff:$DEPLOY_TAG
FIXTURES_IMAGE=$REGISTRY/cruise-portal-fixtures:$DEPLOY_TAG
MENU_STORAGE_BUCKET=$MENU_STORAGE_BUCKET
POSTGRES_USER=${value[postgres-user]}
POSTGRES_PASSWORD=${value[postgres-password]}
STAFF_IDENTITY_ZONE=$STAFF_IDENTITY_ZONE
BACKEND_SECRETS_DIR=$APP_DIR/secrets/backend
TUNNEL_SECRETS_DIR=$APP_DIR/secrets/tunnel
ENV
chmod 0400 "$staging/demo.env"
unset value

echo 'Parameters: six read, files written with mode 0400.'

# 2. Pull with the new env file. The ECR sign-in is removed after the pull.
aws ecr get-login-password --region "$REGION" | docker login --username AWS --password-stdin "$REGISTRY" >/dev/null
pull_status=0
compose_with "$staging/demo.env" pull --quiet || pull_status=$?
if (( pull_status == 0 )); then
  docker pull -q "$REGISTRY/cruise-portal-fixtures:$DEPLOY_TAG" >/dev/null || pull_status=$?
fi
docker logout "$REGISTRY" >/dev/null
(( pull_status == 0 )) || fail 'Cannot pull the images. Nothing changed.'

# Populate the backend identity before Compose starts. The timer also renews it after a reboot.
account=${REGISTRY%%.*}
role="arn:aws:iam::$account:role/cruise-portal-menu"
bash "$APP_DIR/refresh-menu-identity.sh" "$role"
cat >/etc/systemd/system/cruise-portal-menu-identity.service <<UNIT
[Unit]
Description=Renew the Cruise Portal menu storage identity
After=network-online.target
Wants=network-online.target

[Service]
Type=oneshot
ExecStart=/bin/bash $APP_DIR/refresh-menu-identity.sh $role
UNIT
cat >/etc/systemd/system/cruise-portal-menu-identity.timer <<'UNIT'
[Unit]
Description=Refresh menu storage access before expiration

[Timer]
OnBootSec=30s
OnUnitActiveSec=10min

[Install]
WantedBy=timers.target
UNIT
systemctl daemon-reload
systemctl enable --now cruise-portal-menu-identity.timer >/dev/null

# 3. Delete the old project of ENV-01 (F-10 contract, Decision 14). The old project stops before the new project
# starts: two tunnel connectors must not run together, and the server cannot run two stacks. The demo database
# volume is deleted. The Reset demo data workflow fills the new database. Later deploys find nothing to delete.
readonly OLD_PROJECT='cruise-portal-cloud'
if [[ -n "$(docker ps -aq --filter "label=com.docker.compose.project=$OLD_PROJECT")" ]]; then
  docker compose -p "$OLD_PROJECT" down --volumes --remove-orphans
  echo "Old project: $OLD_PROJECT stopped and deleted."
fi
if docker volume inspect "${OLD_PROJECT}_postgres-data" >/dev/null 2>&1; then
  docker volume rm "${OLD_PROJECT}_postgres-data" >/dev/null
  echo "Old project: database volume ${OLD_PROJECT}_postgres-data deleted."
fi
if docker network inspect "${OLD_PROJECT}_default" >/dev/null 2>&1; then
  docker network rm "${OLD_PROJECT}_default" >/dev/null
fi
rm -f -- "$old_env_file" "$APP_DIR/compose.cloud.yaml"

# Move the new files into place and start the services.
mkdir -p "$APP_DIR/secrets"
chmod 0711 "$APP_DIR" "$APP_DIR/secrets"
rm -rf -- "$APP_DIR/secrets/backend" "$APP_DIR/secrets/tunnel"
mv "$staging/backend" "$APP_DIR/secrets/backend"
mv "$staging/tunnel" "$APP_DIR/secrets/tunnel"
mv -f "$staging/demo.env" "$env_file"
compose=(docker compose --env-file "$env_file" -f "$APP_DIR/compose.yaml")
"${compose[@]}" up -d --remove-orphans
docker image prune -f >/dev/null

# 4. Wait for the backend through the passenger nginx, on the Compose network.
deadline=$((SECONDS + HEALTH_WAIT_SECONDS))
until "${compose[@]}" exec -T passenger wget -q -O /dev/null http://backend:8080/api/v1/health 2>/dev/null; do
  if (( SECONDS >= deadline )); then
    "${compose[@]}" ps
    "${compose[@]}" logs --no-color --tail=40 backend
    fail "The backend health check did not pass in $HEALTH_WAIT_SECONDS seconds."
  fi
  sleep 5
done
echo 'Health: the backend answers through the passenger nginx.'
"${compose[@]}" logs --no-color backend 2>/dev/null | grep -E 'Successfully applied|is up to date|Schema .* is up to date' | tail -n 2 || true
"${compose[@]}" ps --format '{{.Service}} {{.State}} {{.Image}}'

# 5. Install the demo reset and backup timers. Skip runs when the server is off.
# systemd lists each time field separately: hours 08, 12, and 16, at minute 35, in Asia/Kuala_Lumpur.
cat >/etc/systemd/system/cruise-portal-demo-reset.service <<UNIT
[Unit]
Description=Reset the Cruise Portal demo data
Requires=docker.service
After=docker.service

[Service]
Type=oneshot
ExecStart=/bin/bash $APP_DIR/reset-demo.sh
UNIT
cat >/etc/systemd/system/cruise-portal-demo-reset.timer <<'UNIT'
[Unit]
Description=Reset the Cruise Portal demo data at fixed times

[Timer]
OnCalendar=*-*-* 08,12,16:35:00 Asia/Kuala_Lumpur
Persistent=false

[Install]
WantedBy=timers.target
UNIT
cat >/etc/systemd/system/cruise-portal-backup.service <<UNIT
[Unit]
Description=Back up the Cruise Portal demo database and keys
Requires=docker.service
After=docker.service

[Service]
Type=oneshot
StandardOutput=null
ExecStart=/bin/bash $APP_DIR/backup.sh
UNIT
cat >/etc/systemd/system/cruise-portal-backup.timer <<'UNIT'
[Unit]
Description=Back up the Cruise Portal demo database at 19:30 ship time

[Timer]
OnCalendar=*-*-* 19:30:00 Asia/Kuala_Lumpur
Persistent=false

[Install]
WantedBy=timers.target
UNIT
systemctl daemon-reload
systemctl enable --now cruise-portal-demo-reset.timer >/dev/null
systemctl enable --now cruise-portal-backup.timer >/dev/null
echo 'Demo reset timer: 08:35, 12:35, and 16:35 Asia/Kuala_Lumpur.'
echo 'Backup timer: 19:30 Asia/Kuala_Lumpur.'

# 6. The agent starts now and at each server boot.
if ! rpm -q amazon-cloudwatch-agent >/dev/null; then
  dnf install -y -q amazon-cloudwatch-agent || fail 'Cannot install the CloudWatch agent.'
fi
/opt/aws/amazon-cloudwatch-agent/bin/amazon-cloudwatch-agent-ctl \
  -a fetch-config -m ec2 -c "file:$APP_DIR/cloudwatch-agent.json" -s \
  || fail 'Cannot configure or start the CloudWatch agent.'
echo 'CloudWatch agent: collecting root disk and memory use.'
echo 'DEPLOY_RESULT=success'
