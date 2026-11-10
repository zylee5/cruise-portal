---
target: all staff portal screens and the F-06 concept
total_score: 23
max_score: 40
na_heuristics: 
p0_count: 0
p1_count: 4
target_identity: "file:/Users/zylee/Work-Local/Cruise-Portal/frontend/staff/src"
timestamp: 2026-11-05T13-54-34Z
slug: frontend-staff-src
---
Method: dual-agent (A: design review · B: detector + browser evidence)

**Historical critique (5 November 2026):** Findings describe that revision, not the current interface.
Later [UI-02](../../docs/reviews/UI-02.md), [F-06.1](../../docs/reviews/F-06.1.md), [F-06.2](../../docs/reviews/F-06.2.md), and [F-06.3](../../docs/reviews/F-06.3.md) records cover subsequent corrections.
These include wording and navigation, generated passwords and own-account safeguards, sign-in information, and account search.
Recheck remaining findings against the current interface before using them as work instructions.

## Design Health Score
| # | Heuristic | Score | Key issue |
|---|---|---|---|
| 1 | Visibility of system status | 3 | No sign-in state (last sign-in, temp-password expiry) on detail |
| 2 | Match system / real world | 2 | Three date formats; no ship time |
| 3 | User control and freedom | 2 | Edit has no Cancel; Back skips the account |
| 4 | Consistency and standards | 2 | Dialog title punctuation; Show password only on sign-in |
| 5 | Error prevention | 2 | Blind temporary passwords; self-disable possible |
| 6 | Recognition rather than recall | 2 | Edit/History drop the name; no search |
| 7 | Flexibility and efficiency | 1 | No search/filter/sort/row click |
| 8 | Aesthetic and minimalist design | 3 | Equal-weight detail cards and loose button rows |
| 9 | Error recovery | 3 | Some messages describe the wrong problem |
| 10 | Help and documentation | 3 | No credential hand-over guidance |
| Total | | 23/40 | Acceptable |

## Design Specificity
Shell authored for the product; working surface is a generic admin scaffold. Detector: CLI regex fallback found 0 (undercount); in-page overlay found tiny-text (.user-id 11.25px, real) and overused-font (false positive). Border pairs under 3:1 on labelled controls (secondary button 1.35, disabled chip 2.19, phone menu 2.21).

## Priority Issues
1. [P1] Administrators type temporary passwords blind (StaffAccounts.tsx:300, :353). Fix: visible by default with Hide toggle; stronger fix generated one-time password (contract change). /impeccable harden
2. [P1] Phone list hides status and the only action (table 442px in 343px container). Fix: stacked cards below 640px; Staff ID as link; drop Account column. /impeccable adapt
3. [P1] Validation messages describe the wrong problem for empty fields (FormValidation.tsx:19-21). Fix: split empty vs too-long messages. /impeccable clarify
4. [P1] Admins can disable/reset their own account. Fix: self-record guard. /impeccable harden
5. [P2] Edit/History lose the person and the way back (StaffAccounts.tsx:261-273, 364, 372). Fix: breadcrumb, name in H1, Cancel, one back route. /impeccable layout

## Copy audit, concept critique, personas, minor observations
See chat report of 2026-11-05: dialog title punctuation, disable copy, reactivation checkbox wording, repeated password hint, developer-facing incomplete-identity copy, dead-end signed-in page, backend jargon (request identifier, Refresh), locale timestamps. Concept: generated credentials, search/filter/attention view, temp-password-expired status, history as change timeline, access story on detail, split reactivate+reset. Personas: Alex (no lookup tools), Sam (drawer has no Close button; Staff ID not a link; tiny text), Casey (narrow sign-in password field, no Show on Change password, hidden list action, 42px nav link). Minor: country sort by code, no Expired chip, unmasked passport numbers, inert user area, error summary width, Refresh/Load more row.

## Questions to Consider
- Why does the admin invent passwords they never need to know?
- Why is sign-in state absent when "can't sign in" is the common task?
- Is 22px-card density right for 1,000 crew?
