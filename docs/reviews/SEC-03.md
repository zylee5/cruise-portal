# SEC-03 — Bound login work

**Status** — Approved

## Summary

Codex limited staff and passenger sign-in to two concurrent attempts per backend process. Two more requests can wait up to two seconds before database access. Further requests receive an immediate service-unavailable response. Other API operations keep access to the database pool.

## Changes made

Staff sign-in checks the password outside the transaction. The final transaction checks the session, credential, account, and restriction again before it issues a cookie.

## Automated verification

The first local run passed 278 backend tests and 244 component tests. Both security scripts passed. The [staff tests](../../backend/src/test/java/com/cruiseportal/staffaccess/StaffAuthenticationTests.java) pause hashing, complete a separate request, and change the account before releasing the pending sign-in. The [passenger tests](../../backend/src/test/java/com/cruiseportal/passenger/PassengerAuthenticationTests.java) verify that a capacity refusal leaves the failure counter unchanged.

## Manual verification

After the [deployment](https://github.com/zylee5/cruise-portal/actions/runs/45983780662) and [demo reset](https://github.com/zylee5/cruise-portal/actions/runs/45984411048), both advertised passenger groups and an advertised staff account signed in, read their sessions, and signed out over HTTPS.

## Issues / review notes

Full local verification passed with 279 backend tests, 244 component tests, and all 90 browser scenarios. The pending sign-in also refused an expired session. Integration testing found three browser failures with four workers and immediate refusal. The revised limit permits short bursts while keeping two active verifications.
