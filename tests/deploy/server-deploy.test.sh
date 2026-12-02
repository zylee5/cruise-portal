#!/usr/bin/env bash
# Check the demo server deploy scripts as root on Amazon Linux 2023 (F-10.7, F-10.9, and ENV-01).
# Fake aws and docker commands replace AWS and the containers. All values are fictional.
# Run: bash tests/deploy/server-deploy.test.sh
set -euo pipefail
cd "$(dirname "$0")/../.."
source tests/ci/tools.sh

docker run --rm -i -v "$PWD/infra/demo/server:/checks/infra/demo/server:ro" \
  -v "$PWD/infra/demo/compose.yaml:/checks/infra/demo/compose.yaml:ro" \
  -v "$PWD/infra/demo/terraform/ssm.tf:/checks/infra/demo/terraform/ssm.tf:ro" \
  -v "$PWD/infra/demo/terraform/deploy-role.tf:/checks/infra/demo/terraform/deploy-role.tf:ro" \
  -v "$PWD/infra/demo/terraform/storage.tf:/checks/infra/demo/terraform/storage.tf:ro" \
  -v "$PWD/.github/workflows/reset-demo.yml:/checks/.github/workflows/reset-demo.yml:ro" \
  "$AMAZONLINUX_IMAGE" bash -euo pipefail -s <<'TEST'
fake=/tmp/fake; mkdir -p "$fake/bin" /opt/cruise-portal
mkdir -p /etc/systemd/system
cat >"$fake/bin/aws" <<"STUB"
#!/usr/bin/env bash
set -eu
echo "aws $*" >>/tmp/fake/calls
case "$1 $2" in
  "ssm send-command")
    doc=""
    params=""
    shift 2
    while (( $# > 0 )); do
      case "$1" in
        --document-name) doc=$2; shift 2 ;;
        --parameters) params=${2#file://}; shift 2 ;;
        *) shift ;;
      esac
    done
    [[ "$doc" == "cruise-portal-demo-deploy" ]] || { echo "unexpected SSM document: $doc" >&2; exit 254; }
    python3 - "$params" <<'PY'
import json, os, re, shutil, subprocess, sys

with open(sys.argv[1]) as source:
    data = json.load(source)
assert set(data.keys()) == {"DeployTag", "Registry"}, f"unexpected SSM parameters: {data.keys()}"
tag = data["DeployTag"][0]
registry = data["Registry"][0]
assert re.fullmatch(r"[0-9a-f]{40}", tag), f"invalid DeployTag: {tag}"
assert re.fullmatch(r"[0-9]{12}\.dkr\.ecr\.ap-southeast-1\.amazonaws\.com", registry), f"invalid Registry: {registry}"

# Simulate the Terraform-managed cruise-portal-demo-deploy document writing the 7 server files atomically under umask 077.
os.umask(0o077)
app = "/opt/cruise-portal"
os.makedirs(app, exist_ok=True)
os.chmod(app, 0o711)
files = [
    ("compose.yaml", "/checks/infra/demo/compose.yaml", 0o400),
    ("deploy.sh", "/checks/infra/demo/server/deploy.sh", 0o500),
    ("reset-demo.sh", "/checks/infra/demo/server/reset-demo.sh", 0o500),
    ("cloudwatch-agent.json", "/checks/infra/demo/server/cloudwatch-agent.json", 0o400),
    ("backup.sh", "/checks/infra/demo/server/backup.sh", 0o500),
    ("refresh-menu-identity.sh", "/checks/infra/demo/server/refresh-menu-identity.sh", 0o500),
    ("staff-cli.sh", "/checks/infra/demo/server/staff-cli.sh", 0o500),
]
for name, src, mode in files:
    tmp = f"{app}/.{name}.new"
    shutil.copyfile(src, tmp)
    os.chmod(tmp, mode)
    os.replace(tmp, f"{app}/{name}")

