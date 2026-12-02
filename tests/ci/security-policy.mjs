import { readFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';

const OS_NON_BLOCKING_SEVERITIES = new Set(['UNKNOWN', 'LOW', 'MEDIUM']);

// Strict zero-CVE count for application libraries (npm, backend.jar, fixtures):
// no severity threshold, fix filter, or exception list is permitted.
export function vulnerabilityCount(report) {
  if (report?.SchemaVersion !== 2 || !Array.isArray(report.Results)) {
    throw new Error('Invalid Trivy report');
  }
  let count = 0;
  for (const result of report.Results) {
    if (result.Vulnerabilities !== undefined && !Array.isArray(result.Vulnerabilities)) {
      throw new Error('Invalid vulnerability list');
    }
    count += result.Vulnerabilities?.length ?? 0;
  }
  return count;
}

// Container OS-package policy (SEC-10): fail on fixable HIGH/CRITICAL (or unfamiliar/missing severity with a fix).
// Unfixed OS findings and UNKNOWN/LOW/MEDIUM findings stay in the saved JSON report without failing the gate.
export function osBlockingVulnerabilityCount(report) {
  vulnerabilityCount(report);
  let blocking = 0;
  for (const result of report.Results) {
    for (const vuln of result.Vulnerabilities ?? []) {
      const hasFix = typeof vuln?.FixedVersion === 'string' && vuln.FixedVersion.trim().length > 0;
      if (!hasFix) {
        continue;
      }
      if (!OS_NON_BLOCKING_SEVERITIES.has(vuln?.Severity)) {
        blocking += 1;
      }
    }
  }
  return blocking;
}

export function requireCoverage(report, kind) {
  vulnerabilityCount(report);
  if (kind === 'npm') {
    for (const directory of ['frontend/passenger', 'frontend/staff', 'tests/e2e', 'tests/quality', 'tools/swagger-ui']) {
      if (!report.Results.some(result => result.Target === `${directory}/package-lock.json`
        && result.Type === 'npm' && result.Packages?.length > 0)) {
        throw new Error('Incomplete npm scan coverage');
      }
    }
  } else if (kind === 'jar') {
    if (!report.Results.some(result => result.Type === 'jar' && result.Packages?.length > 0)) {
      throw new Error('Incomplete Java archive scan coverage');
    }
  } else if (kind === 'os') {
    if (!report.Results.some(result => result.Class === 'os-pkgs' && result.Packages?.length > 0)) {
      throw new Error('Incomplete container OS package scan coverage');
    }
  } else {
    throw new Error('Unknown scan coverage requirement');
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  try {
    const kind = process.argv[3];
    const report = JSON.parse(readFileSync(process.argv[2], 'utf8'));
    requireCoverage(report, kind);
    const total = vulnerabilityCount(report);
    if (kind === 'os') {
      const blocking = osBlockingVulnerabilityCount(report);
      console.log(`Security policy (os): ${blocking} blocking fixable HIGH/CRITICAL finding(s) (${total} total OS finding(s))`);
      process.exitCode = blocking > 0 ? 1 : 0;
    } else {
      console.log(`Security policy (${kind}): ${total} vulnerability finding(s)`);
      process.exitCode = total > 0 ? 1 : 0;
    }
  } catch {
    console.error('Security policy failed: missing or invalid scanner report');
    process.exitCode = 1;
  }
}
