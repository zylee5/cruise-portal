<!-- SEED: established with the user before implementation; re-run $impeccable document once there's code to capture the actual tokens and components. -->
---
name: Cruise Portal
description: Clear Wayfinding — a shared, approachable identity for passenger services and staff operations.
---

# Design System: Cruise Portal

## Overview

**Creative North Star: "Clear Wayfinding"**

Approved by the developer on 31 October 2026. Both separate React applications share a crisp, approachable visual identity inspired by clear public-space wayfinding: legible hierarchy, consistent placement, and unmistakable actions. Brand character comes from typography, purposeful color, and precise alignment. Controls remain familiar web controls.

The Passenger Portal is phone first, with more breathing room for discovery, reservations, itinerary items, and messages. The Staff Portal is desktop/tablet first, with tighter rows and stronger alignment for repeated operational work. Both are fully responsive. Shared identity does not require identical navigation, composition, or density.

This seed considers the complete Phase 1 scope without defining every screen. It does not authorize implementation, complete any implementation-plan task, or replace an approved feature contract. The first concrete expression is F-05 staff login, documented separately in [its surface brief](docs/design/F-05-staff-login.md). Its login composition is not a system-wide page template.

English is the initial interface language. Keep layouts able to accommodate future translation; additional languages are not part of this design approval. No existing brand assets or references were supplied. Essential fonts and assets must be available locally, preserving the TDD's future ship-local constraint without claiming Phase 2 operation is implemented.

Motion supports feedback and orientation, with reduced-motion support. Specific durations and easing remain to be resolved during implementation. Decorative motion must not delay a task or hide information.

**Key Characteristics:**

- Shared ink-blue, teal, and cool-white identity.
- One legible sans-serif family with hierarchy through size and weight.
- Familiar controls, flat surfaces, modest corners, and clear grouping.
- Spacious passenger views and aligned, denser staff views.
- WCAG 2.2 AA as the approved accessibility target, not a claim of achieved conformance.

## Colors

The approved seed palette combines cool neutrals with a deep teal action color. Values below are starting design values; they are not extracted implementation tokens. Verify their use across actual states and rendered surfaces during implementation.

### Primary

- **Deep Teal** (`#006B68`): primary actions and selection. White text on this teal has a calculated contrast ratio of approximately 6.36:1.

### Neutral

- **Ink Blue** (`#17324D`): headings, primary text, and identity. Contrast against white is approximately 13.13:1.
- **Cool White** (`#F5F8FA`): page background.
- **White** (`#FFFFFF`): forms and working surfaces.
- **Slate** (`#4D6171`): secondary text. Contrast against Cool White is approximately 6.03:1; secondary does not mean faint.
- **Field Border** (`#758694`): input boundaries. Contrast against white is approximately 3.75:1; this is not the secondary-text color.

### Functional Color

- **Focus Blue** (`#005FCC`): visible keyboard-focus indicators. Contrast against Cool White is approximately 5.61:1. Verify each actual adjacent surface and focus treatment.
- Error, warning, and success palettes: **[to be resolved during implementation]**. Keep their meaning distinct from branding and pair them with text; icons may supplement text.

**The Meaning Beyond Color Rule.** Selection, availability, reservation, attendance, payment, and error states must be understandable without relying on color alone. Preserve distinct business states rather than collapsing them into one generic status.

These calculations cover solid color pairs only. They do not establish whole-interface accessibility or approve unspecified hover, disabled, or alert colors.

## Typography

**Shared Font:** Source Sans 3, bundled locally. Use an appropriate local sans-serif fallback; the exact fallback stack remains to be resolved during implementation. Do not depend on an external font service.

Use one family across both portals, with readable letterforms and hierarchy through weight, size, and spacing. Do not introduce a decorative display face for operational headings.

### Hierarchy

- **Page heading:** proposed starting range of 28–32px.
- **Body and form text:** proposed starting size of 16px.
- **Secondary text:** proposed starting size of 14px; preserve contrast and readability.
- Exact weights, intermediate heading sizes, line heights, and letter spacing: **[to be resolved during implementation]**.

These are approved starting points to verify in the rendered UI, not a completed type scale. Use readable numeric alignment for operational data when needed. Allow wrapping and text expansion rather than relying on fixed text heights.

**The Density Through Structure Rule.** Make staff views efficient through grouping, alignment, and spacing before reducing text size.

## Layout

Use a consistent 4px spacing rhythm. Starting guidance is 8px within closely related content, 16–24px between controls, and 24–32px between groups. Group by meaning; avoid an undifferentiated collection of cards. Exact container widths, grids, gutters, and breakpoints remain to be resolved per surface during implementation.

Passenger views prioritize phone use and readable content groupings. Staff views prioritize desktop/tablet use and consistent row alignment. Preserve comfortable controls at both densities; approximately 44px control heights are the approved starting guidance.

Both portals must reflow on narrow screens, support text zoom, and retain a clear reading and focus order. Forms must remain usable with the on-screen keyboard open. Staff tables require deliberate narrow-screen treatment that preserves labels, relationships, and actions; do not assume every table becomes a stack of cards.

The approved accessibility target is [WCAG 2.2 AA](https://www.w3.org/WAI/standards-guidelines/wcag/). Plan for keyboard operation, visible and unobscured focus, persistent form labels, readable contrast, accessible feedback, password-manager support, and reduced motion. Verify these in actual workflows before claiming conformance.

Use flexible layouts that can accommodate future translated text. Do not add language selectors or translations on the basis of this seed.

## Elevation & Depth

Use flat working surfaces with restrained tonal separation and borders. Reserve shadows for overlays rather than applying them to every form, card, or section. Exact shadow values remain **[to be resolved during implementation]**. Depth should clarify relationships and layering without competing with operational state.

## Shapes

Use modest corners and clearly bounded fields. Avoid excessive rounding and decorative containers. Exact radii, border widths, and icon treatment remain **[to be resolved during implementation]**; no component library exists yet.

## Do's and Don'ts

### Staff Portal Capitalization

Approved on 5 November 2026: use title case for staff page, section, and dialog headings, such as `Staff Accounts`, `Current Access`, and `Issue Temporary Password`.
Keep buttons, field labels, status text, and messages in sentence case. Preserve acronyms, proper names, and user-entered staff names exactly.

### Do:

- **Do** share the visual identity while adapting density and composition to each portal's users.
- **Do** keep primary actions clear and familiar, with persistent labels and visible focus.
- **Do** express important states through text as well as color.
- **Do** bundle Source Sans 3 and essential assets locally.
- **Do** verify proposed measurements and all interactive states during implementation.
- **Do** shape later screens within their approved implementation task and feature contract.

### Don't:

- **Don't** use decorative nautical symbols as interface ornament.
- **Don't** use glass effects, low-contrast labels, or excessive rounded cards.
- **Don't** substitute small text for thoughtful staff-view density.
- **Don't** promote the F-05 login composition into a template for every screen.
- **Don't** treat this seed as evidence of implemented components, tested accessibility, or completed Phase 1 workflows.
