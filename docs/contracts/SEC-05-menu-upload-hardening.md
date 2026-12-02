# SEC-05 — Demo upload block and menu file parser hardening

**Status:** Approved
**Date:** 2026-12-02
**Sources:** [TDD v0.17 §§6, 7.2, 8.1](../TDD_v0.17.md), [D-01-D-02 contract](D-01-D-02-dining-menus.md), [F-10 contract](F-10-cloud-deployment.md).
**Approval:** Approved by the developer in chat on 2 December 2026. Task-completion approval remains separate.

## 1. Scope

SEC-05 closes the cloud demo upload guard bypass and hardens backend menu file parsing against decompression bombs and active PDF content.

Delivered:

- Global refusal of menu file uploads for all staff accounts when `DEMO_ACCOUNT_GUARD=on` in the `demo` profile, replacing the per-account `demo_guarded` upload check.
- Authorization-before-guard ordering in `MenuFileService` so callers without `dining.menus.manage` always receive `403 ACCESS_DENIED`.
- Updated `403 DEMO_ACCOUNT_PROTECTED` upload refusal message rendered through the existing staff UI file-rejection banner.
- Reordered menu file verification pipeline so ClamAV scans untrusted bytes before in-process PDFBox or ImageIO parsing.
- In-process (Layer 1) parser hardening in `MenuFileChecks`: bounded PDFBox stream cache, COS object-graph walk rejecting chained/nested compression filters and oversized decompressed streams, active PDF feature rejection, explicit format-matched `ImageIO` reader selection with decoded raster byte budget, and PNG chunk pre-scanning for compressed ancillary chunks.
- Explicit JVM and container memory caps in `backend/Dockerfile` and `infra/demo/compose.yaml`.
- Corresponding amendments to [F-10 Decision 13](F-10-cloud-deployment.md#decision-13--guard-for-the-published-demo-accounts) and [D-01-D-02 Decision 9](D-01-D-02-dining-menus.md#decision-9--file-handling).

Out of scope:

- Subprocess isolation for `MenuFileChecks` (developer selected Layer 1 in-process hardening on 2 December 2026).
- Enabling ClamAV or content moderation on the `t4g.small` cloud demo server.
- Upload queue quotas and S3 staging deduplication (tracked separately from SEC-05).
- Frontend layout changes or new warning components outside the existing rejection display.

## 2. Feature Decisions

The developer selected these options during review on 2 December 2026. Explicit contract approval authorizes implementation.

1. **Global cloud demo upload block (amends F-10 Decision 13):** When `DEMO_ACCOUNT_GUARD=on` (permitted only in the `demo` profile), the backend refuses every menu file upload for all staff accounts, regardless of `staff_account.demo_guarded`. Published and practice accounts remain unable to stage or upload menu files in the cloud demo; seeded file menus, dish menus, and menu plans remain available.
2. **Permission check before demo upload guard:** `MenuFileService` verifies `dining.menus.manage` at the target restaurant (and target menu existence on replacement uploads) before checking `DEMO_ACCOUNT_GUARD`. Unauthorized callers receive `403 ACCESS_DENIED` and emit no `DEMO_ACCOUNT_GUARD` audit row.
3. **Upload refusal error and frontend display:** Keep HTTP `403` with error code `DEMO_ACCOUNT_PROTECTED` and `DEMO_ACCOUNT_GUARD` audit recording in a separate `REQUIRES_NEW` transaction. Update the message to: `"File uploads are blocked in the public demo. The seeded menus stay available."` The staff frontend (`Menus.tsx`) continues to show this message in its existing file-rejection banner without new UI components.
4. **Malware scan before parsing (amends D-01-D-02 Decision 9):** Change the check order in `MenuFileChecks.check` from `size -> magic bytes -> full parse -> malware scan` to:
   1. Size (`1` byte to `5 MB`) -> `TOO_LARGE` or `UNREADABLE`.
   2. Magic-byte type detection (`%PDF-`, PNG signature, JPEG SOI) -> `UNSUPPORTED_TYPE`.
   3. Malware scan via `MenuScanner.scan(bytes)` (skipped only when `MENU_MALWARE_SCAN=off` in `demo`) -> `MALWARE_FOUND` or `SCAN_UNAVAILABLE`.
   4. Structural and safety parse (PDF or image) -> `UNREADABLE`, `TOO_MANY_PAGES`, or `IMAGE_TOO_LARGE`.
5. **In-process PDF bounds and active-content rejection (Layer 1):**
   - Load PDFs with a bounded PDFBox `StreamCacheCreateFunction` memory limit (`32 MB`).
   - Walk the parsed `PDDocument` COS object graph with cycle detection before running `PDFStreamEngine`:
     - Enforce a maximum COS object count (`10,000` objects).
     - Reject any stream with chained/nested compression filters (more than `1` compression filter or more than `2` filters total on one stream).
     - Enforce a hard cumulative decompressed stream byte budget across the document (`32 MB`) by reading streams through a counting wrapper before `PDFStreamEngine` executes.
     - Reject PDFs containing active or risky features: `/JavaScript`, `/JS`, `/OpenAction`, `/AA`, `/Launch`, `/GoToR`, `/GoToE`, `/SubmitForm`, `/ImportData`, `/RichMedia`, `/EmbeddedFiles`, `/XFA`, and any `/URI` action whose scheme is not `http:` or `https:`.
   - Any violation returns `UNREADABLE`.
6. **In-process image and PNG chunk bounds (Layer 1):**
   - Select the reader explicitly via `ImageIO.getImageReadersByFormatName(type)` instead of `ImageIO.getImageReaders(input)`.
   - Before invoking `ImageIO` on a PNG, parse the binary PNG chunk stream (`length + type + data + CRC`): verify `IHDR` dimensions and bit depth, and cap cumulative decompressed bytes across compressed ancillary chunks (`iCCP`, `zTXt`, `iTXt`) at `1 MB` using a bounded `InflaterInputStream` (rejecting oversized or malformed chunks as `UNREADABLE`).
   - Enforce both the existing `MAX_IMAGE_SIDE` (`6000` px) and a decoded raster memory cap (`width * height * bytesPerPixel <= 64 MB`, inspecting `reader.getRawImageType(0)` / `ImageTypeSpecifier`, defaulting conservatively to `8` bytes/pixel if unknown). Oversized dimensions or raster memory budgets return `IMAGE_TOO_LARGE`.
7. **JVM and container memory limits:** Add explicit JVM heap cap and `-XX:+ExitOnOutOfMemoryError` to `backend/Dockerfile` (`runtime` stage) and explicit container memory limits (`mem_limit`) to `infra/demo/compose.yaml` tuned to the `2 GiB` `t4g.small` demo host.

## 3. Interfaces and Data

- **HTTP routes:** No path or response schema changes on `POST /api/v1/staff/dining/restaurants/{restaurantId}/menu-files` or `POST /api/v1/staff/dining/menus/{menuId}/file`.
- **Module interface (`StaffAccess`):** `refuseDemoGuardedUpload(String targetId, UUID requestId)` remains on `com.cruiseportal.staffaccess.api.StaffAccess` and checks `guard.enabled()` without filtering by `staff_account.demo_guarded`.
- **Database migrations:** None.
- **Configuration / deployment files:**
  - `backend/Dockerfile`: set `-XX:MaxRAMPercentage=70.0` (or explicit `-Xmx` under container cap) and `-XX:+ExitOnOutOfMemoryError` in the `runtime` `ENTRYPOINT`.
  - `infra/demo/compose.yaml`: set `mem_limit` for `postgres`, `backend`, `passenger`, `staff`, and `cloudflared` within the `2 GiB` host budget.

## 4. Failure and Consistency Rules

- In Phase 1 upload authorization (`authorizeUploadForRestaurant`, `authorizeUploadForMenu`) and Phase 2 completion (`completeUpload`), permission checks run before `checkDemoUploadGuard`.
- When `checkDemoUploadGuard` refuses an upload, `stageUpload` does not execute and no S3 object is written. The `DEMO_ACCOUNT_GUARD` audit row commits in a `REQUIRES_NEW` transaction before returning `403 DEMO_ACCOUNT_PROTECTED`.
- When `MENU_MALWARE_SCAN=on`, a file that fails ClamAV (`MALWARE_FOUND` or `SCAN_UNAVAILABLE`) never enters PDFBox or ImageIO.
- Parser rejections (`UNREADABLE`, `IMAGE_TOO_LARGE`, `TOO_MANY_PAGES`) leave no published menu change and record the existing `MENU_FILE_REJECT` audit event.

## 5. Acceptance Checks

1. With `DEMO_ACCOUNT_GUARD=on` in `demo`, menu file uploads fail with `403 DEMO_ACCOUNT_PROTECTED` for both `demo_guarded=true` published accounts and `demo_guarded=false` practice or newly created accounts holding `dining.menus.manage`; no S3 object is staged, and one `DEMO_ACCOUNT_GUARD` audit row is recorded.
2. With `DEMO_ACCOUNT_GUARD=on` in `demo`, a staff account without `dining.menus.manage` receives `403 ACCESS_DENIED` (not `DEMO_ACCOUNT_PROTECTED`) and records no `DEMO_ACCOUNT_GUARD` audit row.
3. With `DEMO_ACCOUNT_GUARD=off`, menu file uploads work unchanged.
4. `MenuFileChecksTests` verifies that ClamAV runs before PDFBox/ImageIO parsing (an EICAR or scanner-rejected payload returns `MALWARE_FOUND` / `SCAN_UNAVAILABLE` even if its body is syntactically broken PDF/PNG bytes after valid magic bytes).
5. `MenuFileChecksTests` verifies rejection of:
   - A PDF with chained `/FlateDecode` filters or decompressed stream bytes exceeding the `32 MB` budget (`UNREADABLE`).
   - A PDF containing `/JavaScript`, `/OpenAction`, `/Launch`, `/EmbeddedFiles`, or `/XFA` (`UNREADABLE`).
   - A PNG with an oversized compressed `zTXt`/`iCCP` ancillary chunk (`UNREADABLE`).
   - A 16-bit RGBA PNG whose decoded raster exceeds the memory budget despite sides `<= 6000` px (`IMAGE_TOO_LARGE`).
   - Valid PDF, PNG, and JPEG menu files continue to pass cleanly.
6. Staff frontend component tests confirm the existing file-rejection banner displays the updated `DEMO_ACCOUNT_PROTECTED` message without layout regressions.
7. `quality.sh`, `verify.sh --local`, and relevant proxy/deploy checks pass.
