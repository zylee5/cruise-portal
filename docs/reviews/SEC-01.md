# SEC-01 — Demo passenger credentials

**Status** — Approved

## Summary

Codex limited passenger sign-in credentials to the published demo groups and the published ineligible passenger. Background passengers retain cruise cards and dining records.

## Changes made

The seeder issues a PIN credential only when the fixture specifies a PIN. The [cloud contract](../contracts/F-10-cloud-deployment.md) records this rule.

## Automated verification

On 27 November 2026, `bash tests/ci/verify.sh` passed 274 backend, 244 component, and 90 browser tests. The fixture loader and failure checks passed. Both security scripts passed. The local seeder image rebuilt successfully.

All six [demo seeder tests](../../backend/src/test/java/com/cruiseportal/demo/DemoSeederTests.java) passed during full local verification. The repeat-reset test checks credential eligibility and cruise-card presence for every passenger after each reset. The dining test checks reservations, attendance states, and the ineligible passenger.

## Manual verification

On 27 November 2026, deployment and both production resets passed. After each reset, both advertised groups signed in, read their sessions, and signed out. Database checks found seven credentials across three groups, a card for every passenger, and existing reservations.

## Issues / review notes

The first HTTPS client received a refusal before sign-in. The repeat checks used curl and passed.
