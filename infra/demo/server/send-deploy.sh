#!/usr/bin/env bash
# The Deploy workflow invokes the Terraform-managed cruise-portal-demo-deploy Systems Manager document
# with strictly validated DeployTag and Registry parameters (F-10 contract Decision 9, SEC-10).
#
# Required environment: INSTANCE_ID, REGISTRY, TAG, AWS_REGION, and GITHUB_OUTPUT.
# Output: previous_tag in GITHUB_OUTPUT.
set -euo pipefail
cd "$(dirname "$0")/../../.."

: "${INSTANCE_ID:?}" "${REGISTRY:?}" "${TAG:?}" "${AWS_REGION:?}" "${GITHUB_OUTPUT:?}"

if [[ ! "$TAG" =~ ^[0-9a-f]{40}$ ]]; then
  echo '::error::TAG must be a full 40-character commit SHA.' >&2
  exit 1
fi
if [[ ! "$REGISTRY" =~ ^[0-9]{12}\.dkr\.ecr\.ap-southeast-1\.amazonaws\.com$ ]]; then
  echo '::error::REGISTRY must be the ap-southeast-1 ECR registry host.' >&2
  exit 1
fi

work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT

python3 - "$work/parameters.json" <<'PY'
import json, os, sys
with open(sys.argv[1], "w") as target:
    json.dump({"DeployTag": [os.environ["TAG"]], "Registry": [os.environ["REGISTRY"]]}, target)
PY

command_id=$(aws ssm send-command --instance-ids "$INSTANCE_ID" --document-name cruise-portal-demo-deploy \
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
