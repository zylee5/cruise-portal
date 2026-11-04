#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
source tests/ci/tools.sh
source tests/ci/common.sh
rm -rf reports/quality
mkdir -p reports/quality

docker run --rm -v "$PWD:/repo:ro" -w /repo "$ACTIONLINT_IMAGE" -color 2>&1 | tee reports/quality/actionlint.log
docker run --rm --entrypoint sh -v "$PWD:/repo:ro" -w /repo "$ACTIONLINT_IMAGE" \
  -c 'shellcheck --external-sources --source-path=/repo tests/ci/*.sh tests/local/*.sh' 2>&1 | tee reports/quality/shellcheck.log
docker build -t cruise-portal-quality tests/quality
docker run --rm -v "$PWD:/repo:ro" cruise-portal-quality frontend tests tools/swagger-ui 2>&1 | tee reports/quality/eslint.log
"${compose[@]}" build backend-test
run_service quality/backend backend-test /workspace/target mvn -B checkstyle:check

# Exercise the real lint rules against disposable source fixtures.
if printf '%s\n' 'const unused: number = 1;' | docker run --rm -i -v "$PWD:/repo:ro" cruise-portal-quality \
  --stdin --stdin-filename frontend/passenger/src/CiViolation.ts >reports/quality/eslint-fixture.log 2>&1; then
  echo 'ERROR: ESLint accepted an unused TypeScript variable' >&2
  exit 1
fi
grep -q '@typescript-eslint/no-unused-vars' reports/quality/eslint-fixture.log

result=0
run_service quality/java-fixture backend-test /workspace/target sh -eu -c '
printf "%s\n" "package com.cruiseportal;" "import java.util.*;" "class CiLintViolation {}" > src/test/java/com/cruiseportal/CiLintViolation.java
mvn -B checkstyle:check
' || result=$?
if (( result == 0 )); then
  echo 'ERROR: Checkstyle accepted a wildcard import' >&2
  exit 1
fi
grep -q AvoidStarImport reports/quality/java-fixture/command.log
echo 'PASS: TypeScript and Java lint violations are rejected'
