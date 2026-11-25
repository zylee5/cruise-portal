#!/usr/bin/env bash
# Stores the cloud secrets in AWS Systems Manager Parameter Store (F-10 contract, Decision 7).
#
# Usage (from the project root, signed in with the cruise-admin profile):
#   AWS_PROFILE=cruise-admin bash infra/secrets/put-prod-parameters.sh generate
#       Creates the database user, the database password, and the three keys (F-10.5).
#   AWS_PROFILE=cruise-admin bash infra/secrets/put-prod-parameters.sh tunnel-token
#       Asks for the Cloudflare Tunnel token without showing it, and stores it (F-10.6).
#       Paste the token, or a whole command that the Cloudflare dashboard copies, such as
#       "cloudflared tunnel run --token eyJ...". The script keeps only the token.
#   AWS_PROFILE=cruise-admin bash infra/secrets/put-prod-parameters.sh list
#       Shows the parameter names, types, and versions. It never shows a value.
#
# Rules:
# - The script never replaces a parameter. A replaced key cannot read the data that the old key protects.
# - The script never prints or logs a value, and never passes a value as a command argument.
#   The AWS CLI cannot read a request from a pipe. Each request goes to a temporary file in a new private folder
#   (mode 0700, file mode 0600). The script deletes the file immediately after use, and on exit.
set -euo pipefail
umask 077

readonly REGION='ap-southeast-1'
readonly PREFIX='/cruise-portal/prod'
readonly DATABASE_USER='cruise_portal'
# Parameter name, then value kind: user, password, or key.
readonly GENERATED=(
  'postgres-user user'
  'postgres-password password'
  'staff-encryption-key key'
  'staff-matching-key key'
  'passenger-pin-lookup-key key'
)

fail() {
  echo "ERROR: $*" >&2
  exit 1
}

# Succeeds when the parameter exists. Stops the script on every other error, for example an expired sign-in.
# Call it directly, not in $( ), so that the stop ends the whole script.
parameter_exists() {
  local count
  if ! count=$(aws ssm describe-parameters --region "$REGION" \
      --parameter-filters "Key=Name,Option=Equals,Values=$PREFIX/$1" --query 'length(Parameters)' --output text 2>/dev/null); then
    fail "Cannot read Parameter Store. Sign in with: aws sso login --profile cruise-admin"
  fi
  [[ "$count" != 0 ]]
}

WORK_DIR=$(mktemp -d)
readonly WORK_DIR
trap 'rm -rf -- "$WORK_DIR"' EXIT

# Reads the request JSON on standard input and sends it to AWS through a private temporary file.
# AWS refuses the request when the parameter already exists.
put_from_stdin() {
  local request="$WORK_DIR/request.json" status=0
  cat >"$request"
  # An empty request means that the value check failed. Do not call AWS.
  if [[ ! -s "$request" ]]; then
    rm -f -- "$request"
    return 1
  fi
  aws ssm put-parameter --region "$REGION" --cli-input-json "file://$request" --query Version --output text >/dev/null || status=$?
  rm -f -- "$request"
  return "$status"
}

# Builds the request JSON. The value comes from the generator or from standard input, never from an argument.
request_json() {
  python3 -I -c '
import base64, json, re, secrets, sys
name, kind, user = sys.argv[1:4]
if kind == "user":
    value = user
elif kind == "password":
    value = secrets.token_urlsafe(32)
elif kind == "key":
    value = base64.b64encode(secrets.token_bytes(32)).decode()
elif kind == "tunnel":
    words = sys.stdin.read().split()
    value = words[-1] if words else ""
    if not re.fullmatch(r"eyJ[A-Za-z0-9_=.+/-]{20,}", value):
        sys.exit("ERROR: This does not look like a Cloudflare Tunnel token. Nothing changed.")
else:
    sys.exit("ERROR: Unknown value kind.")
json.dump({"Name": name, "Value": value, "Type": "SecureString", "Tier": "Standard",
           "Description": "Cruise Portal cloud secret (F-10 contract, Decision 7)",
           "Tags": [{"Key": "Project", "Value": "cruise-portal"}]}, sys.stdout)
' "$PREFIX/$1" "$2" "$DATABASE_USER"
}

generate() {
  local entry name kind existing=()
  for entry in "${GENERATED[@]}"; do
    name=${entry%% *}
    if parameter_exists "$name"; then
      existing+=("$name")
    fi
  done
  if (( ${#existing[@]} == ${#GENERATED[@]} )); then
    echo "All five parameters already exist. Nothing changed."
    return
  fi
  if (( ${#existing[@]} > 0 )); then
    fail "These parameters already exist: ${existing[*]}. Nothing changed. Do not replace them. Ask for help before you continue."
  fi
  for entry in "${GENERATED[@]}"; do
    name=${entry%% *}
    kind=${entry##* }
    request_json "$name" "$kind" </dev/null | put_from_stdin
    echo "Created $PREFIX/$name"
  done
  echo "Done. Values were not shown. Check with: AWS_PROFILE=cruise-admin bash infra/secrets/put-prod-parameters.sh list"
}

tunnel_token() {
  local token
  if parameter_exists cloudflare-tunnel-token; then
    fail "$PREFIX/cloudflare-tunnel-token already exists. Nothing changed."
  fi
  read -r -s -p 'Paste the token or the copied cloudflared command, then press Return (it is not shown): ' token
  echo
  printf '%s' "$token" | request_json cloudflare-tunnel-token tunnel | put_from_stdin
  token=''
  echo "Created $PREFIX/cloudflare-tunnel-token"
}

list() {
  aws ssm describe-parameters --region "$REGION" \
    --parameter-filters "Key=Path,Option=Recursive,Values=$PREFIX" \
    --query 'Parameters[].[Name,Type,Tier,Version]' --output table
}

case "${1:-}" in
  generate) generate ;;
  tunnel-token) tunnel_token ;;
  list) list ;;
  *) fail "Use one of: generate, tunnel-token, list." ;;
esac
