# SEC-05 — Demo upload block and menu file parser hardening

**Status** — Ready for review

## Summary

Menu file uploads are now blocked globally for every staff account when `DEMO_ACCOUNT_GUARD=on` in the `demo` profile, after checking `dining.menus.manage`. `MenuFileChecks` now scans bytes with ClamAV before parsing and enforces Layer 1 PDF/PNG decompression-bomb and active-content limits. Explicit JVM heap flags and demo container memory limits are set.

## Changes made

- Updated `StaffAuthorization.refuseDemoGuardedUpload` to refuse all uploads when the guard is enabled without filtering by `staff_account.demo_guarded`, and removed unused `StaffAccessRepository.isDemoGuardedByAccountId`.
- Reordered permission checks ahead of `checkDemoUploadGuard` in `MenuFileService` and updated the `DEMO_ACCOUNT_PROTECTED` upload refusal message.
- Reordered `MenuFileChecks.check` to run `MenuScanner.scan` before parsing and added bounded PDFBox stream caching (`32 MB`), iterative COS graph validation (`10,000` objects, filter chaining, `32 MB` decompressed budget, active PDF features, `http:`/`https:`-only `/URI`), PNG chunk/CRC/`IHDR` pre-scanning (`1 MB` compressed ancillary cap), explicit format-matched `ImageIO` readers, and a `64 MB` decoded raster cap.
- Added `-XX:MaxRAMPercentage=70.0 -XX:+ExitOnOutOfMemoryError` to `backend/Dockerfile` and container `mem_limit` caps (`postgres` 384m, `backend` 960m, `passenger` 64m, `staff` 64m, `cloudflared` 128m) to `infra/demo/compose.yaml`.
- Amended [F-10 Decision 13](../contracts/F-10-cloud-deployment.md#decision-13--guard-for-the-published-demo-accounts) and [D-01-D-02 Decision 9](../contracts/D-01-D-02-dining-menus.md#decision-9--file-handling).

## Automated verification

`bash tests/ci/verify.sh --local` passed on 2 December 2026: 327 backend tests, 80 passenger component tests, and 173 staff component tests (0 failures).

- [MenuFileChecksTests.java](../../backend/src/test/java/com/cruiseportal/dining/menu/file/MenuFileChecksTests.java): verifies scan-before-parse on corrupt PDF/PNG payloads, chained `/FlateDecode` rejection, >32 MB PDF stream bomb rejection, active PDF feature and unsafe `/URI` rejection vs. safe `https:` links, >1 MB PNG `zTXt`/`iCCP` rejection, 16-bit RGBA PNG raster cap (`IMAGE_TOO_LARGE`), and valid 10-page PDF/PNG/JPEG acceptance.
- [MenuStorageIntegrationTests.java](../../backend/src/test/java/com/cruiseportal/dining/menu/file/MenuStorageIntegrationTests.java): verifies ClamAV catches `menu-malware.pdf` before parsing (`MALWARE_FOUND`), while bypassing ClamAV rejects its `/EmbeddedFiles` payload (`UNREADABLE`).
- [DemoAccountGuardTests.java](../../backend/src/test/java/com/cruiseportal/staffaccess/DemoAccountGuardTests.java) & [DiningMenusTests.java](../../backend/src/test/java/com/cruiseportal/dining/menu/DiningMenusTests.java): verify global demo upload refusal for guarded and unguarded accounts, permission-before-guard `403 ACCESS_DENIED` without audit rows, and updated message.
- [Menus.test.tsx](../../frontend/staff/src/features/dining/menus/Menus.test.tsx): verifies the updated `DEMO_ACCOUNT_PROTECTED` message renders in the existing rejection banner.

## Issues / review notes

None. Full verification (`verify.sh`, `quality.sh`, `security.sh`) runs at the end of the SEC-05–SEC-10 sequence.
