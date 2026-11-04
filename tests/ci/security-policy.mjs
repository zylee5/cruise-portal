import { readFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';

// No severity threshold, fix filter, or exception list is permitted.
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
  } else {
    throw new Error('Unknown scan coverage requirement');
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  try {
    const report = JSON.parse(readFileSync(process.argv[2], 'utf8'));
    requireCoverage(report, process.argv[3]);
    const count = vulnerabilityCount(report);
    console.log(`Security policy: ${count} vulnerability finding(s)`);
    process.exitCode = count > 0 ? 1 : 0;
  } catch {
    console.error('Security policy failed: missing or invalid scanner report');
    process.exitCode = 1;
  }
}
