#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
source tests/ci/tools.sh
rm -rf reports/security-checks
mkdir -p reports/security-checks
fixture=$(mktemp -d)
trap 'rm -rf "$fixture"' EXIT

docker run --rm -v "$PWD:/repo:ro" -w /repo "$NODE_IMAGE" node --test tests/ci/security-policy.test.mjs \
  | tee reports/security-checks/policy-tests.log

# This synthetic token exists exclusively in a disposable automated test.
printf 'token = "ghp_%s"\n' 'aB3dE6gH9jK2mN5pQ8sT1vW4yZ7cF0iL3oR6' >"$fixture/synthetic.txt"
code=0
docker run --rm -v "$fixture:/fixture:ro" -v "$PWD/reports/security-checks:/reports" "$GITLEAKS_IMAGE" \
  dir /fixture --redact=100 --report-format json --report-path /reports/synthetic-secret.json \
  >reports/security-checks/synthetic-secret.log 2>&1 || code=$?
if (( code != 1 )); then
  echo 'ERROR: Gitleaks did not reject the synthetic secret' >&2
  exit 1
fi
docker run --rm -v "$PWD:/repo:ro" -w /repo "$NODE_IMAGE" node --input-type=module -e '
import { readFileSync } from "node:fs";
import assert from "node:assert/strict";
const report = JSON.parse(readFileSync("reports/security-checks/synthetic-secret.json", "utf8"));
assert.ok(report.length > 0);
for (const finding of report) assert.match(finding.Secret, /REDACTED/);
'

# An input error must fail the scanner, rather than create a passing report.
code=0
docker run --rm "$TRIVY_IMAGE" fs /missing-f03-fixture --skip-db-update --skip-java-db-update \
  --scanners vuln >reports/security-checks/scanner-error.log 2>&1 || code=$?
if (( code == 0 )); then
  echo 'ERROR: Trivy accepted a scanner error' >&2
  exit 1
fi
echo 'PASS: synthetic secrets are rejected and redacted; scanner errors fail'
