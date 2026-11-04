#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
source tests/ci/tools.sh
rm -rf reports/security
mkdir -p reports/security
scan_input=$(mktemp -d)
tracked_source=$(mktemp -d)
mkdir -p "$scan_input/npm" "$scan_input/java"
backend_container=''
completed=false
# ShellCheck 0.10 does not follow this EXIT trap after the explicit exit below.
# shellcheck disable=SC2317
cleanup() {
  local result=$?
  if [[ "$completed" != true && "$result" == 0 ]]; then result=1; fi
  if [[ -n "$backend_container" ]]; then docker rm -f "$backend_container" >/dev/null || true; fi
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

docker build --target build -t cruise-portal-security-backend backend
backend_container=$(docker create cruise-portal-security-backend true)
docker cp "$backend_container:/workspace/target/cruise-portal-0.0.1-SNAPSHOT.jar" "$scan_input/java/backend.jar"
docker rm "$backend_container" >/dev/null
backend_container=''
for package in frontend/passenger frontend/staff tests/e2e tests/quality tools/swagger-ui; do
  mkdir -p "$scan_input/npm/$package"
  cp "$package/package-lock.json" "$scan_input/npm/$package/"
done

# Inputs contain no ignore files. Exit zero only collects the full report.
# The policy below rejects every finding, including findings without a fix.
for kind in npm jar; do
  mode=fs
  directory=npm
  package_flags=(--include-dev-deps)
  if [[ "$kind" == jar ]]; then mode=rootfs; directory=java; package_flags=(--pkg-types library); fi
  scanner_result=0
  docker run --rm -v "$scan_input/$directory:/scan:ro" -v "$PWD/reports/security:/reports" \
    -v cruise-portal-trivy-cache:/root/.cache/trivy "$TRIVY_IMAGE" "$mode" /scan \
    --scanners vuln "${package_flags[@]}" --ignore-unfixed=false --ignorefile /dev/null --no-progress \
    --severity UNKNOWN,LOW,MEDIUM,HIGH,CRITICAL --exit-code 0 --format json --output "/reports/trivy-$kind.json" \
    >"reports/security/trivy-$kind.log" 2>&1 || scanner_result=$?
  if (( scanner_result != 0 )); then
    result=1
    echo "Trivy $kind scanner failed with exit code $scanner_result" | tee "reports/security/policy-$kind.log"
  else
    docker run --rm -v "$PWD:/repo:ro" -w /repo "$NODE_IMAGE" \
      node tests/ci/security-policy.mjs "reports/security/trivy-$kind.json" "$kind" \
      >"reports/security/policy-$kind.log" 2>&1 || result=1
    cat "reports/security/policy-$kind.log"
  fi
done
if (( result != 0 )); then
  echo 'Security checks failed. Review the redacted reports.' >&2
fi
completed=true
exit "$result"