env = dict(os.environ, DEPLOY_TAG=tag, REGISTRY=registry)
with open("/tmp/fake/server-output", "w") as output:
    result = subprocess.run(["bash", f"{app}/deploy.sh"], env=env, stdout=output, stderr=subprocess.STDOUT)
with open("/tmp/fake/server-status", "w") as status:
    print("Success" if result.returncode == 0 else "Failed", file=status)
PY
    echo fictional-command-id ;;
  "ssm get-command-invocation")
    while [[ "$1" != --query ]]; do shift; done
    if [[ "$2" == Status ]]; then cat /tmp/fake/server-status; else cat /tmp/fake/server-output; fi ;;
  "ssm get-parameters-by-path")
    [[ "${FAKE_AWS:-ok}" == error ]] && { echo "AccessDenied" >&2; exit 254; }
    for name in postgres-user postgres-password staff-encryption-key staff-matching-key passenger-pin-lookup-key cloudflare-tunnel-token; do
      [[ "${FAKE_AWS:-ok}" == missing && "$name" == staff-matching-key ]] && continue
      printf "/cruise-portal/demo/%s\tfictional-value-for-%s\n" "$name" "$name"
    done ;;
  "sts assume-role")
    [[ "${FAKE_STS:-ok}" != error ]] || exit 254
    printf '{"Version":1,"AccessKeyId":"fictional-access","SecretAccessKey":"fictional-secret","SessionToken":"%s","Expiration":"2099-01-01T00:00:00Z"}\n' "${FAKE_SESSION:-fictional-initial}" ;;
  "ecr get-login-password") echo fictional-ecr-password ;;
  "s3 cp")
    [[ "${FAKE_BACKUP:-ok}" != upload-error ]] || exit 254
    cp "$3" /tmp/fake/backup.tar ;;
esac
STUB
cat >"$fake/bin/docker" <<"STUB"
#!/usr/bin/env bash
echo "docker $*" >>/tmp/fake/calls
case " $* " in
  # Read the password like the real docker login. Otherwise aws can fail with a broken pipe.
  *" login "*) cat >/dev/null ;;
  *" pull "*) [[ "${FAKE_PULL:-ok}" == fail ]] && exit 1 ;;
  # ENV-01: the old cruise-portal-cloud project exists while /tmp/fake/old-project exists.
  *" ps -aq --filter label=com.docker.compose.project=cruise-portal-cloud "*) [[ -f /tmp/fake/old-project ]] && echo fictional-old-container ;;
  *" volume inspect cruise-portal-cloud_postgres-data "* | *" network inspect cruise-portal-cloud_default "*) [[ -f /tmp/fake/old-project ]] || exit 1 ;;
  *" volume rm cruise-portal-cloud_postgres-data "*) rm -f /tmp/fake/old-project ;;
  *" logs "*) echo "Successfully applied 14 migrations to schema \"public\"" ;;
  *" ps "*) echo "backend running" ;;
  *" exec -T postgres "*)
    [[ "${FAKE_BACKUP:-ok}" != dump-error ]] || exit 1
    printf "fictional-database-dump" ;;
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
cat >"$fake/bin/rpm" <<"STUB"
#!/usr/bin/env bash
if [[ "$*" == "-q amazon-cloudwatch-agent" ]]; then
  [[ -x /opt/aws/amazon-cloudwatch-agent/bin/amazon-cloudwatch-agent-ctl ]]
else
  exec /usr/bin/rpm "$@"
fi
STUB
cat >"$fake/bin/dnf" <<"STUB"
#!/usr/bin/env bash
set -eu
if [[ "$*" == "install -y -q amazon-cloudwatch-agent" ]]; then
  echo "dnf $*" >>/tmp/fake/calls
  bin=/opt/aws/amazon-cloudwatch-agent/bin
  mkdir -p "$bin"
  cat >"$bin/amazon-cloudwatch-agent-ctl" <<"AGENT"
#!/usr/bin/env bash
echo "amazon-cloudwatch-agent-ctl $*" >>/tmp/fake/calls
AGENT
  chmod +x "$bin/amazon-cloudwatch-agent-ctl"
