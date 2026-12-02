# D-01-D-02 — Dining menus, menu files, and menu notes

**Status:** Approved
**Date:** 2026-11-14
**Sources:** [PRD v1.2 §§8.1, 9.5–9.7, 16.3, 21.2](../PRD_v1.2.md), [TDD v0.17 §§2, 3.2, 4.2, 5, 6.3, 7.2, 8.1.2](../TDD_v0.17.md),
[Phase 1 plan D-01 and D-02](../IMPLEMENTATION_PLAN_Phase1.md#m3-remaining-dining-functions), [R-01 contract](R-01-restaurants-and-dining-sessions.md), [R-02 contract](R-02-passenger-dining-sessions.md), [R-07 contract](R-07-dining-itinerary-and-managed-reservations.md), [M3 mock](../design/M3-dining-mockup/index.html) and [M3 flows](../design/M3-dining-mockup/flows.html).
**Approval:** On 14 November 2026, the developer told Claude in chat to approve the M3 documents for the developer. That instruction approves this contract, the M3 mock, and the mock proposals. It authorizes implementation. The product decisions of 12 and 14 November 2026 come from the mock and go into PRD §9.5.
**Task combination:** The developer allowed Claude to combine the M3 tasks. D-01 to D-05 are one task, `D-01-D-05`, with one branch, one report, and one pull request. This contract covers the menu part. The [D-03-D-05 contract](D-03-D-05-dining-entry.md) covers the entry part.

## 1. Scope

D-01-D-02 delivers:

- A menu library for each restaurant. A library menu is for one meal period. It has dishes in sections, or one PDF or image file.
- A permanent menu for each restaurant. Each section of it shows at selected meal periods.
- A menu plan for each restaurant and voyage: one library menu for each date and meal period, with an optional note.
- A rotation: one step that fills many dates of the plan after a review.
- Session menus: staff change dishes for one session, or select a different library menu for it, and add a note.
- Menu files: upload, checks, malware scan, private storage, replacement, and cleanup.
- Passenger menu views for the sessions in the passenger window.
- Fixtures and sample files for manual checks.

D-01-D-02 does not deliver:

- Significant menu changes and their notifications (PRD §9.7). N-04 in M5 adds them. M3 keeps a record of each menu change.
- Prices, allergens, or dietary labels. No source defines them.
- A draft state. "Publish changes" makes a change visible at once.

## 2. Feature Decisions

### Approved product rules (developer, 12 and 14 November 2026)

These rules go into PRD §9.5 as a dated decision.

1. **One rule for every restaurant.** For a session, passengers see the menu planned for that date and meal period, if there is one, plus the permanent menu. No restaurant setting controls this. A restaurant that plans no dates serves its permanent menu.
2. **Library, plan, and rotation.** Staff build menus once in the library and keep them across voyages. Staff select one library menu for each date and meal period. A rotation fills many dates in one step after a review.
3. **No "not published yet" message.** A date with no planned menu shows the permanent menu, with no message. "No menu yet" shows only when the permanent menu has no section for that meal period either.
4. **Served menus.** A meal keeps its menu as served after its last session on that date ends. An edit applies to every meal still to come, also to a meal that is in service now.
5. **Remove and delete.** Staff can remove the menu of a date. The cell then shows "Not set". Staff can delete a library menu only when no current or future date uses it.
6. **Significant changes** stay in N-04 (M5).
7. **Session changes stay.** When staff change a library menu, the own changes of a session stay on top of it. The publish dialog lists each such session.
8. **Base for session changes.** Session changes apply on top of the planned menu for the date, or on top of the permanent menu when no menu is planned.
   **Changed on 23 November 2026:** when the plan gives a meal another base, the system removes the session changes of that meal. This applies when staff set another menu, remove the menu, set a menu on a date that had none, or apply a rotation to the date. The session then uses the planned menu. Its note stays. A session that uses another different menu does not change.
   **Changed on 23 November 2026:** when the plan sets the menu that a session already uses as its different menu, the session follows the plan from then on: its mode becomes `PLANNED` and its note stays. Passengers see the same menu. The picker confirmation and the rotation review name these sessions too, with "will follow the plan". A later plan change then changes these sessions as well. The same menu with a new date note keeps the changes. Before such a change, the picker opens a confirmation dialog that names the sessions. The rotation review names them for each date. Each removal records `SESSION_MENU_CHANGE`.
9. **Menu files (14 November 2026).** PDF, PNG, or JPEG, up to 5 MB for each file. A PDF has up to 10 pages. An image has up to 6000 px on its long side. Changed on 15 November 2026 from 4000 px: a 24 MP phone photo has a long side of 5712 px. The server identifies the type from the content, not from the file extension. Every file gets a malware scan and a safe name.

### Approved mock proposals (14 November 2026)

- **Wording.** The interface uses "menu note" for the PRD term "addendum". Passengers see "Note from the restaurant". "Menu plan" names the plan for each date.
- **Tabs.** The restaurant page has the tabs Sessions and Menus. Menus shows only with `dining.menus.manage`.
- **Publish without drafts.** "Publish changes" makes a change visible at once.
- **Dish fields.** Name and optional description only.
- **Staff can plan later dates.** Passengers see the menu of a date only inside the today-plus-two-days window.
- **One file for each file menu.** A replacement keeps the earlier file published until the new file passes all checks.
  **Changed on 23 November 2026 (developer decision):** a passed replacement does not publish. It is ready, and "Publish changes" publishes it with the name, meal, and note, after the in-use confirmation. Staff can open a ready file or remove it. Cancel asks before it leaves unpublished or unsaved changes.
  **Changed on 23 November 2026 (developer decision):** the check of a new menu's file starts when staff choose the file, before "Save to library". "Save to library" is available for a file menu only with a file that passed. It saves the menu and publishes the file in one transaction. The permanent menu page has no Cancel button. Leaving it with unpublished changes asks first.
- **Passenger session menu.** It shows the final menu only. It does not mark changed dishes.

### Decision 1 — Menu versions keep the menu as served

| Option | Rule |
|---|---|
| **A (selected)** | Each change to a library menu, the permanent menu, or a session menu adds an immutable version with the full content. A plan cell refers to the menu. For a served meal, the system shows the version that was current when the last session of that meal ended. |
| B | Copy the menu into each plan cell when the meal ends. This needs a scheduled job. |

Reason for A: the versions also give the change record that rule 6 requires. No job is necessary.

### Decision 2 — Served meal and editable cell

- A meal (restaurant, date, meal period) is **served** when the date is before the ship-local today, or when the meal has one or more sessions and the latest session end is in the past.
- Staff can set or remove a plan cell only when the meal is not served and the voyage is `PLANNED` or `ACTIVE`.
- A date with no session for that meal period is still editable. The cell shows "No sessions".

### Decision 3 — Delete

Delete is a soft delete. The menu leaves the library and the plan picker. Its versions stay, so served meals still show it. The server refuses the delete with `409 MENU_IN_USE` while a plan cell of a meal that is not served uses the menu, on any voyage, or while a session that has not ended uses it as its different menu.

### Decision 4 — Meal period of a library menu

A library menu has one meal period. Staff can change it only when no plan cell and no session use the menu. Otherwise the server returns `409 MENU_IN_USE`.

### Decision 5 — Rotation

- Input: the meal period, the start date, and one to 14 library menus in order. Each menu must have that meal period.
- The rotation assigns menu `(n mod k)` to the date `start + n days`, from the start date to the last voyage date. `k` is the number of menus. The cycle repeats when the voyage is longer than the list.
- The review shows each date with "Will be set" or "Skipped" and a reason. Skip reasons:
  - The meal is served: "The date has passed."
  - The cell has a menu: "<name> is already set." A rotation does not replace a menu. Staff change one date in the plan.
  - A file menu has no published file: "<name> has no published file."
- Apply checks each date again and returns the same result shape. A retry with the same mutation ID returns the first result.

### Decision 6 — Notes

- A library menu can have one note. It shows on every date that uses the menu.
- A plan cell can have one note. It shows on that date and meal period only.
- A session menu can have one note. It shows at that session only.
- The passenger view shows every note that applies, in this order: session note, date note, menu note. One "Note from the restaurant" box holds them, one paragraph each.

### Decision 7 — Session menu modes

| Mode | Result |
|---|---|
| `PLANNED` | The session uses its base: the planned menu, or the permanent menu when no menu is planned. |
| `CHANGED` | The base, with dish changes: replace, remove, or add. |
| `DIFFERENT` | A different library menu of the same meal period. |

- Each dish has a stable `id` in the menu content. A change refers to the dish `id`. When a later library edit removes the dish, the change has no effect. The publish dialog says "Some edits may not show there."
- A replace sets a new name and description for one dish. An add puts a new dish at the end of one section.
- `CHANGED` needs a base with dishes. A file menu has no dishes. Then only `DIFFERENT` and the note are available.
- Staff can change a session menu until the session ends.

### Decision 8 — Content limits

| Field | Rule |
|---|---|
| Menu name | 1–80 code points after trimming. No control characters. Unique in the library of the restaurant, ignoring letter case, among menus that are not deleted. Not "Permanent menu", ignoring letter case and repeated spaces, because every screen uses that name for the restaurant's permanent menu (`409 MENU_NAME_RESERVED`, decision of 23 November 2026). |
| Section name | 1–60 code points. |
| Dish name | 1–80 code points. |
| Dish description | 0–200 code points. |
| Note | 0–300 code points. An empty note removes the note. |
| Sections | 1–20 for a dish menu. 0–20 for the permanent menu. |
| Dishes | 1–40 in each section. Not more than 200 in one menu. |
| Permanent menu section | Shows at one, two, or three meal periods. |
| Rotation | 1–14 menus. |

### Decision 9 — File handling

- Storage: a private S3-compatible bucket. Local Compose adds a pinned S3-compatible service (TDD §8.1.2). The bucket has no public access. Passengers and staff get files only through backend routes.
- Malware scan: a pinned ClamAV service that the backend calls over the clamd protocol. When the scanner is not available, the file fails with reason `SCAN_UNAVAILABLE`. The system never publishes a file without a scan, except in the cloud deployment as the next item states.
- Cloud exception (developer decision, 24 November 2026, [F-10 contract](F-10-cloud-deployment.md) Decision 6):
  - The setting `MENU_MALWARE_SCAN` has the values `on` and `off`. The default is `on`.
  - The backend accepts `off` only when the `demo` profile is active (named `cloud` before ENV-01). With `off` in any other profile, the backend does not start.
  - With `off`, the backend does not call ClamAV. The size, type, and parse checks run as before. A file that passes them gets status `PASSED`.
  - Each file that passes records its scan result: `CLEAN` after a ClamAV scan, or `SKIPPED` without one. This needs a new nullable column with a check constraint in a new migration.
  - At start with `off`, the backend logs one warning that the malware scan is disabled.
  - When the setting returns to `on`, new files get the scan. Files already published stay published with `SKIPPED`.
  - Local Compose and CI always use `on`.
- Upload: the request stages the file and returns `202` with status `CHECKING`. A worker in the backend does the checks. The file of a new menu uploads before the menu exists, with no menu. When it passes, `POST /dining/restaurants/{rid}/menus` with its `fileId` saves the menu and publishes the file. A passed replacement becomes the menu's `readyFile` and publishes only with `PUT /dining/menus/{menuId}`. When a file fails, the earlier file stays published.
- Checks, in order (amended 2 December 2026 by [SEC-05](SEC-05-menu-upload-hardening.md)):
  1. Size (1 byte to 5 MB).
  2. Type from magic bytes (`%PDF-`, PNG signature, JPEG SOI).
  3. Malware scan via `MenuScanner` (skipped only when `MENU_MALWARE_SCAN=off` in `demo`).
  4. Structural and Layer 1 safety parse: PDF page count 1–10 with no encryption, 32 MB PDFBox stream cache, COS object-graph walk capping 10,000 objects, rejecting chained compression filters (>1 compression filter or >2 filters total), enforcing a 32 MB cumulative decompressed stream budget, and rejecting active/risky PDF features (`/JavaScript`, `/JS`, `/OpenAction`, `/AA`, `/Launch`, `/GoToR`, `/GoToE`, `/SubmitForm`, `/ImportData`, `/RichMedia`, `/EmbeddedFiles`, `/XFA`, non-`http:`/`https:` `/URI`); PNG chunk pre-scan validating `IHDR` and capping compressed `iCCP`/`zTXt`/`iTXt` chunks at 1 MB; explicit format-matched `ImageIO` reader enforcing long side ≤ 6000 px and decoded raster ≤ 64 MB.
- Failure reasons: `TOO_LARGE`, `UNSUPPORTED_TYPE`, `UNREADABLE`, `TOO_MANY_PAGES`, `IMAGE_TOO_LARGE`, `MALWARE_FOUND`, `SCAN_UNAVAILABLE`.
- Safe name: the stored object key is a UUID. The download name is `<menu-name-slug>.<pdf|png|jpg>` from the menu name in ASCII letters, digits, and hyphens. A file with no menu yet uses `menu.<pdf|png|jpg>`.
- Response headers: the detected MIME type, `Content-Disposition: inline; filename="<safe name>"`, `X-Content-Type-Options: nosniff`, `Content-Security-Policy: sandbox; default-src 'none'`, and `Cache-Control: private, no-store`.
- Staff can cancel a check. A cancelled or failed file never publishes. Cleanup deletes the object of a removed ready file and of a ready file that a newer passed file replaced. It never deletes a file that a menu version references.
- First file (15 November 2026, changed on 23 November 2026): a file menu is saved only with a file that passed. The file must be in the same restaurant, have no menu, not be removed, and be less than 60 minutes old. Otherwise the save gives `409 FILE_NOT_READY` and no menu is saved. One file serves one menu. A failed or cancelled file of a new menu changes no menu. A failed replacement never deletes a menu that has a published file.
- A job runs every minute. It deletes a file menu that has no published file, no running check, and no change for 10 minutes. Such menus exist only from before 23 November 2026. Its `MENU_DELETE` audit record names the staff member who last changed the menu.
- Cleanup (TDD §7.2): a job runs every 15 minutes. It deletes the object of a failed or cancelled file, of a staged file with no activity for 60 minutes, and of a passed file that got no menu in 120 minutes. It keeps every file that a menu version refers to, because served meals can show it. A failed deletion stays in a retry record with the error.

### Decision 10 — Restaurant access for M3 permissions

- `GET /dining/restaurants` also shows a restaurant to staff with `dining.menus.manage` or `dining.attendance.scan` there. The response adds `menusManage` and `attendanceScan` flags.
- The session list of a restaurant is readable with any of `dining.sessions.manage`, `dining.reservations.access`, `dining.menus.manage`, or `dining.attendance.scan` there. Writes keep their R-01 permission.
- `GET /dining/voyages` is readable by staff who hold any of these four permissions at one restaurant or more.

### Decision 11 — Work split

The normal order in [AGENTS.md](../../AGENTS.md#agent-responsibilities) applies. Claude Code builds the frontend. Codex (model `gpt-6.1-sol`, high reasoning) builds the backend, migrations, storage services, and fixtures. Claude Code integrates and verifies.

## 3. Interfaces and Data

### Persistence

Final names and indexes are implementation choices within these rules. Use the next free migration numbers.

- `dining_menu`: `id`, `restaurant_id`, `name`, `meal_period`, `format` (`DISHES` or `FILE`), `note` (nullable), `revision`, `deleted_at` (nullable), `updated_by` (staff account), timestamps. A partial unique index on `(restaurant_id, lower(name))` where `deleted_at IS NULL`.
- `dining_menu_version`: immutable. `menu_id`, `revision`, `content jsonb` (`{sections:[{id,name,dishes:[{id,name,description}]}]}` or `{fileId}`), `note`, `name`, `meal_period`, `deleted` flag, actor, `created_at`.
- `dining_permanent_menu` and `dining_permanent_menu_version`: one current row for each restaurant, and immutable versions. Content `{sections:[{id,name,meals:[...],dishes:[...]}]}`.
- `dining_menu_plan`: `restaurant_id`, `voyage_id`, `plan_date`, `meal_period`, `menu_id`, `note`, `revision`, actor, timestamps. Primary key `(restaurant_id, voyage_id, plan_date, meal_period)`. A trigger or check keeps `plan_date` inside the voyage dates.
- `dining_menu_plan_history`: immutable. Each set and remove, with the earlier and new menu and note.
- `dining_session_menu` and `dining_session_menu_version`: one current row for each session, and immutable versions. `mode`, `menu_id` (for `DIFFERENT`), `changes jsonb`, `note`.
- `dining_menu_file`: `id`, `restaurant_id`, `menu_id`, `object_key`, `status` (`CHECKING`, `PASSED`, `FAILED`, `CANCELLED`), `failure_reason`, `detected_type`, `size_bytes`, `pages`, `sha256`, actor, `created_at`, `checked_at`.
- `dining_menu_file_deletion`: retry records for object deletion, with `attempts` and `last_error`.
- Menu versions, plan history, and session menu versions are protected from update and delete, as `dining_session_version` is.

### HTTP interfaces — staff

For uploads, validate the session, CSRF token, demo guard, and venue permission before reading multipart data. Read the bounded body outside the database transaction. Recheck the session, token, and permission before writing. The upload writes the staged object to object storage before this recheck. If the recheck fails, the cleanup job deletes the object (developer decision, 29 November 2026, ARC-10).

All paths use `/api/v1/staff`. Every route needs `dining.menus.manage` at the restaurant of the resource. Writes need CSRF and a `mutationId` UUID, and changes need `expectedRevision`. Writes use the Dining receipt pattern of R-01. Every route renews the staff session (F-07).

| Method and path | Request / result |
|---|---|
| `GET /dining/restaurants/{rid}/menus?voyageId=` | `{ items: MenuSummary[] }`, grouped by the client. `MenuSummary = { id, name, mealPeriod, format, dishCount, file: FileSummary or null (the published file), hasNote, plannedDates: [date] on this voyage, otherVoyageDateCount, updatedAt, updatedByName, deletable, revision }`. A file menu with no published file is not listed. `plannedDates` and `otherVoyageDateCount` count plan cells of meals that are not served. Without `voyageId`, `plannedDates` is empty and all cells count as other voyages. |
| `POST /dining/restaurants/{rid}/menus` | `{ mutationId, name, mealPeriod, format, sections (DISHES only), fileId (FILE only), note }`. `201` with `Menu`. `fileId` is a passed file from `POST /dining/restaurants/{rid}/menu-files`. Otherwise `409 FILE_NOT_READY` (Decision 9). The save records `MENU_FILE_PUBLISH`. |
| `POST /dining/restaurants/{rid}/menu-files` | `multipart/form-data` with `file` and `mutationId`. `202` with `FileSummary` (`CHECKING`). The file of a new file menu. It has no menu until the menu is saved. At most 1 unattached `CHECKING` upload (`409 FILE_CHECK_RUNNING`) and at most 5 unattached `PASSED` files (`409 FILE_LIMIT_REACHED`) per restaurant (`SEC-09`). Pre-staging checks skip writing orphan S3 objects on known rejections or replays, and worker polling drains queued files in bounded fair cycles (`SEC-09`). |
| `GET /dining/menus/{menuId}?voyageId=` | `Menu = MenuSummary + { sections, note, usage: [{ voyageId, voyageName, date, mealPeriod }], sessionsWithChanges: [{ sessionId, date, localStart, localEnd }], pendingFile: FileSummary or null, lastFailedFile: FileSummary or null, readyFile: FileSummary or null }`. `usage` lists meals that are not served. A deleted menu gives `404 MENU_NOT_FOUND`. |
| `PUT /dining/menus/{menuId}` | `{ mutationId, expectedRevision, name, mealPeriod, sections (DISHES only), note, fileId (FILE only, optional) }`. `fileId` publishes the menu's `readyFile` and records `MENU_FILE_PUBLISH`. Another file gives `409 FILE_NOT_READY`. Returns `Menu`. |
| `POST /dining/menus/{menuId}/delete` | `{ mutationId, expectedRevision }`. `204`. |
| `POST /dining/menus/{menuId}/file` | `multipart/form-data` with `file` and `mutationId`. `202` with `FileSummary` (`CHECKING`). Only a `FILE` menu. One check at a time for each menu: `409 FILE_CHECK_RUNNING`. |
| `POST /dining/menu-files/{fileId}/cancel` | `{ mutationId }`. `200` with `FileSummary`. Has no effect after the check ends. |
| `POST /dining/menu-files/{fileId}/dismiss` | `{ mutationId }`. `200` with `FileSummary`. Removes the `readyFile`, so it no longer shows and cleanup deletes its object. Only a `PASSED` file that is not published. Has no effect on another file or a repeat. Records `MENU_FILE_DISMISS`. |
| `GET /dining/menu-files/{fileId}` | The file content, with the Decision 9 headers. Any file of the restaurant. |
| `GET /dining/menu-files/{fileId}/status` | `200` with `FileSummary`. The editor reads the check result of a new menu's file every 2 seconds. |
| `GET /dining/restaurants/{rid}/permanent-menu` | `{ sections, revision, updatedAt, updatedByName }`. A restaurant with no permanent menu returns `sections: []`, `revision: 0`, and nulls. |
| `PUT /dining/restaurants/{rid}/permanent-menu` | `{ mutationId, expectedRevision, sections }`. `expectedRevision` is `0` for the first save. Returns the GET result. |
| `GET /dining/restaurants/{rid}/menu-plan?voyageId=` | `{ voyage, today, windowEnd, rows: [{ date, meals: { BREAKFAST, LUNCH, DINNER: Cell } }] }`. `Cell = { menu: { id, name, format, dishCount, fileType, hasNote } or null, note, editable, served, hasSessions, sessionsWithChanges: [{ sessionId, localStart, mode, menuId, menuName, hasNote }], revision }`. `mode` is the session menu mode. `menuId` and `menuName` are the different menu's ID and name for `DIFFERENT`, else null. `revision` is null for an empty cell. `today` and `windowEnd` are ship-local dates. `sessionsWithChanges` lists the sessions of that meal on that date with mode `CHANGED` or `DIFFERENT`, or with a session note. Every voyage date has a row with all three meal periods. |
| `PUT /dining/restaurants/{rid}/menu-plan/cells` | `{ mutationId, voyageId, date, mealPeriod, menuId, note, expectedRevision (null for an empty cell) }`. Returns `Cell`. |
| `POST /dining/restaurants/{rid}/menu-plan/cells/remove` | `{ mutationId, voyageId, date, mealPeriod, expectedRevision }`. Returns `Cell`. |
| `POST /dining/restaurants/{rid}/menu-plan/rotation-preview` | `{ voyageId, mealPeriod, startDate, menuIds }`. `200 { items: [{ date, menuId, menuName, result: SET or SKIPPED, reason, removesChangesAt: [localStart], followsPlanAt: [localStart] }] }`. `removesChangesAt` lists the sessions of a SET date whose changes the rotation removes. `followsPlanAt` lists the sessions of a SET date that already use the rotation's menu as their different menu and follow the plan from then on. No write. |
| `POST /dining/restaurants/{rid}/menu-plan/rotation` | Same body plus `mutationId`. Same result shape. |
| `GET /dining/sessions/{sid}/menu` | `{ session: { id, restaurantId, voyageId, sessionDate, mealPeriod, localStart, localEnd }, base: { kind: PLANNED, PERMANENT, or NONE, menu: { id, name, format, sections, fileType } or null }, mode, menuId, changes, note, effective: PassengerMenu, editable, revision }`. For `PERMANENT`, `menu.id` and `menu.name` are null and `sections` holds the permanent sections for the meal period. `revision` is `0` before the first save. |
| `PUT /dining/sessions/{sid}/menu` | `{ mutationId, expectedRevision, mode, menuId, changes, note }`. Returns the GET result. |

`FileSummary = { id, status, failureReason, detectedType (PDF, PNG, JPEG, or null), sizeBytes, pages, originalName, createdAt, createdByName }`. `Menu.file` is the published file. `pendingFile` is a file with status `CHECKING`. `lastFailedFile` is the newest `FAILED` file that is newer than the published file. The editor reads it only to learn that the running check failed, and shows the failure only during that visit (23 November 2026). `readyFile` is the newest `PASSED` file that is newer than the published file, or null when staff removed it. `originalName` is for display only. The server limits it to 120 code points and removes control characters and path parts.

`changes` = `[{ type: REPLACE, dishId, name, description } | { type: REMOVE, dishId } | { type: ADD, sectionId, name, description }]`.

### HTTP interfaces — passenger

| Method and path | Result |
|---|---|
| `GET /api/v1/passenger/dining/sessions/{sid}/menu` | `200 { session: { id, restaurantName, sessionDate, mealPeriod, localStart, localEnd }, menu: PassengerMenu or null }`. The session must be on the voyage of the passenger and in the R-02 window. Otherwise `404 SESSION_NOT_FOUND`. |
| `GET /api/v1/passenger/dining/menu-files/{fileId}` | The file, with the Decision 9 headers. Only a file that a session menu in the window of the passenger shows now. Otherwise `404 FILE_NOT_FOUND`. |

`PassengerMenu = { name or null, notes: [text], format, sections: [{ name, dishes: [{ name, description }] }], file: { id, detectedType, sizeBytes, pages } or null, everyDay: [{ name, dishes }] }`.

- With a planned or different menu: `name` is its name. `everyDay` has the permanent-menu sections for that meal period.
- With no planned menu: `name` is null. `sections` has the permanent-menu sections for the meal period, with session changes. `everyDay` is empty.
- With nothing for the meal period and no note: `menu` is null. The page shows "No menu yet".
- R-02 session items add nothing. The passenger app links each session row to its menu page.

### New errors

`404 MENU_NOT_FOUND`, `404 FILE_NOT_FOUND`, `409 MENU_NAME_TAKEN`, `409 MENU_NAME_RESERVED`, `409 MENU_IN_USE`, `409 MENU_MEAL_MISMATCH`, `409 MEAL_SERVED`, `409 SESSION_ENDED`, `409 FILE_CHECK_RUNNING`, `409 FILE_LIMIT_REACHED`, `409 MENU_HAS_NO_FILE`, `413 FILE_TOO_LARGE` (request body above 5 MB). Keep `400 INVALID_REQUEST` with `fields`, `403 ACCESS_DENIED`, `409 REVISION_CONFLICT`, `409 REQUEST_ID_REUSED`, and `409 VOYAGE_NOT_SCHEDULABLE`.

### Module interfaces

- `StaffAccess` adds a lookup of display names for staff account IDs, for the "by <name>" lines. It reads PostgreSQL and decrypts names in the Staff & Access module.
- Dining owns the storage and scanner clients. No other module calls them.

### Audit

New actions with target `DINING_MENU`, `DINING_MENU_PLAN`, `DINING_PERMANENT_MENU`, `DINING_SESSION_MENU`, or `DINING_MENU_FILE`: `MENU_CREATE`, `MENU_CHANGE`, `MENU_DELETE`, `MENU_PLAN_SET`, `MENU_PLAN_REMOVE`, `MENU_ROTATION_APPLY`, `PERMANENT_MENU_CHANGE`, `SESSION_MENU_CHANGE`, `MENU_FILE_UPLOAD`, `MENU_FILE_PUBLISH`, `MENU_FILE_REJECT`, `MENU_FILE_DISMISS`. A rejected file records the failure reason code.

### Frontend

- The [M3 mock](../design/M3-dining-mockup/index.html) and [flows](../design/M3-dining-mockup/flows.html) are the visual reference. Where they differ from this contract, this contract applies.
- Staff restaurant page: tabs Sessions and Menus. Menus has three sub-views: Menu plan, Menu library (with a count), and Permanent menu. Session rows show Reservations, Entry (or Entry history), and Menu links, each only with its permission.
- The plan shows one row for each voyage date and one column for each meal period. The passenger window rows say "Passengers see". Later rows say "Passengers see from <date>". Served cells are read-only.
- The publish dialog of a library menu in use lists each meal that changes and each session with its own changes.
- The upload control accepts `.pdf,.png,.jpg,.jpeg` and shows the limits. The page polls the file status every 2 seconds while a check runs.
- Passenger Dining: each session row has a "<Meal> menu" link. The session menu page follows the mock order: restaurant and time, menu name, note, dishes or file, then "Available every day".

### Fixtures and sample files

- `tests/verify/load-menu-data.sh`: loads the mock library for Fictional Coral Dining (dish menus only), a plan for the active voyage with one lunch gap two days from today, the permanent menus of both restaurants, and one session change at Fictional Harbor Grill. It refuses to run when menus exist.
- `tools/local/make-menu-samples.sh`: writes upload sample files into the ignored `.local/menu-samples/`: a 2-page PDF, a PNG, a JPEG, a PDF of 11 pages, a file above 5 MB, a 6001 px image, a text file named `.pdf`, an encrypted PDF, the EICAR test string named `.pdf` (it fails the type check), and a valid one-page PDF with the EICAR test string attached (it fails only the malware scan). The EICAR string is created at run time and is never committed.

## 4. Failure and Consistency Rules

- Each write is one PostgreSQL transaction with its version or history row, its receipt, and its audit event.
- A retry with the same mutation ID and the same body returns the stored result. A different body returns `409 REQUEST_ID_REUSED`.
- Plan cells use optimistic revision checks. Two staff members cannot both set one empty cell: the primary key refuses the second insert, and the API returns `409 REVISION_CONFLICT`.
- The file worker locks the file row with `FOR UPDATE SKIP LOCKED`. It publishes the file and the new menu version in one transaction, only when the file is still `CHECKING`. Object storage and the database do not share a transaction (TDD §4.2). The object exists before the database refers to it.
- A failed replacement does not change the published version. The earlier file stays available.
- A check that does not finish in 2 minutes fails with `SCAN_UNAVAILABLE`.
- Neither logs nor audit events contain file content.

## 5. Acceptance Checks

1. Staff with `dining.menus.manage` can create, change, and delete library menus. Delete fails with `409 MENU_IN_USE` while a current or future meal uses the menu.
2. A plan cell can be set, changed, and removed. A served cell refuses changes with `409 MEAL_SERVED`. A menu of the wrong meal period gets `409 MENU_MEAL_MISMATCH`.
3. The rotation preview and apply give the same result for each date, skip served and set cells with the reasons, and repeat the cycle. A retry does not add a second history row.
4. A library edit shows on every meal that is not served. A served meal keeps the version that was current when its last session ended.
5. Session changes apply to that session only and stay after a library edit. A change to a removed dish has no effect. Another planned menu, a removed menu, or a rotation that sets the date removes the changes and keeps the note (Decision 8).
6. Passengers see the planned menu plus "Available every day", the permanent menu alone when no menu is planned, or "No menu yet". Sessions outside the window give `404`.
7. Every file rule in Decision 9 works: each sample file gets the correct result, and a failed replacement keeps the earlier file. Passengers cannot get a file of a menu outside their window. No route gives a public object URL.
8. Staff without `dining.menus.manage` at the restaurant get `403 ACCESS_DENIED` on every menu route. The Menus tab does not show for them.
9. Existing restaurant, session, reservation, and module-boundary tests still pass.
