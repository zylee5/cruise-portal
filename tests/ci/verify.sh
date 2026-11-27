#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."

usage() {
  echo 'Usage: bash tests/ci/verify.sh [--local | --help]'
  echo 'Default: full verification. --local runs backend, database, and frontend component tests.'
}

mode=full
if (( $# > 1 )); then
  usage >&2
  exit 2
fi
case "${1:-}" in
  '') ;;
  --local) mode=local ;;
  --help) usage; exit 0 ;;
  *) usage >&2; exit 2 ;;
esac

source tests/ci/common.sh
rm -rf reports/build reports/backend reports/passenger reports/staff reports/browser reports/expected-failures
mkdir -p reports/build
proxy=(docker compose -p cruise-portal-ci-proxy -f tests/proxy/compose.proxy.yaml)
completed=false

cleanup() {
  local result=$?
  if [[ "$completed" != true && "$result" == 0 ]]; then result=1; fi
  "${compose[@]}" logs --no-color --tail=150 >reports/build/services.log 2>&1 || true
  "${compose[@]}" down --volumes --remove-orphans || result=1
  if [[ "$mode" == full ]]; then
    "${proxy[@]}" logs --no-color --tail=150 >reports/build/proxy.log 2>&1 || true
    "${proxy[@]}" down --volumes --remove-orphans || result=1
  fi
  exit "$result"
}
trap 'cleanup' EXIT

services=(backend-test passenger-test staff-test)
if [[ "$mode" == full ]]; then
  if [[ ! -f .local/tls/server.crt ]] \
    || ! openssl x509 -in .local/tls/server.crt -noout -text 2>/dev/null | grep -q 'DNS:passenger.localhost'; then
    bash tools/local/prepare-staff-tls.sh
  fi
  bash tools/local/prepare-staff-secrets.sh .local/verification-secrets
  bash tools/local/prepare-passenger-secret.sh .local/verification-secrets
  services+=(backend passenger staff browser-test staff-loader staff-docs passenger-verification-fixture)
fi
"${compose[@]}" config --quiet
"${compose[@]}" build "${services[@]}"
"${compose[@]}" up -d --wait postgres-test menu-storage clamav
run_service backend backend-test /workspace/target/surefire-reports
run_service passenger passenger-test /app/test-results npm test -- --reporter=default --reporter=junit --outputFile=test-results/junit.xml
run_service staff staff-test /app/test-results npm test -- --reporter=default --reporter=junit --outputFile=test-results/junit.xml
if [[ "$mode" == full ]]; then
  "${compose[@]}" up -d backend passenger staff
  "${compose[@]}" run --rm --no-deps -e NODE_EXTRA_CA_CERTS=/certs/ca.crt -v "$PWD/.local/tls/ca.crt:/certs/ca.crt:ro" \
    passenger-test node --input-type=module -e '
    for (const portal of ["passenger"]) {
      let ready = false;
      for (let attempt = 0; attempt < 60; attempt++) {
        try {
          const response = await fetch("https://" + portal + ":8443/api/v1/health", {
            signal: AbortSignal.timeout(1000),
          });
          if (response.ok && (await response.json()).status === "UP") {
            ready = true;
            break;
          }
        } catch { /* Wait for application startup. */ }
        await new Promise(resolve => setTimeout(resolve, 1000));
      }
      if (!ready) throw new Error(portal + " did not become ready");
    }
  '
  printf '%s\n' 'Disposable-Staff-Test-Only' 'Disposable-Ordinary-Test-Only' | "${compose[@]}" run --rm -T staff-loader
  if printf '%s\n' 'Disposable-Staff-Test-Only' 'Disposable-Ordinary-Test-Only' | "${compose[@]}" run --rm -T staff-loader >reports/build/staff-reload.log 2>&1; then
    echo 'ERROR: Staff fixture loader accepted a nonempty dataset' >&2
    exit 1
  fi
  grep -q 'Staff loading failed' reports/build/staff-reload.log
  echo 'PASS: Staff fixture loader rejects a nonempty dataset'
  # F-04 passengers with fictional verification PINs (Ada, Ben, Cy, Dee, Eli, Faye, Gus), for the passenger browser tests.
  "${compose[@]}" exec -T postgres psql -X -U test -d cruise_portal -v ON_ERROR_STOP=1 --single-transaction -q -f - \
    < backend/src/test/resources/fixtures/F04__fictional_foundation.sql
  printf '%s\n' 482913 571046 639205 704318 815527 926684 317592 | "${compose[@]}" run --rm -T passenger-verification-fixture
  "${compose[@]}" exec -T postgres psql -X -U test -d cruise_portal -v ON_ERROR_STOP=1 --single-transaction -q -f - \
    < backend/src/test/resources/fixtures/R01__fictional_dining.sql
  MENU_FIXTURE_DISPOSABLE_VERIFY=true COMPOSE_PROJECT_NAME=cruise-portal-ci bash tests/verify/load-menu-data.sh
  if MENU_FIXTURE_DISPOSABLE_VERIFY=true COMPOSE_PROJECT_NAME=cruise-portal-ci bash tests/verify/load-menu-data.sh >reports/build/menu-reload.log 2>&1; then
    echo 'ERROR: Menu loader accepted a nonempty dataset' >&2
    exit 1
  fi
  grep -q 'Menus already exist' reports/build/menu-reload.log
  echo 'PASS: Menu fixture loader creates the demo menus and rejects a nonempty dataset'
  bash tools/local/make-menu-samples.sh >reports/build/menu-samples.log 2>&1
  run_service browser browser-test /tests/test-results
  "${proxy[@]}" up --abort-on-container-exit --exit-code-from checks 2>&1 | tee reports/build/proxy-tests.log
  # F-10.7: the cloud server deploy script, as root on Amazon Linux 2023, with fake aws and docker commands.
  bash tests/deploy/server-deploy.test.sh 2>&1 | tee reports/build/server-deploy-tests.log

  # Prove failure screenshots, traces, HTML, and JUnit survive container removal.
  result=0
  run_service expected-failures/browser-report browser-test /tests/test-results sh -eu -c '
  cat >> smoke.spec.ts <<"TEST"
