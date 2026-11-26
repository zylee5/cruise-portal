#!/usr/bin/env bash
# F-10.7: checks infra/server/deploy.sh as root on Amazon Linux 2023, as on the cloud server.
# Fake aws and docker commands replace AWS and the containers. All values are fictional.
# Run: bash tests/local/server-deploy.test.sh
set -euo pipefail
cd "$(dirname "$0")/../.."
source tests/ci/tools.sh

docker run --rm -v "$PWD/infra/server/deploy.sh:/checks/deploy.sh:ro" -v "$PWD/infra/server/reset-demo.sh:/checks/reset-demo.sh:ro" "$AMAZONLINUX_IMAGE" bash -euo pipefail -c '
fake=/tmp/fake; mkdir -p "$fake/bin" /opt/cruise-portal
printf "name: test\n" >/opt/cruise-portal/compose.cloud.yaml
printf "#!/bin/bash\n" >/opt/cruise-portal/reset-demo.sh
mkdir -p /etc/systemd/system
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
  # Read the password like the real docker login. Otherwise aws can fail with a broken pipe.
  *" login "*) cat >/dev/null ;;
  *" pull "*) [[ "${FAKE_PULL:-ok}" == fail ]] && exit 1 ;;
  *" logs "*) echo "Successfully applied 14 migrations to schema \"public\"" ;;
  *" ps "*) echo "backend running" ;;
  *" run "*) for a in "$@"; do [[ "$a" == --env-file ]] && next=1 && continue; [[ -n "${next:-}" ]] && cp "$a" /tmp/fake/seeder.env && next=; done ;;
esac
exit 0
STUB
cat >"$fake/bin/systemctl" <<"STUB"
#!/usr/bin/env bash
echo "systemctl $*" >>/tmp/fake/calls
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
grep -qx "FIXTURES_IMAGE=$registry/cruise-portal-fixtures:$first" "$env" || fail "fixtures image"
grep -q "docker pull -q $registry/cruise-portal-fixtures:$first" /tmp/fake/calls || fail "fixtures pull"
grep -qx "OnCalendar=\*-\*-\* 08,12,16:35:00 Asia/Kuala_Lumpur" /etc/systemd/system/cruise-portal-demo-reset.timer || fail "reset timer"
grep -q "systemctl enable --now cruise-portal-demo-reset.timer" /tmp/fake/calls || fail "timer enabled"
! compgen -G "/opt/cruise-portal/.staging.*" >/dev/null || fail "staging folder left"
pass "first deploy writes 0400 files with the right owners, keeps values out of the output, signs out of ECR, pulls the fixtures image, and installs the reset timer"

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

# 4a. The real systemd of the server parses the generated schedule (systemd 252 on Amazon Linux 2023).
dnf install -y -q systemd >/dev/null 2>&1 || fail "systemd install"
schedule=$(sed -n "s/^OnCalendar=//p" /etc/systemd/system/cruise-portal-demo-reset.timer)
systemd-analyze calendar --iterations=3 "$schedule" >/tmp/calendar 2>&1 || { cat /tmp/calendar; fail "systemd rejects the schedule"; }
# 08:35, 12:35, and 16:35 Asia/Kuala_Lumpur are 00:35, 04:35, and 08:35 UTC.
[[ "$(grep -oE "[0-9]{2}:[0-9]{2}:00 UTC" /tmp/calendar | sort -u | tr "\n" " ")" == "00:35:00 UTC 04:35:00 UTC 08:35:00 UTC " ]] \
  || { cat /tmp/calendar; fail "schedule times"; }
pass "the real systemd parses the reset schedule as 08:35, 12:35, and 16:35 Asia/Kuala_Lumpur"

# 5. The reset script runs the deployed fixtures image with a private env file.
: >/tmp/fake/calls
bash /checks/reset-demo.sh >/tmp/out 2>&1 || { cat /tmp/out; fail "reset"; }
grep -q "^RESET_RESULT=success$" /tmp/out || fail "reset result"
grep -q "docker run --rm --network cruise-portal-cloud_default --user 10001:10001 --env-file .* $registry/cruise-portal-fixtures:$second" /tmp/fake/calls || fail "seeder run (the latest deployed tag)"
grep -q "fictional-value" /tmp/fake/calls && fail "a value is in a command argument"
grep -q "fictional-value" /tmp/out && fail "a value is in the output"
grep -qx "SPRING_DATASOURCE_PASSWORD=fictional-value-for-postgres-password" /tmp/fake/seeder.env || fail "seeder password"
compgen -G "/tmp/tmp.*/seeder.env" >/dev/null && fail "the env file was not deleted"
pass "the reset runs the fixtures image on the server network with a private env file, and prints no value"
'