else
  exec /usr/bin/dnf "$@"
fi
STUB
chmod +x "$fake/bin/"*
export PATH="$fake/bin:$PATH"
registry=123456789012.dkr.ecr.ap-southeast-1.amazonaws.com
first=1111111111111111111111111111111111111111
second=2222222222222222222222222222222222222222
pass() { echo "PASS: $*"; }
fail() { echo "FAIL: $*"; exit 1; }
run() { DEPLOY_TAG=$1 REGISTRY=$registry bash /checks/infra/demo/server/deploy.sh >/tmp/out 2>&1; }

# 0. The server before ENV-01: the old project, its env file, and its Compose file (F-10 contract, Decision 14).
old=0000000000000000000000000000000000000000
touch /tmp/fake/old-project
printf 'BACKEND_IMAGE=%s/cruise-portal-backend:%s\n' "$registry" "$old" >/opt/cruise-portal/cloud.env
echo 'name: cruise-portal-cloud' >/opt/cruise-portal/compose.cloud.yaml

# 1. First deploy, with the files sent by the Deploy workflow.
INSTANCE_ID=i-fictional REGISTRY=$registry TAG=$first AWS_REGION=ap-southeast-1 GITHUB_OUTPUT=/tmp/fake/github-output \
  bash /checks/infra/demo/server/send-deploy.sh >/tmp/out 2>&1 || { cat /tmp/out; fail "first deploy"; }
grep -q "^PREVIOUS_TAG=$old$" /tmp/out && grep -q "^DEPLOY_RESULT=success$" /tmp/out || fail "first deploy output"
grep -q "fictional-value" /tmp/out && fail "a parameter value is in the output"
env=/opt/cruise-portal/demo.env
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
[[ $(sha256sum </checks/infra/demo/server/backup.sh) == "$(sha256sum </opt/cruise-portal/backup.sh)" ]] || fail "backup script shipped"
[[ $(stat -c "%a %u" /opt/cruise-portal/backup.sh) == "500 0" ]] || fail "backup script mode or owner"
[[ $(sha256sum </checks/infra/demo/server/staff-cli.sh) == "$(sha256sum </opt/cruise-portal/staff-cli.sh)" ]] || fail "staff CLI script shipped"
[[ $(stat -c "%a %u" /opt/cruise-portal/staff-cli.sh) == "500 0" ]] || fail "staff CLI script mode or owner"
grep -Fxq "StandardOutput=null" /etc/systemd/system/cruise-portal-backup.service || fail "backup service suppresses journal stdout"
grep -Fxq "ExecStart=/bin/bash /opt/cruise-portal/backup.sh" /etc/systemd/system/cruise-portal-backup.service || fail "backup service"
grep -Fxq "Persistent=false" /etc/systemd/system/cruise-portal-backup.timer || fail "backup timer catches up after a stop"
grep -Fxq "systemctl enable --now cruise-portal-backup.timer" /tmp/fake/calls || fail "backup timer enabled"
[[ $(sha256sum </checks/infra/demo/server/cloudwatch-agent.json) == "$(sha256sum </opt/cruise-portal/cloudwatch-agent.json)" ]] \
  || fail "CloudWatch configuration shipped"
grep -Fxq "dnf install -y -q amazon-cloudwatch-agent" /tmp/fake/calls || fail "CloudWatch agent installed"
agent_call="amazon-cloudwatch-agent-ctl -a fetch-config -m ec2 -c file:/opt/cruise-portal/cloudwatch-agent.json -s"
grep -Fxq "$agent_call" /tmp/fake/calls || fail "CloudWatch agent configured and started"
! compgen -G "/opt/cruise-portal/.staging.*" >/dev/null || fail "staging folder left"
pass "first deploy ships the backup and agent files, protects secrets, installs both timers, and starts the agent"

