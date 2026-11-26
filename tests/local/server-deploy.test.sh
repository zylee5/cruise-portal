#!/usr/bin/env bash
# F-10.7: checks infra/server/deploy.sh as root on Amazon Linux 2023, as on the cloud server.
# Fake aws and docker commands replace AWS and the containers. All values are fictional.
# Run: bash tests/local/server-deploy.test.sh
set -euo pipefail
cd "$(dirname "$0")/../.."
source tests/ci/tools.sh

docker run --rm -v "$PWD/infra/server/deploy.sh:/checks/deploy.sh:ro" "$AMAZONLINUX_IMAGE" bash -euo pipefail -c '
fake=/tmp/fake; mkdir -p "$fake/bin" /opt/cruise-portal
printf "name: test\n" >/opt/cruise-portal/compose.cloud.yaml
cat >"$fake/bin/aws" <<"STUB"
#!/usr/bin/env bash
echo "aws $*" >>/tmp/fake/calls
case "$1 $2" in
  "ssm get-parameters-by-path")
    [[ "${FAKE_AWS:-ok}" == error ]] && { echo "AccessDenied" >&2; exit 254; }
    for name in postgres-user postgres-password staff-encryption-key staff-matching-key passenger-pin-lookup-key cloudflare-tunnel-token; do
      [[ "${FAKE_AWS:-ok}" == missing && "$name" == staff-matching-key ]] && continue
      printf "/cruise-portal/prod/%s\tfictional-value-for-%s\n" "$name" "$name"
    done ;;
  "ecr get-login-password") echo fictional-ecr-password ;;
esac
STUB
cat >"$fake/bin/docker" <<"STUB"
#!/usr/bin/env bash
echo "docker $*" >>/tmp/fake/calls
case " $* " in
  *" pull "*) [[ "${FAKE_PULL:-ok}" == fail ]] && exit 1 ;;
  *" logs "*) echo "Successfully applied 14 migrations to schema \"public\"" ;;
  *" ps "*) echo "backend running" ;;
esac
exit 0
STUB
cat >"$fake/bin/sleep" <<"STUB"
#!/usr/bin/env bash
exit 0
STUB
chmod +x "$fake/bin/"*
export PATH="$fake/bin:$PATH"
registry=123456789012.dkr.ecr.ap-southeast-1.amazonaws.com
first=1111111111111111111111111111111111111111
second=2222222222222222222222222222222222222222
pass() { echo "PASS: $*"; }
fail() { echo "FAIL: $*"; exit 1; }
run() { DEPLOY_TAG=$1 REGISTRY=$registry bash /checks/deploy.sh >/tmp/out 2>&1; }

# 1. First deploy.
run "$first" || { cat /tmp/out; fail "first deploy"; }
grep -q "^PREVIOUS_TAG=none$" /tmp/out && grep -q "^DEPLOY_RESULT=success$" /tmp/out || fail "first deploy output"
grep -q "fictional-value" /tmp/out && fail "a parameter value is in the output"
env=/opt/cruise-portal/cloud.env
[[ $(stat -c "%a %u" "$env") == "400 0" ]] || fail "env file mode"
grep -qx "BACKEND_IMAGE=$registry/cruise-portal-backend:$first" "$env" || fail "backend image"
grep -qx "PASSENGER_IMAGE=$registry/cruise-portal-passenger:$first" "$env" || fail "passenger image"
grep -qx "STAFF_IMAGE=$registry/cruise-portal-staff:$first" "$env" || fail "staff image"
grep -qx "POSTGRES_PASSWORD=fictional-value-for-postgres-password" "$env" || fail "password"
for file in staff-encryption.key staff-matching.key passenger-pin-lookup.key; do
  [[ $(stat -c "%a %u" "/opt/cruise-portal/secrets/backend/$file") == "400 10001" ]] || fail "$file mode or owner"
done
[[ $(stat -c "%a %u" /opt/cruise-portal/secrets/backend) == "500 10001" ]] || fail "backend folder"
[[ $(stat -c "%a %u" /opt/cruise-portal/secrets/tunnel/token) == "400 65532" ]] || fail "tunnel token mode or owner"
[[ $(cat /opt/cruise-portal/secrets/tunnel/token) == fictional-value-for-cloudflare-tunnel-token ]] || fail "tunnel token value"
grep -q "docker logout $registry" /tmp/fake/calls || fail "ECR sign-out"
! compgen -G "/opt/cruise-portal/.staging.*" >/dev/null || fail "staging folder left"
pass "first deploy writes 0400 files with the right owners, keeps values out of the output, and signs out of ECR"

# 2. Second deploy reports the previous tag.
run "$second" || fail "second deploy"
grep -q "^PREVIOUS_TAG=$first$" /tmp/out || fail "previous tag"
pass "second deploy reports the previous tag"

# 3. Failures change nothing and start no container.
before=$(sha256sum "$env")
for case in "FAKE_AWS=error:Cannot read the parameters" "FAKE_AWS=missing:Missing parameters: staff-matching-key" "FAKE_PULL=fail:Cannot pull the images"; do
  setting=${case%%:*}; expected=${case#*:}
  : >/tmp/fake/calls
  if env "$setting" DEPLOY_TAG=3333333333333333333333333333333333333333 REGISTRY=$registry bash /checks/deploy.sh >/tmp/out 2>&1; then fail "$setting succeeded"; fi
  grep -q "$expected" /tmp/out || { cat /tmp/out; fail "$setting message"; }
  grep -q " up " /tmp/fake/calls && fail "$setting started containers"
  [[ $(sha256sum "$env") == "$before" ]] || fail "$setting changed the env file"
  ! compgen -G "/opt/cruise-portal/.staging.*" >/dev/null || fail "$setting left a staging folder"
done
pass "a parameter error, a missing parameter, and a pull failure change nothing"

# 4. Input checks.
if DEPLOY_TAG=main REGISTRY=$registry bash /checks/deploy.sh >/tmp/out 2>&1; then fail "short tag accepted"; fi
if DEPLOY_TAG=$first REGISTRY=evil.example bash /checks/deploy.sh >/tmp/out 2>&1; then fail "other registry accepted"; fi
pass "a tag that is not a full SHA and a registry outside ECR are refused"
'
