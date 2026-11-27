# SEC-04 — Menu upload access and reset cleanup

**Status** — Approved

## Summary

Codex moved upload access checks ahead of multipart parsing. The backend reads the bounded body outside the transaction. It rechecks access before the write. A demo reset now retains the keys needed to remove old menu objects.

## Changes made

The staff adapter and dining module share the venue check. The seeder marks pre-reset keys for cleanup in the reset transaction. The existing worker retries failed deletions.

## Automated verification

Full local verification passed with 281 backend tests, 244 component tests, and 90 browser scenarios. The local backend and seeder images rebuilt successfully.

[Upload tests](../../backend/src/test/java/com/cruiseportal/staffaccess/DiningMenuHttpTests.java) reject body reads for requests without CSRF or venue access. They cover authorized uploads and the size limit. [Cleanup tests](../../backend/src/test/java/com/cruiseportal/dining/DiningMenusTests.java) exercise reset rollback, successful reset, deletion retry, and preservation of a new object.

## Manual verification

After deployment, the live check created one disposable object and a matching unpublished file record. The [demo reset](https://github.com/zylee5/cruise-portal/actions/runs/45984411048) queued it. The scheduled worker deleted the object and cleared the queue entry.

## Issues / review notes

The first full verification run found an outdated migration expectation and incomplete identity data in the cleanup test fixture. Both were corrected. The initial live fixture count omitted the pagination option. A corrected query confirmed an empty fixture before setup. A later browser run found three sign-in failures under concurrent load. The SEC-03 correction passed all 90 scenarios in the integrated run.