test("F03 deliberate browser failure", async ({ page }) => {
  await page.goto("https://passenger:8443");
  await expect(page.getByRole("heading", { level: 1 })).toHaveText("F03 deliberate failure");
});
TEST
  npm test -- --grep "F03 deliberate browser failure" --project desktop
  ' || result=$?
  [[ "$result" == 1 ]]
  [[ -s reports/expected-failures/browser-report/junit.xml ]]
  [[ -s reports/expected-failures/browser-report/playwright-report/index.html ]]
  [[ -n "$(find reports/expected-failures/browser-report -name trace.zip -print -quit)" ]]
  [[ -n "$(find reports/expected-failures/browser-report -name 'test-failed-*.png' -print -quit)" ]]
  echo 'PASS: failed browser reports, screenshots, and traces survive container removal'

  # Mutations exist only inside disposable test containers.
  # Each command must fail for the expected reason.
  expect_rejection() {
    local scenario="$1" pattern="$2" command="$3"
    local output
    output=$(mktemp)
    if run_service "expected-failures/$scenario" backend-test /workspace/target/surefire-reports sh -eu -c "$command" >"$output" 2>&1; then
      cat "$output"
      rm -f "$output"
      echo "ERROR: CI accepted $scenario" >&2
      return 1
    fi
    if ! grep -Eq "$pattern" "$output"; then
      cat "$output"
      rm -f "$output"
      echo "ERROR: $scenario failed for an unexpected reason" >&2
      return 1
    fi
    rm -f "$output"
    echo "PASS: CI rejects $scenario"
  }

  expect_rejection 'failing-test' 'F03 deliberate test failure' '
  cat > src/test/java/com/cruiseportal/CiFailureTests.java <<"JAVA"
package com.cruiseportal;
class CiFailureTests {
    @org.junit.jupiter.api.Test
    void fails() {
        org.junit.jupiter.api.Assertions.fail("F03 deliberate test failure");
    }
}
JAVA
  mvn -B -Dtest=CiFailureTests verify
  '

  expect_rejection 'invalid-migration' 'Failed to execute script V999__ci_invalid.sql' '
  printf "%s\n" "SELECT f03_missing_column;" > src/main/resources/db/migration/V999__ci_invalid.sql
  mvn -B -Dtest=HealthTests verify
  '

  expect_rejection 'forbidden-dependency' 'depends on module .dining. via' '
  cat > src/main/java/com/cruiseportal/dining/CiDependency.java <<"JAVA"
package com.cruiseportal.dining;
public class CiDependency {}
JAVA
  cat > src/main/java/com/cruiseportal/voyage/CiViolation.java <<"JAVA"
package com.cruiseportal.voyage;
class CiViolation {
    com.cruiseportal.dining.CiDependency forbidden;
}
JAVA
  mvn -B -Dtest=ModuleArchitectureTests verify
  '

  # A stopped container must retain reports and its original nonzero exit code.
  result=0
  run_service expected-failures/report-retention backend-test /tmp/report-fixture sh -eu -c '
  mkdir /tmp/report-fixture
  printf "%s\n" "retained after failure" > /tmp/report-fixture/result.txt
  exit 73
  ' || result=$?
  [[ "$result" == 73 ]]
  grep -q 'retained after failure' reports/expected-failures/report-retention/result.txt
  grep -q '<failure' reports/expected-failures/failing-test/TEST-com.cruiseportal.CiFailureTests.xml
  echo 'PASS: reports survive container removal and preserve failure exit codes'
  bash tests/verify/verify-fictional-data.sh 2>&1 | tee reports/build/fictional-data.log
fi
completed=true