# 1a. ENV-01 cutover: the first deploy deletes the old project before the new project starts.
down_line=$(grep -nF "docker compose -p cruise-portal-cloud down --volumes --remove-orphans" /tmp/fake/calls | cut -d: -f1)
up_line=$(grep -nE "^docker compose --env-file /opt/cruise-portal/demo.env -f /opt/cruise-portal/compose.yaml up -d" /tmp/fake/calls | cut -d: -f1)
[[ -n "$down_line" && -n "$up_line" ]] && (( down_line < up_line )) || fail "old project stopped before the new project starts"
grep -Fxq "docker volume rm cruise-portal-cloud_postgres-data" /tmp/fake/calls || fail "old database volume deleted"
[[ ! -e /opt/cruise-portal/cloud.env && ! -e /opt/cruise-portal/compose.cloud.yaml ]] || fail "old env file or Compose file left"
[[ -f /opt/cruise-portal/compose.yaml ]] || fail "new Compose file shipped"
calls_before_second=$(wc -l </tmp/fake/calls)
pass "first deploy reports the old tag, deletes the old project and its files, then starts cruise-portal-demo"

# 2. Second deploy reports the previous tag.
run "$second" || fail "second deploy"
grep -q "^PREVIOUS_TAG=$first$" /tmp/out || fail "previous tag"
tail -n +"$((calls_before_second + 1))" /tmp/fake/calls | grep -E "compose -p cruise-portal-cloud|(volume|network) rm " \
  && fail "second deploy deleted the old project again"
[[ $(grep -Fxc "dnf install -y -q amazon-cloudwatch-agent" /tmp/fake/calls) == 1 ]] || fail "CloudWatch agent reinstalled"
[[ $(grep -Fxc "$agent_call" /tmp/fake/calls) == 2 ]] || fail "CloudWatch configuration not loaded again"
pass "second deploy reports the previous tag, finds no old project, and loads the agent configuration again without reinstalling"

