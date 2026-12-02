#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
source tests/ci/tools.sh
rm -rf reports/security
mkdir -p reports/security
scan_input=$(mktemp -d)
tracked_source=$(mktemp -d)
mkdir -p "$scan_input/npm" "$scan_input/java" "$scan_input/fixtures" "$scan_input/images"
temp_containers=()
completed=false
# ShellCheck 0.10 does not follow this EXIT trap after the explicit exit below.
# shellcheck disable=SC2317
cleanup() {
  local result=$?
  if [[ "$completed" != true && "$result" == 0 ]]; then result=1; fi
  for cid in "${temp_containers[@]}"; do
    docker rm -f "$cid" >/dev/null 2>&1 || true
  done
  rm -rf "$scan_input" "$tracked_source"
  exit "$result"
}
trap 'cleanup' EXIT
result=0

# Do not scan ignored local configuration or upload source archives.
git ls-files -z --cached --others --exclude-standard | while IFS= read -r -d '' source_path; do
  # Unstaged deletions remain in the index, but are not part of the current source.
  if [[ -e "$source_path" || -L "$source_path" ]]; then
    printf '%s\0' "$source_path"
  fi
done | tar --null -T - -cf - | tar -xf - -C "$tracked_source"
docker run --rm -v "$tracked_source:/source:ro" -v "$PWD/reports/security:/reports" "$GITLEAKS_IMAGE" \
  dir /source --redact=100 --report-format json --report-path /reports/secrets-source.json \
  >reports/security/secrets-source.log 2>&1 || result=1
docker run --rm --entrypoint sh -v "$PWD:/repo:ro" -v "$PWD/reports/security:/reports" "$GITLEAKS_IMAGE" -eu -c '
git config --global --add safe.directory /repo
gitleaks git /repo --redact=100 --report-format json --report-path /reports/secrets-history.json
' >reports/security/secrets-history.log 2>&1 || result=1

# Tier 1 inputs: backend.jar, /opt/fixture-libs, and all five npm lockfiles (strict zero-CVE).
docker build --target build -t cruise-portal-security-backend backend
backend_container=$(docker create cruise-portal-security-backend true)
temp_containers+=("$backend_container")
docker cp "$backend_container:/workspace/target/cruise-portal-0.0.1-SNAPSHOT.jar" "$scan_input/java/backend.jar"

docker build --target fixtures -t cruise-portal-security-fixtures backend
fixtures_container=$(docker create cruise-portal-security-fixtures true)
temp_containers+=("$fixtures_container")
docker cp "$fixtures_container:/app/libs/." "$scan_input/fixtures/"

for package in frontend/passenger frontend/staff tests/e2e tests/quality tools/swagger-ui; do
  mkdir -p "$scan_input/npm/$package"
  cp "$package/package-lock.json" "$scan_input/npm/$package/"
done

# Tier 2 inputs: built runtime container images for OS-package vulnerability scanning (SEC-10).
docker build --target runtime -t cruise-portal-security-backend-runtime backend
docker save -o "$scan_input/images/backend-runtime.tar" cruise-portal-security-backend-runtime

docker build --target demo-runtime --build-arg APP=passenger -t cruise-portal-security-frontend-runtime frontend
docker save -o "$scan_input/images/frontend-runtime.tar" cruise-portal-security-frontend-runtime

# Inputs contain no ignore files. Exit zero only collects the full report.
# Tier 1 policy rejects every library finding (UNKNOWN..CRITICAL), including findings without a fix.
run_fs_scan() {
  local name=$1 mode=$2 directory=$3 policy_kind=$4
  shift 4
  local scanner_result=0
  docker run --rm -v "$scan_input/$directory:/scan:ro" -v "$PWD/reports/security:/reports" \
    -v cruise-portal-trivy-cache:/root/.cache/trivy "$TRIVY_IMAGE" "$mode" /scan \
    --scanners vuln "$@" --ignore-unfixed=false --ignorefile /dev/null --no-progress \
    --severity UNKNOWN,LOW,MEDIUM,HIGH,CRITICAL --exit-code 0 --format json --output "/reports/trivy-$name.json" \
    >"reports/security/trivy-$name.log" 2>&1 || scanner_result=$?
  if (( scanner_result != 0 )); then
    result=1
    echo "Trivy $name scanner failed with exit code $scanner_result" | tee "reports/security/policy-$name.log"
  else
    docker run --rm -v "$PWD:/repo:ro" -w /repo "$NODE_IMAGE" \
      node tests/ci/security-policy.mjs "reports/security/trivy-$name.json" "$policy_kind" \
      >"reports/security/policy-$name.log" 2>&1 || result=1
    cat "reports/security/policy-$name.log"
  fi
}

run_fs_scan npm fs npm npm --include-dev-deps
run_fs_scan jar rootfs java jar --pkg-types library
run_fs_scan fixtures rootfs fixtures jar --pkg-types library

# Tier 2 policy saves complete OS reports and fails on any fixable HIGH or CRITICAL OS vulnerability.
for image_name in backend-runtime frontend-runtime; do
  scanner_result=0
  docker run --rm -v "$scan_input/images:/images:ro" -v "$PWD/reports/security:/reports" \
    -v cruise-portal-trivy-cache:/root/.cache/trivy "$TRIVY_IMAGE" image --input "/images/$image_name.tar" \
    --scanners vuln --pkg-types os --ignore-unfixed=false --ignorefile /dev/null --no-progress \
    --severity UNKNOWN,LOW,MEDIUM,HIGH,CRITICAL --exit-code 0 --format json --output "/reports/trivy-os-$image_name.json" \
    >"reports/security/trivy-os-$image_name.log" 2>&1 || scanner_result=$?
  if (( scanner_result != 0 )); then
    result=1
    echo "Trivy os-$image_name scanner failed with exit code $scanner_result" | tee "reports/security/policy-os-$image_name.log"
  else
    docker run --rm -v "$PWD:/repo:ro" -w /repo "$NODE_IMAGE" \
      node tests/ci/security-policy.mjs "reports/security/trivy-os-$image_name.json" os \
      >"reports/security/policy-os-$image_name.log" 2>&1 || result=1
    cat "reports/security/policy-os-$image_name.log"
  fi
done

if (( result != 0 )); then
  echo 'Security checks failed. Review the redacted reports.' >&2
fi
completed=true
exit "$result"
