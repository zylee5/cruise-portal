#!/usr/bin/env bash
# The Deploy workflow sends the server configuration and scripts in one Systems Manager command.
# It waits for the result and prints the server output (F-10 contract, Decision 9).
#
# Required environment: INSTANCE_ID, REGISTRY, TAG, AWS_REGION, and GITHUB_OUTPUT.
# Output: previous_tag in GITHUB_OUTPUT.
set -euo pipefail
cd "$(dirname "$0")/../../.."

: "${INSTANCE_ID:?}" "${REGISTRY:?}" "${TAG:?}" "${AWS_REGION:?}" "${GITHUB_OUTPUT:?}"

work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT

# Decode the files on the server before running the deploy script.
python3 - "$work/parameters.json" <<'PY'
import base64, json, os, sys
def encoded(path):
    with open(path, "rb") as source:
        return base64.b64encode(source.read()).decode()
app = "/opt/cruise-portal"
commands = [
    "set -e",
    f"mkdir -p {app}",
    f"chmod 0711 {app}",
    f"echo '{encoded('infra/demo/compose.yaml')}' | base64 -d > {app}/compose.yaml",
    f"echo '{encoded('infra/demo/server/deploy.sh')}' | base64 -d > {app}/deploy.sh",
    f"echo '{encoded('infra/demo/server/reset-demo.sh')}' | base64 -d > {app}/reset-demo.sh",
    f"echo '{encoded('infra/demo/server/cloudwatch-agent.json')}' | base64 -d > {app}/cloudwatch-agent.json",
    f"echo '{encoded('infra/demo/server/backup.sh')}' | base64 -d > {app}/.backup.sh.new",
    f"chmod 0500 {app}/.backup.sh.new",
    f"mv -f {app}/.backup.sh.new {app}/backup.sh",
    f"echo '{encoded('infra/demo/server/refresh-menu-identity.sh')}' | base64 -d > {app}/.refresh-menu-identity.new",
    f"chmod 0500 {app}/.refresh-menu-identity.new",
    f"mv -f {app}/.refresh-menu-identity.new {app}/refresh-menu-identity.sh",
    f"echo '{encoded('infra/demo/server/staff-cli.sh')}' | base64 -d > {app}/.staff-cli.sh.new",
    f"chmod 0500 {app}/.staff-cli.sh.new",
    f"mv -f {app}/.staff-cli.sh.new {app}/staff-cli.sh",
    f"chmod 0500 {app}/reset-demo.sh",
    f"chmod 0500 {app}/deploy.sh",
    f"DEPLOY_TAG='{os.environ['TAG']}' REGISTRY='{os.environ['REGISTRY']}' bash {app}/deploy.sh",
]
with open(sys.argv[1], "w") as target:
    json.dump({"commands": commands, "executionTimeout": ["900"]}, target)
PY

command_id=$(aws ssm send-command --instance-ids "$INSTANCE_ID" --document-name AWS-RunShellScript \
  --comment "Deploy ${TAG:0:12}" --timeout-seconds 600 \
  --parameters "file://$work/parameters.json" --query Command.CommandId --output text)
echo "Systems Manager command: $command_id"

status=Pending
for _ in $(seq 1 120); do
  sleep 10
  status=$(aws ssm get-command-invocation --command-id "$command_id" --instance-id "$INSTANCE_ID" \
    --query Status --output text 2>/dev/null || echo Pending)
  case "$status" in
    Pending | InProgress | Delayed) continue ;;
    *) break ;;
  esac
done

aws ssm get-command-invocation --command-id "$command_id" --instance-id "$INSTANCE_ID" \
  --query '[StandardOutputContent, StandardErrorContent]' --output text >"$work/output" 2>/dev/null || true
echo '--- Server output ---'
cat "$work/output"
echo '---------------------'

previous=$(sed -n 's/^PREVIOUS_TAG=//p' "$work/output" | head -n 1)
echo "previous_tag=${previous:-unknown}" >>"$GITHUB_OUTPUT"

if [[ "$status" != Success ]] || ! grep -q '^DEPLOY_RESULT=success$' "$work/output"; then
  echo "::error::The deploy on the server ended with status $status."
  exit 1
fi
