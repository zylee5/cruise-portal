# SEC-03 — Bound login work

**Status** — Approved

## Summary

Codex limited staff and passenger sign-in to two concurrent attempts per backend process. Requests at capacity receive an immediate service-unavailable response. Other API operations keep access to the database pool.

## Changes made

Staff sign-in checks the password outside the transaction. The final transaction checks the session, credential, account, and restriction again before it issues a cookie.

## Automated verification

The first local run passed 278 backend tests and 244 component tests. Both security scripts passed. The [staff tests](../../backend/src/test/java/com/cruiseportal/staffaccess/StaffAuthenticationTests.java) pause hashing, complete a separate request, and change the account before releasing the pending sign-in. The [passenger tests](../../backend/src/test/java/com/cruiseportal/passenger/PassengerAuthenticationTests.java) verify that a capacity refusal leaves the failure counter unchanged.

## Manual verification

After deployment, sign in and sign out through each portal with an advertised account.

## Issues / review notes

The final local run passed 279 backend tests and 244 component tests. The pending sign-in also refused an expired session. Cloud verification follows deployment.
