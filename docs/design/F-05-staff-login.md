# F-05 Staff Login — Initial Surface Brief

**Status:** Developer-approved design seed, 31 October 2026; not implemented.
**Copy update:** Developer selected “Moon Voyager” for the staff header and removed the preview notice on 4 November 2026.
**Mode:** Operate.
**Visual authority:** [DESIGN.md](../../DESIGN.md), Clear Wayfinding.

## Job and Scope

Authorized staff need to sign in using Staff ID and password. This is the first concrete UI surface, F-05, before passenger login at F-09. Staff use is desktop/tablet first, with full phone support.

This brief establishes composition and design intent only. It does not start F-05 or bypass F-01 through F-04. The implementation plan still requires approval of the authentication and audit feature contract before F-05 implementation. Logout and protected-operation audit behavior remain part of F-05 acceptance, even though this brief focuses on the login page.

## Direction contract

**THESIS:** Make the staff entry point immediately legible through a compact identity, persistent field labels, and one obvious sign-in action. Do not introduce a promotional side panel or cruise-advertising background.

**OWN-WORLD:** Apply the shared ink-blue, deep-teal, cool-white palette and locally bundled Source Sans 3. Use flat surfaces, modest corners, clear borders, and deliberate label-to-control alignment. The reusable signature is consistent alignment and purposeful teal action/selection treatment.

**STORY:** The visitor recognizes the Staff Portal, enters Staff ID and password, submits, and receives understandable feedback without disclosure of which credential was incorrect.

**FIRST VIEWPORT:** A compact identity header reads “Moon Voyager · Staff Portal.” A single form approximately 400px wide sits within generous desktop whitespace. Staff ID precedes Password, which has a labelled visibility control. A full-width “Sign in” button follows. Keep feedback near the form without obscuring fields. On phones, use available width with comfortable gutters and natural vertical scrolling, including with the keyboard open.

**FORM:** A single-column authentication form with familiar web controls. Composition was selected directly by the developer through the design workshop. `seed: none (unavailable)` — the Impeccable engine could not run; no randomized assignment or visual comp is claimed.

**FINISH:** This seed ends with the approved direction recorded in DESIGN.md and this brief. No application code, rendered UI, or implementation-task completion is included. Future implementation requires its own verification and developer approval under the active plan.

## States and Accessibility

- Review resting, keyboard-focus, password-visible, submitting, invalid-credential, temporary-restriction, and service-unavailable states during implementation.
- Use persistent field labels, an accessible password-visibility control, password-manager support, readable contrast, and accessible feedback. Preserve reading and focus order and avoid layout shifts that displace controls.
- Follow the TDD's authentication and rate-limit rules. Do not reveal which credential was incorrect. Exact error wording, response mapping, retry affordances, and focus behavior belong in the approved authentication contract and implementation review.
- The shared target is WCAG 2.2 AA. No rendered verification or conformance claim has been made.

## Boundaries and Open Details

- Do not add a role selector or voyage selector to this login composition.
- Recovery links, account registration, SSO, additional authentication fields, and other flows are not authorized by this brief; resolve any need against approved requirements and the feature contract.
- Staff temporary-credential handling must remain consistent with the PRD and the applicable F-05/F-06 contracts. This brief does not design that later interaction.
- Exact gutters, breakpoints, form placement, radii, field states, type weights, motion values, and narrow-screen behavior remain to be verified during implementation within the approved seed.
- No other Phase 1 screen is designed by this brief. No approved source document, task checkbox, or application code is changed.