# 3. Failures change nothing and start no container.
before=$(sha256sum "$env")
for case in "FAKE_AWS=error:Cannot read the parameters" "FAKE_AWS=missing:Missing parameters: staff-matching-key" "FAKE_PULL=fail:Cannot pull the images"; do
  setting=${case%%:*}; expected=${case#*:}
  : >/tmp/fake/calls
  if env "$setting" DEPLOY_TAG=3333333333333333333333333333333333333333 REGISTRY=$registry bash /checks/infra/demo/server/deploy.sh >/tmp/out 2>&1; then fail "$setting succeeded"; fi
  grep -q "$expected" /tmp/out || { cat /tmp/out; fail "$setting message"; }
  grep -q " up " /tmp/fake/calls && fail "$setting started containers"
  [[ $(sha256sum "$env") == "$before" ]] || fail "$setting changed the env file"
  ! compgen -G "/opt/cruise-portal/.staging.*" >/dev/null || fail "$setting left a staging folder"
done
pass "a parameter error, a missing parameter, and a pull failure change nothing"

# 4. Input checks.
if DEPLOY_TAG=main REGISTRY=$registry bash /checks/infra/demo/server/deploy.sh >/tmp/out 2>&1; then fail "short tag accepted"; fi
if DEPLOY_TAG=$first REGISTRY=evil.example bash /checks/infra/demo/server/deploy.sh >/tmp/out 2>&1; then fail "other registry accepted"; fi
pass "a tag that is not a full SHA and a registry outside ECR are refused"

# 4a. The real systemd of the server parses every generated OnCalendar value.
dnf install -y -q systemd tar >/dev/null 2>&1 || fail "systemd or tar install"
identity=/opt/cruise-portal/menu-identity
[[ $(stat -c "%a %u" "$identity/session.json") == "400 10001" ]] || fail "menu session mode"
grep -Fxq 'credential_process = /bin/cat /run/menu-identity/session.json' "$identity/config" || fail "menu profile"
grep -Fxq 'OnUnitActiveSec=10min' /etc/systemd/system/cruise-portal-menu-identity.timer || fail "menu renewal interval"
before_session=$(sha256sum "$identity/session.json")
if FAKE_STS=error bash /opt/cruise-portal/refresh-menu-identity.sh fictional-role; then fail "failed renewal accepted"; fi
[[ $(sha256sum "$identity/session.json") == "$before_session" ]] || fail "failed renewal replaced credentials"
FAKE_SESSION=fictional-renewed bash /opt/cruise-portal/refresh-menu-identity.sh fictional-role
grep -q 'fictional-renewed' "$identity/session.json" || fail "successful renewal kept old session"
[[ $(stat -c "%a %u" "$identity/session.json") == "400 10001" ]] || fail "renewal changed session permissions"
for timer in /etc/systemd/system/cruise-portal-{demo-reset,backup}.timer; do
  mapfile -t schedules < <(sed -n "s/^OnCalendar=//p" "$timer")
  (( ${#schedules[@]} > 0 )) || fail "no calendar schedule in $timer"
  # Start on Friday to check that the backup schedule also includes manually started weekends.
  TZ=UTC systemd-analyze calendar --base-time="2026-11-27 00:00:00 UTC" --iterations=3 "${schedules[@]}" \
    >/tmp/calendar 2>&1 || { cat /tmp/calendar; fail "systemd rejects $timer"; }
  times=$(grep -oE "[0-9]{4}-[0-9]{2}-[0-9]{2} [0-9]{2}:[0-9]{2}:00 UTC" /tmp/calendar | paste -sd ' ')
  case "${timer##*/}" in
    cruise-portal-demo-reset.timer) expected="2026-11-27 00:35:00 UTC 2026-11-27 04:35:00 UTC 2026-11-27 08:35:00 UTC" ;;
    cruise-portal-backup.timer) expected="2026-11-27 11:30:00 UTC 2026-11-28 11:30:00 UTC 2026-11-29 11:30:00 UTC" ;;
    *) fail "no expected schedule for $timer" ;;
  esac
  [[ "$times" == "$expected" ]] || { cat /tmp/calendar; fail "schedule times for $timer"; }
done
pass "systemd parses both timers at the expected times, including 19:30 Asia/Kuala_Lumpur on weekends"

# 5. The reset script runs the deployed fixtures image with a private env file.
: >/tmp/fake/calls
bash /opt/cruise-portal/reset-demo.sh >/tmp/out 2>&1 || { cat /tmp/out; fail "reset"; }
grep -q "^RESET_RESULT=success$" /tmp/out || fail "reset result"
grep -q "docker run --rm --network cruise-portal-demo_default --user 10001:10001 --env-file .* $registry/cruise-portal-fixtures:$second" /tmp/fake/calls || fail "seeder run (the latest deployed tag)"
grep -q "fictional-value" /tmp/fake/calls && fail "a value is in a command argument"
grep -q "fictional-value" /tmp/out && fail "a value is in the output"
grep -qx "SPRING_DATASOURCE_PASSWORD=fictional-value-for-postgres-password" /tmp/fake/seeder.env || fail "seeder password"
compgen -G "/tmp/tmp.*/seeder.env" >/dev/null && fail "the env file was not deleted"
pass "the reset runs the fixtures image on the server network with a private env file, and prints no value"

# 6. The installed backup script writes one encrypted archive before it publishes success.
: >/tmp/fake/calls
bash /opt/cruise-portal/backup.sh >/tmp/out 2>&1 || { cat /tmp/out; fail "backup"; }
grep -Fxq "BACKUP_RESULT=success" /tmp/out || fail "backup result"
grep -q "fictional-" /tmp/out && fail "backup prints a private value"
backup="$(sed -n "s/^BACKUP_OBJECT=//p" /tmp/out)"
s3_call="aws s3 cp /opt/cruise-portal/.backup."
grep -F "$s3_call" /tmp/fake/calls | grep -Fq "/backup.tar s3://cruise-portal-backups-ba4468/$backup --region ap-southeast-1 --sse AES256 --only-show-errors" \
  || fail "backup upload"
metric_call="aws cloudwatch put-metric-data --namespace CruisePortal --metric-name BackupSuccess --value 1 --unit Count --region ap-southeast-1"
mapfile -t backup_calls < <(grep -E "^aws (s3|cloudwatch) " /tmp/fake/calls)
[[ ${#backup_calls[@]} == 2 && "${backup_calls[0]}" == "$s3_call"* && "${backup_calls[1]}" == "$metric_call" ]] || fail "backup order"
[[ $(tar -tf /tmp/fake/backup.tar) == $'database.dump\nstaff-encryption.key\nstaff-matching.key\npassenger-pin-lookup.key' ]] \
  || fail "backup archive members"
! compgen -G "/opt/cruise-portal/.backup.*" >/dev/null || fail "backup scratch files left"
pass "backup uploads the dump and three keys together and publishes success after upload"

archive_digest=$(sha256sum </tmp/fake/backup.tar)
for failure in dump-error upload-error; do
  : >/tmp/fake/calls
  if FAKE_BACKUP=$failure bash /opt/cruise-portal/backup.sh >/tmp/out 2>&1; then fail "$failure succeeded"; fi
  grep -Fxq "$metric_call" /tmp/fake/calls && fail "$failure published success"
  [[ $(sha256sum </tmp/fake/backup.tar) == "$archive_digest" ]] || fail "$failure changed the earlier backup"
  ! compgen -G "/opt/cruise-portal/.backup.*" >/dev/null || fail "$failure left backup scratch files"
done
pass "dump and upload failures preserve the earlier backup, clean up scratch files, and publish no success metric"

# 7. The installed staff CLI wrapper invokes the deployed backend runtime image without dependencies.
: >/tmp/fake/calls
bash /opt/cruise-portal/staff-cli.sh reset-password STAFF-000001 </dev/null >/tmp/out 2>&1 || { cat /tmp/out; fail "staff-cli"; }
grep -Fxq "docker compose --env-file /opt/cruise-portal/demo.env -f /opt/cruise-portal/compose.yaml run --rm --no-deps -T backend cli reset-password STAFF-000001" /tmp/fake/calls \
  || fail "staff-cli invocation"
pass "staff-cli invokes the deployed backend runtime image with --no-deps and -T when non-interactive"

# 8. SEC-10: custom SSM documents replace AWS-RunShellScript, send-deploy.sh validates inputs, and backups bucket enables versioning.
if INSTANCE_ID=i-fictional REGISTRY=$registry TAG=not-a-sha AWS_REGION=ap-southeast-1 GITHUB_OUTPUT=/tmp/fake/github-output \
  bash /checks/infra/demo/server/send-deploy.sh >/tmp/out 2>&1; then fail "send-deploy accepted short tag"; fi
if INSTANCE_ID=i-fictional REGISTRY=evil.example TAG=$first AWS_REGION=ap-southeast-1 GITHUB_OUTPUT=/tmp/fake/github-output \
  bash /checks/infra/demo/server/send-deploy.sh >/tmp/out 2>&1; then fail "send-deploy accepted invalid registry"; fi
for file in /checks/infra/demo/terraform/deploy-role.tf /checks/infra/demo/server/send-deploy.sh /checks/.github/workflows/reset-demo.yml; do
  grep -Fq "AWS-RunShellScript" "$file" && fail "$file still references AWS-RunShellScript"
done
grep -Fq "cruise-portal-demo-reset" /checks/.github/workflows/reset-demo.yml || fail "reset-demo.yml does not target custom SSM document"
grep -Fq "cruise-portal-demo-deploy" /checks/infra/demo/terraform/ssm.tf || fail "ssm.tf missing demo deploy document"
grep -Fq "cruise-portal-demo-reset" /checks/infra/demo/terraform/ssm.tf || fail "ssm.tf missing demo reset document"
grep -Fq "aws_s3_bucket_versioning" /checks/infra/demo/terraform/storage.tf || fail "storage.tf missing backups versioning"
grep -Fq "noncurrent_version_expiration" /checks/infra/demo/terraform/storage.tf || fail "storage.tf missing noncurrent expiration"
pass "SEC-10 custom SSM documents, input checks, and backups bucket versioning verified"
TEST
