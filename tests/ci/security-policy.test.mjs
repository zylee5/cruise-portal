import assert from 'node:assert/strict';
import { test } from 'node:test';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { requireCoverage, vulnerabilityCount } from './security-policy.mjs';

const report = vulnerabilities => ({ SchemaVersion: 2, Results: [{ Vulnerabilities: vulnerabilities }] });

function policyExitCode(value) {
  const directory = mkdtempSync(join(tmpdir(), 'f03-policy-'));
  try {
    const path = join(directory, 'report.json');
    writeFileSync(path, JSON.stringify(value));
    return spawnSync(process.execPath, [fileURLToPath(new URL('./security-policy.mjs', import.meta.url)), path, 'jar']).status;
  } finally {
    rmSync(directory, { recursive: true, force: true });
  }
}

test('accepts a complete report with no findings', () => {
  assert.equal(vulnerabilityCount(report([])), 0);
});

for (const severity of ['UNKNOWN', 'LOW', 'MEDIUM', 'HIGH', 'CRITICAL']) {
  for (const fixed of [false, true]) {
    test(`blocks ${severity} findings ${fixed ? 'with' : 'without'} an available fix`, () => {
      assert.equal(vulnerabilityCount(report([{
        VulnerabilityID: 'SYNTHETIC-TEST', Severity: severity, ...(fixed ? { FixedVersion: '2' } : {}),
      }])), 1);
      assert.equal(policyExitCode({ SchemaVersion: 2, Results: [{
        Type: 'jar', Packages: [{}], Vulnerabilities: [{
          VulnerabilityID: 'SYNTHETIC-TEST', Severity: severity, ...(fixed ? { FixedVersion: '2' } : {}),
        }],
      }] }), 1);
    });
  }
}

test('does not discard findings with an absent or unfamiliar severity', () => {
  assert.equal(vulnerabilityCount(report([{}, { Severity: 'NEW' } ])), 2);
});

test('rejects missing or malformed reports', () => {
  for (const value of [null, {}, { SchemaVersion: 2 }, { SchemaVersion: 2, Results: [{} , { Vulnerabilities: {} }] }]) {
    assert.throws(() => vulnerabilityCount(value));
  }
});

test('rejects an omitted npm lockfile or an unrecognized Java archive', () => {
  const npm = { SchemaVersion: 2, Results: ['frontend/passenger', 'frontend/staff', 'tests/e2e', 'tests/quality', 'tools/swagger-ui']
    .map(directory => ({ Target: `${directory}/package-lock.json`, Type: 'npm', Packages: [{}] })) };
  assert.doesNotThrow(() => requireCoverage(npm, 'npm'));
  npm.Results.pop();
  assert.throws(() => requireCoverage(npm, 'npm'));
  assert.throws(() => requireCoverage(report([]), 'jar'));
  assert.doesNotThrow(() => requireCoverage({ SchemaVersion: 2, Results: [{ Type: 'jar', Packages: [{}] }] }, 'jar'));
});

test('CLI accepts complete clean coverage and fails on malformed or incomplete reports', () => {
  assert.equal(policyExitCode({ SchemaVersion: 2, Results: [{ Type: 'jar', Packages: [{}] }] }), 0);
  assert.equal(policyExitCode({}), 1);
  assert.equal(policyExitCode(report([])), 1);
});
