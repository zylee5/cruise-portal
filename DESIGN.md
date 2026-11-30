---
name: Cruise Portal
description: Bridge at Dusk — a navy command-deck chrome with teal open-water data and amber running-light accents, extracted from the approved Operations Overview reference.
colors:
  bridge-navy: "#0B2A45"
  channel-slate: "#4A6178"
  sea-mist: "#EEF6FA"
  deck-white: "#FFFFFF"
  hairline-mist: "#E3EEF4"
  tideline: "#CFE0EA"
  nav-mist: "#CFE3F3"
  nav-muted: "#9DBBD3"
  open-water: "#1E9BB0"
  signal-teal: "#1E7EA8"
  deep-channel: "#0B5A8C"
  running-light: "#FFE08F"
  beacon-amber: "#F4B860"
  ember: "#7A4300"
  amber-tint: "#FFE8C2"
  logged-navy: "#3B5B78"
  sea-glass: "#0B5A62"
  sea-glass-tint: "#D8F0EE"
  hover-mist: "#F2F8FB"
  sched-ink: "#0B4A78"
  faded: "#33506A"
  faded-tint: "#E8EEF3"
  faint-tide: "#9DB2C3"
  field-edge: "#7C93A6"
  distress-red: "#A3262A"
  distress-deep: "#7E1D21"
  distress-tint: "#FDECEA"
typography:
  display:
    fontFamily: "Outfit, 'Plus Jakarta Sans', system-ui, sans-serif"
    fontSize: "2.75rem"
    fontWeight: 700
    lineHeight: 1
    letterSpacing: "-0.01em"
  headline:
    fontFamily: "Outfit, 'Plus Jakarta Sans', system-ui, sans-serif"
    fontSize: "2.125rem"
    fontWeight: 700
    lineHeight: 1.1
    letterSpacing: "-0.01em"
  title:
    fontFamily: "Outfit, 'Plus Jakarta Sans', system-ui, sans-serif"
    fontSize: "1.5rem"
    fontWeight: 700
    lineHeight: 1.2
    letterSpacing: "-0.01em"
  body:
    fontFamily: "'Plus Jakarta Sans', system-ui, sans-serif"
    fontSize: "0.875rem"
    fontWeight: 500
    lineHeight: 1.4
  label:
    fontFamily: "'Plus Jakarta Sans', system-ui, sans-serif"
    fontSize: "0.8125rem"
    fontWeight: 600
    lineHeight: 1.3
rounded:
  sm: "10px"
  md: "12px"
  lg: "18px"
  xl: "22px"
  full: "999px"
spacing:
  xs: "4px"
  sm: "8px"
  md: "12px"
  lg: "16px"
  xl: "20px"
  2xl: "24px"
  3xl: "32px"
  4xl: "40px"
components:
  card:
    backgroundColor: "{colors.deck-white}"
    rounded: "{rounded.xl}"
    padding: "20px 22px"
  pill-control:
    backgroundColor: "{colors.deck-white}"
    textColor: "{colors.bridge-navy}"
    typography: "{typography.body}"
    rounded: "{rounded.md}"
    height: "44px"
  nav-item:
    textColor: "{colors.nav-mist}"
    typography: "{typography.body}"
    rounded: "{rounded.md}"
    padding: "11px 14px"
  nav-item-active:
    backgroundColor: "{colors.running-light}"
    textColor: "{colors.bridge-navy}"
    typography: "{typography.body}"
    rounded: "{rounded.md}"
    padding: "11px 14px"
  meter-track:
    backgroundColor: "{colors.hairline-mist}"
    rounded: "{rounded.full}"
    height: "10px"
  meter-fill:
    backgroundColor: "{colors.open-water}"
    rounded: "{rounded.full}"
  status-pill-live:
    backgroundColor: "{colors.amber-tint}"
    textColor: "{colors.ember}"
    rounded: "{rounded.full}"
    padding: "4px 10px"
  status-pill-done:
    backgroundColor: "{colors.logged-navy}"
    textColor: "{colors.deck-white}"
    rounded: "{rounded.full}"
    padding: "4px 10px"
  button-primary:
    backgroundColor: "{colors.deep-channel}"
    textColor: "{colors.deck-white}"
    typography: "{typography.body}"
    rounded: "{rounded.md}"
    height: "44px"
  button-primary-hover:
    backgroundColor: "{colors.bridge-navy}"
    textColor: "{colors.deck-white}"
  button-danger:
    backgroundColor: "{colors.distress-red}"
    textColor: "{colors.deck-white}"
    rounded: "{rounded.md}"
    height: "44px"
  button-danger-hover:
    backgroundColor: "{colors.distress-deep}"
    textColor: "{colors.deck-white}"
  text-field:
    backgroundColor: "{colors.deck-white}"
    textColor: "{colors.bridge-navy}"
    rounded: "{rounded.md}"
    height: "44px"
  mode-switch-active:
    backgroundColor: "{colors.running-light}"
    textColor: "{colors.bridge-navy}"
    typography: "{typography.body}"
    rounded: "{rounded.md}"
    height: "44px"
  day-picker-selected:
    backgroundColor: "{colors.bridge-navy}"
    textColor: "{colors.deck-white}"
    rounded: "{rounded.md}"
    height: "60px"
  date-tab-selected:
    backgroundColor: "{colors.deck-white}"
    textColor: "{colors.bridge-navy}"
    rounded: "{rounded.sm}"
  ticket-stub:
    backgroundColor: "{colors.deck-white}"
    textColor: "{colors.bridge-navy}"
    rounded: "{rounded.xl}"
  sheet:
    backgroundColor: "{colors.deck-white}"
    rounded: "{rounded.xl}"
    padding: "10px 20px 28px"
---

# Design System: Cruise Portal

## Overview

**Creative North Star: "Bridge at Dusk"**

Approved by the developer on 5 November 2026, replacing "Clear Wayfinding" in full. The system is extracted from the approved Operations Overview reference ([docs/design/Operations-Overview-html](docs/design/Operations-Overview-html/Main.dc.html)), the sole visual source for this direction. It is a command-deck chrome — a deep navy structural surface standing in for the ship's bridge — lit by one warm amber running-light accent and a teal open-water data color, with a flat layered horizon illustration (moon, ship, dusk-to-dawn sky) carried as a recurring signature rather than excluded as ornament. Cards sit on a cool, pale surface with generous radius and a soft navy-tinted shadow, never flat-bordered boxes.

The Staff Portal is desktop/tablet first, directly evidenced by the reference: a sticky full-height sidebar, dense multi-column stat and session grids, and compact tabular rows. The Passenger Portal is phone first, per existing product requirements. The reference has no phone screen, so the passenger shell is new work in the same token language. Since F-09 and R-02 to R-07 it has shipped as a navy top band with a two-way "My plans / What's on" switch, sub-tabs, and single-column cards, with the ticket stub as its signature. Shared identity does not require identical navigation, composition, or density between the two portals.

Revised on 12 November 2026 to record the shipped passenger shell, the staff drawer, motion, and the components added after UI-01. The Self-Explaining Rule (Components) was approved by the developer on the same date.

This replaces every prior visual decision, including the ones it reverses directly: the reference uses illustrated nautical ornament and 22px card radii, both of which the previous system explicitly prohibited. Nothing from "Clear Wayfinding" — palette, type pairing, radius scale, elevation stance, or the staff title-case convention — carries forward.

English remains the initial interface language; layouts must still accommodate future translation. Outfit and Plus Jakarta Sans must be bundled locally: the reference loads them from `fonts.googleapis.com`, which conflicts with the ship-local, no-external-CDN constraint ([TDD_v0.17.md §1.3](docs/TDD_v0.17.md)) the previous system already had to satisfy. Treat this as an implementation task, not a visual decision.

Motion is not evidenced in the static reference. The Staff Portal sets it as follows. All motion uses one ease-out curve (`cubic-bezier(.16, 1, .3, 1)`). Hover and border changes take 150ms. A dialog opens with a short rise and fade, and a disclosure chevron turns, in 200ms. The narrow-screen drawer slides in 280ms. With reduced motion, every transition takes 0s. The Passenger Portal has no motion yet. New passenger motion uses the same curve and durations.

**Key Characteristics:**

- Navy command-deck chrome, teal open-water data color, amber running-light accent.
- Outfit for display numerals and headings; Plus Jakarta Sans for body and UI text.
- Soft, generously rounded cards (22px) with a navy-tinted dual shadow; full-pill controls, chips, and meters.
- A flat layered horizon illustration as a recurring signature element, not excluded ornament.
- Status communicated by pill + text + (where applicable) icon, never color alone.
- WCAG 2.2 AA as the accessibility target, carried forward as a baseline independent of visual world, not a conformance claim.

## Colors

A cool neutral base (navy chrome, pale mist surfaces) carries one committed teal data/action family and one warm amber highlight family, plus a small set of muted semantic pairs for status chips. This is a full-palette strategy, not restrained neutrals-plus-one-accent: color does real work here, distinguishing live/scheduled/done/active/expired state at a glance.

### Primary

- **Open Water** (`#1E9BB0`): meter and progress-bar fill. Contrast against Hairline Mist track is 2.79:1 — below text thresholds, but this fill is always paired with a numeric value in text, never the sole carrier of meaning.
- **Signal Teal** (`#1E7EA8`): keyboard-focus rings, scheduled/pending outline chips. 4.17:1 against Sea Mist.
- **Deep Channel** (`#0B5A8C`): hero numerals, text links, deep accent text. 7.35:1 against white.

### Neutral

- **Bridge Navy** (`#0B2A45`): the sidebar/chrome surface and primary text/heading ink — one token serving both roles, as the reference uses them near-interchangeably. 13.4–14.7:1 against Sea Mist/white.
- **Channel Slate** (`#4A6178`): secondary text, captions, labels. 5.9–6.4:1.
- **Sea Mist** (`#EEF6FA`): page background.
- **Deck White** (`#FFFFFF`): card and working-surface background.
- **Hairline Mist** (`#E3EEF4`): row dividers, meter track background.
- **Tideline** (`#CFE0EA`): borders of pill controls and buttons, whose text labels identify them. 1.35:1 against white, so never the only boundary of a text field.
- **Field Edge** (`#7C93A6`): text-field, select, and textarea borders. 3.19:1 against Deck White, meeting the 3:1 non-text contrast need for a field whose border is its only boundary. Place fields on Deck White, not Sea Mist (2.92:1). Added on 5 November 2026 (UI-01); the reference has no text fields.
- **Nav Mist** (`#CFE3F3`): default (inactive) sidebar nav-item text on Bridge Navy. 11.0:1.
- **Nav Muted** (`#9DBBD3`): sidebar wordmark subtitle and sign-out text. 7.3:1.
- **Hover Mist** (`#F2F8FB`): hover fill of rows and secondary controls, the selected radio card, and quiet note boxes.

### Accent

- **Running Light** (`#FFE08F`): active sidebar nav-item fill, paired with Bridge Navy text (11.3:1). The system's one warm highlight for "you are here."
- **Beacon Amber** (`#F4B860`): the "live now" ring around an in-progress session card, and the accent color on the hero banner's status label. Reserve for genuine live/attention states; it loses meaning if used decoratively.

### Status Pairs

Each status is a background tint + a darker text color from the same family, always rendered as a pill with its label as text (icon optional, never required to carry meaning alone):

- **Logged** (done/completed): `#3B5B78` bg, white text, with a ✓ glyph. 7.11:1.
- **Live** (in progress): **Amber Tint** `#FFE8C2` bg, **Ember** `#7A4300` text. 6.68:1.
- **Scheduled** (upcoming): Deck White bg, Signal Teal inset outline, **Sched Ink** (`#0B4A78`) text. 9.27:1.
- **Active** (good standing, e.g. an account or role state): **Sea Glass Tint** `#D8F0EE` bg, **Sea Glass** `#0B5A62` text.
- **Expired**: **Faded Tint** `#E8EEF3` bg, **Faded** `#33506A` text.
- **Withdrawn/inactive**: Deck White bg, **Faint Tide** `#9DB2C3` outline, Channel Slate text, optionally struck through.

### Error

Developer-approved addition, 5 November 2026 (UI-01). The reference shows no error state.

- **Distress Red** (`#A3262A`): error text, invalid-field borders, error-summary borders, and destructive-button fill. 7.32:1 against white (also with white text on it), 6.69:1 against Sea Mist, 6.4:1 against Distress Tint.
- **Distress Deep** (`#7E1D21`): destructive-button hover. 10.07:1 with white text.
- **Distress Tint** (`#FDECEA`): error-summary background.

**The Errors Speak Rule.** An error always has text that names the problem; color, border, and tint only reinforce it. Distress Red is for errors and destructive actions only, never decoration or emphasis.

**The Meaning Beyond Color Rule.** Every status pill pairs its color with a text label (and sometimes an icon); no state is color-only. This is evidenced directly in the reference, not an inherited policy.

**The One Warm Accent Rule.** Running Light and Beacon Amber are the system's only warm accents, reserved for "active now" and "live now." Distress Red is not an accent; it marks errors and destructive actions only. Everything else — including all data, links, and meters — stays in the navy/teal/slate family. Spending the amber family on anything else (decorative badges, generic CTAs) dilutes the one signal it's built to carry.

These contrast figures cover solid foreground/background pairs only; verify each actual adjacent surface, hover, and disabled treatment during implementation.

## Typography

**Display/Headline Font:** Outfit (600, 700), with a local sans-serif fallback.
**Body/UI Font:** Plus Jakarta Sans (400–700), with a local sans-serif fallback.

Both must be self-hosted; do not depend on an external font service (ship-local constraint, carried forward as a hard technical requirement independent of this visual world).

**Character:** Outfit's slightly geometric, tightly tracked letterforms (-0.01em) carry numerals and headings with a confident, instrument-panel feel; Plus Jakarta Sans stays purely functional underneath it for body and UI text. The pairing is deliberately two voices, not one shared family — a reversal of the previous single-family rule.

### Hierarchy

- **Display** (700, 44px / `2.75rem`, line-height 1): hero KPI numerals.
- **Headline** (700, 34px / `2.125rem`, line-height 1.1): page heading.
- **Title** (700, 24px / `1.5rem`, line-height 1.2): section headings; card/item titles step down to 20px at the same weight.
- **Body** (500, 14px / `0.875rem`, line-height 1.4): default UI and body text; emphasized rows (e.g. announcement titles) step up to 600/15px.
- **Label** (600, 13px / `0.8125rem`, line-height 1.3, Channel Slate): captions, field labels, micro-context under a stat. Not uppercase.
- **Pill text**: 12px, 700, set within its status-pair colors.

**The Numerals Lead Rule.** Where a screen's job is to report a count (passengers onboard, reservations, admissions), that number is Display-scale Outfit, not a smaller styled label — the number is the content.

## Layout

A 4px-based spacing scale: 4 / 8 / 12 / 16 / 20 / 24 / 32 / 40px. The reference's own markup uses finer ad hoc values (6, 14, 18, 22...); this scale reproduces the same rhythm as clean steps rather than every incidental pixel.

**Staff Portal** (desktop/tablet-first, directly evidenced): a 248px fixed sidebar, sticky and independently scrollable at ≥901px, that disappears entirely at ≤900px. Main content padding 28/36/40px. Multi-column grids (stat tiles, session cards) run 4-up on wide screens and collapse to 2-up at ≤900px rather than stacking to single column. Dense tabular rows drop a secondary column at narrow widths instead of becoming cards — labels and relationships stay visible, nothing collapses into an unlabeled stack.

**The Column Width Rule.** A page sets its content width once, on its column: the full main column for lists and overviews, 900px for a menu editor, and 820px for a form page. Banners, cards, forms, and loading skeletons fill the column and set no width of their own, so their edges line up. A new width belongs to the page column, never to one element (developer decision, 23 November 2026).

**At 900px and below, a drawer replaces the sidebar.** A Menu button in the top bar opens it. The drawer is the same navy sidebar, sliding in from the left over a navy scrim, with a Close button at its top. At 640px and below, table rows become stacked cards.

**Staff sign-in matches the passenger sign-in (UI-03).** Both use the same split frame from 901px. At 900px and below, both use the passenger horizon band with the card over its lower edge. The brand panel names the portal below the wordmark, and the heading is "Sign in". A "Show password" text control sits next to the field label.

**Passenger Portal** (phone first, not evidenced in the reference): it uses the same tokens, with its own shell.

- **Phone:** one column with 16px side gutters and 14px between cards. The navy band and the sub-tabs span the full width. The sub-tabs stay at the top of the screen as the page scrolls.
- **From 901px:** the signed-in pages stay one column, 720px wide and centred. The band keeps the switch at 380px, centred. Bottom sheets become centred 480px dialogs.
- **Sign-in:** from 901px it uses the staff portal's split frame, with the navy brand panel and horizon art on the left.

Treat the passenger shell as new composition in an established world. Do not extend the staff layout to the phone.

All controls: 44px minimum height. Both portals reflow on narrow screens, support text zoom, and keep a clear reading/focus order; forms stay usable with the on-screen keyboard open.

## Elevation & Depth

Surfaces are not flat. Resting cards carry a soft, navy-tinted dual shadow (`0 1px 2px rgba(10,42,74,.06), 0 10px 30px rgba(10,42,74,.07)`) that reads as lift without hard edges. Floating overlays (the calendar/date-picker popover) step up to a heavier version (`0 2px 4px rgba(10,42,74,.08), 0 18px 44px rgba(10,42,74,.22)`). This is a direct reversal of the previous flat-surfaces stance.

### Shadow Vocabulary

- **Resting** (`0 1px 2px rgba(10,42,74,.06), 0 10px 30px rgba(10,42,74,.07)`): default card elevation.
- **Floating** (`0 2px 4px rgba(10,42,74,.08), 0 18px 44px rgba(10,42,74,.22)`): popovers, overlays, anything detached from the page flow.
- **Live ring** (`0 0 0 2px #F4B860` composed with the Resting shadow): the "in progress now" treatment — a colored ring stands in for extra elevation rather than a bigger shadow.

**The Ring, Not Shadow, Rule.** Attention states (live-now, today) are marked with a colored inset ring (Beacon Amber), never by escalating shadow depth. Shadow depth encodes layering (resting vs. floating); color encodes state.

## Shapes

A generous, consistent radius scale, not modest corners: 10px (small controls — calendar day cells), 12px (buttons, inputs, nav items), 18px (floating popovers), 22px (cards), and full pill (999px) for chips, meters, and avatars. Borders are hairline (`#E3EEF4`) for internal dividers and a slightly stronger Tideline (`#CFE0EA`) tone for control boundaries. Outline-only chips (Scheduled, Withdrawn) use an inset ring rather than a drawn border, keeping their footprint identical to filled chips.

## Components

### Navigation (sidebar, Staff Portal)

Icon + label rows, Nav Mist text on Bridge Navy, 12px radius, 11px/14px padding. The active item fills solid Running Light with Bridge Navy text and 700 weight — the only place a nav item gets a filled background. Grouped sections (e.g. "Administration") get a small Channel-Slate-family caption label, not a visual divider. A flat illustrated ship/ocean/moon scene anchors the sidebar's bottom edge as a signature element.

### Buttons / Pill Controls

- **Shape:** full 12px radius, 44px min height.
- **Default:** Deck White background, Bridge Navy text, Tideline border; hover shifts to a faint Hairline-family tint.
- **Primary:** Deep Channel fill, white 600 text, same 12px/44px shape; hover Bridge Navy. Developer-approved, 5 November 2026 (UI-01); the reference shows no filled button. One primary action per form or dialog.
- **Danger:** Distress Red fill, white text; hover Distress Deep. Destructive confirmations only.
- **Secondary:** the default pill control above. Use it beside a primary or danger action.
- **Disabled:** 0.4 opacity, default cursor. A pending action keeps its pending label as text.

### Inputs / Fields

- **Style:** Deck White fill, 1px Field Edge border, 12px radius, 44px minimum height, Bridge Navy text. Labels sit above the field in Label type, but in Bridge Navy rather than Channel Slate, because they name what is required.
- **Focus:** 2px Signal Teal ring outside the border.
- **Error:** Distress Red border, linked Distress Red message below the field, and an error summary (Distress Tint fill, Distress Red border, 12px radius) above the form.
- **Selects** use the same shape with a Bridge Navy chevron. **Checkboxes** use a Deep Channel accent at 24px.

### Status Pills / Chips

Full-pill radius, 4px/10px padding, 12px/700 text. Background + text color pair per status (see Colors → Status Pairs); outline variants (Scheduled, Withdrawn) use an inset ring instead of a fill.

### Meter / Progress Bar

10px-tall full-pill track in Hairline Mist, filled with Open Water. The fill turns Logged Navy for a completed or past state, and for a full session. Always paired with a text value nearby — never the only indicator of a quantity.

**Room bar (Entry page).** A 12px segmented meter shows how the seats are used. Open Water segments show entries with a reservation. Deep Channel segments show walk-in entries. A 30% Open Water tint shows places that reservations still hold. The empty track shows free seats. Segments have a 2px gap. A key under the bar groups the parts by who they are. "Reservations" lists "123 arrived" and "89 expected". "Walk-ins" lists "4 admitted". Each part shows a swatch, a number, and a short label. The "N of N seats left" line above the bar gives the free seats.

### Cards / Containers

- **Corner Style:** 22px.
- **Background:** Deck White on a Sea Mist page.
- **Shadow Strategy:** Resting (see Elevation).
- **Border:** none at rest; a Beacon Amber ring substitutes for a border on a "live" card.
- **Internal Padding:** 20–22px.

### Feed / List Rows

Flush rows inside a card, hairline top border between items (none on the last), 12px radius hover highlight, trailing chevron (›) as the universal "view detail" affordance. Two-line content (title + meta) left-aligned, timestamp and chevron right-aligned.

### Navigation (top band, Passenger Portal)

A navy band holds the wordmark and the avatar, which opens the voyage page. When the avatar's page is open, a Running Light ring marks it. Under them, a full-width two-way switch selects "My plans" or "What's on". The selected half fills with Running Light and Bridge Navy text, like the active staff nav item. Under the band, text sub-tabs mark the current tab with a 3px Deep Channel underline. Today the sub-tabs are Itinerary and Managed under My plans, and Dining under What's on. Later tasks add Saved, Activities, and the messages bell (N-01) in the same pattern.

### Breadcrumbs (Staff Portal)

A detail page starts with a breadcrumb trail in Label size. Links are Deep Channel and 600 weight, separated by a Faint Tide "›". The current page is Bridge Navy and is not a link.

### Date Selection

- **Passenger day picker:** three equal day buttons (today and the next two days). The selected day fills with Bridge Navy and white text.
- **Staff date tabs:** a segmented control on a Sea Mist track at the top of a card. The selected tab is a raised white segment. Past dates use a lighter weight. The strip scrolls sideways when the voyage has more dates than fit, and fades at the cut edge.

### Session Rows and Tables

- **Staff session table:** the status chip comes first, then the session name in 700 weight with its time below in Channel Slate. Links to related pages (for example Reservations) sit under the time in Label size. An ended row fades to 72% opacity, except its status chip.
- **Passenger session row:** the meal in Outfit, the time below it, and one action on the right (Reserve, My reservation, or a status pill). Lines with a small icon give admission, the booking close, and who has seats. A meter with "N seats left" closes the row.

### Reservations Card (Staff Portal)

One card holds a session's capacity and its reservations.

- **Capacity bar:** at the top of the card. The status chip and the admission label sit on the left. On the right, a line reads "**N** reserved · **X of Y** seats left", with the numbers in Outfit, and a meter below it. The meter fill is Logged Navy for an ended session.
- **Table:** attendees, seats, and manager. When the creator is not the manager, a "Created by …" line in Label size sits under the manager.
- **Minor tag:** a small Faded Tint pill with Faded text, after the name. Use it wherever a list names passengers.
- **Empty:** the card keeps the capacity bar and says "No reservations for this session."

### Ticket Stub (signature, Passenger Portal)

An itinerary item is a ticket stub. The left part shows the start time in Outfit Deep Channel, with the end time below it. A dashed Tideline perforation, with half-circle notches cut at its top and bottom, separates it from the title and details. A past stub loses its shadow and sits on Hover Mist.

### Sheets and Dialogs

- **Passenger:** on a phone, a task opens as a bottom sheet. It has a 22px top radius, a grip bar, and the Floating shadow over a navy scrim at 50%. A confirmation opens as a centred dialog with 22px corners. From 901px, sheets become centred dialogs.
- **Staff:** a dialog is centred, with a Floating shadow and a navy backdrop at 50%. It has one primary or danger action, and a secondary Cancel.
- **Result:** a completed task shows a round Sea Glass check mark, a short title, and the key facts. It does not show an extra success banner.

### Empty, Loading, and Result States

- **Empty:** a card names what is missing in a short heading. It offers the next action when one exists.
- **Loading:** a skeleton of rounded Hairline Mist bars in the shape of the content, with a hidden "Loading…" status for screen readers.
- **Notice and error:** a notice uses Hover Mist with a Tideline border. An error uses Distress Tint with a Distress Red border (see The Errors Speak Rule).
- **Load error:** a page or a part of a page that cannot load shows one line of Distress Red text after an alert icon. The text is body size and 600 weight, for example "Assigned staff could not load. Try again later." It has no tint, no border, and no retry button. A reload of the page tries again. When only one part fails, the rest of the page keeps working (developer decision, 29 November 2026).
- **File error:** a file control is a field. A file that cannot be used shows one Distress Red line below the file card, as a field error does, with no tint and no border: an alert icon, then the file name and the reason in one sentence, for example "**menu.pdf can’t be used.** The file did not pass the security check." A × at the end closes it (see The Dismiss Exception). The line shows only for a file chosen during this visit.
- **Read only:** a page that staff can see but not change starts with a Faded Tint note with a lock icon, for example "Read only. Passengers change their own reservations. You can’t change them here."
- **No access:** the page shows no advance hint about missing permissions. When staff open a page that they cannot use, it says so in plain words, for example "You can’t add or change sessions at this restaurant.", with a link back.

### Hints and Helper Text

Approved by the developer on 12 November 2026.

**The Self-Explaining Rule.** Labels, state, structure, and feedback carry the explanation. Add a hint only when the screen cannot show the information in another way.

Before you add a hint, try these in order:

1. **Label.** A control names its action, for example "Release place". A disabled control names its condition.
2. **State.** Use a disabled control, a chip, an empty cell, or a muted row.
3. **Structure.** Use headings, grouping, or a preview of the real content.
4. **Feedback.** After the action, a confirmation or an error names the result and the next step.

Explain a business rule at the point where it applies, for example in a refusal or on a disabled action. Do not explain it in advance at the top of a page.

A hint is permitted when it states one of these:

- A consequence that the screen cannot show: who else is affected, what is recorded, or what cannot be undone.
- A constraint that the user must know before acting, for example accepted file types or a size limit.
- Why a control that users expect is not there, for example a missing permission. Another example is "Release opens at 18:15" above a list that has no Release buttons before the grace period ends.

A hint must not:

- Repeat a label, a heading, or another hint.
- Explain how to use a visible control, for example "Drag to reorder".
- Describe what the screen already shows.
- Carry notes for reviewers, phases, or other tasks. These go in mock captions, contracts, or reports.

Empty states, errors, confirmations, and dialog text that states a consequence are not hints. Keep them complete.

Every state that a user relies on must also exist as text, in the visible label or in the accessible name or description. A required field uses `required`. A constraint links to its field with `aria-describedby`. When the reason for a disabled action matters, put the reason in the label, or use `aria-disabled` so that the control can still take focus.

A tooltip does not make a control self-explaining, because touch and keyboard users cannot rely on it. An icon without text is not self-explaining. When a clear label and a short label compete, use the clear label, because translated labels become longer.

**The Dismiss Exception.** A × can close a message without a text label, because users everywhere know it. It is Channel Slate, 18px, in a 44px round target, with an accessible name that names the message, for example "Dismiss the message about menu.pdf". It only closes the message and has no other effect. Every other icon-only control still needs text (developer decision, 23 November 2026).

Passenger screens serve occasional phone users who can read English as a second language. The bar for "the screen makes this clear" is higher there than on staff screens.

### Status and Result Text

Approved by the developer on 13 November 2026.

**The One-Fact Line Rule.** A status label, a result heading, or a line in a result card states one fact as one phrase.

- Do not join two facts with " · ", for example "Admitted · Reserved". Write one phrase, for example "Admitted with reservation", or put each fact on its own line.
- Do not put two sentences on one line. Do not end a label or a line with a full stop.
- Put a number inside the phrase, for example "**33** seats left" or "1 of 3 arrived".
- Give each part of a total its own label, for example the key under the Entry page room bar. Do not use a slash. Set the parts one step smaller than the total.
- In a dialog, write each consequence as its own line with an icon, for example "Iris and Kai keep their places".

The rule applies to new screens and to new items on existing screens, from M3. Shipped screens that join items with " · " keep that pattern until a task changes them. Examples are the R-07 passenger reservation header and attendee tags. When a new item goes into one of these lists, show the new item on its own line.

### Floating Calendar / Overlay

18px-radius popover, Floating shadow, selected day solid Bridge Navy fill, today marked with a Beacon Amber inset ring, out-of-range days muted and disabled. This is the reference pattern for any date-scoped staff control, not a one-off.

## Do's and Don'ts

### Do:

- **Do** use the navy/teal/slate family for everything except the two deliberately rare warm accents (Running Light, Beacon Amber) and Distress Red for errors.
- **Do** carry the flat layered horizon illustration as a recurring signature in chrome/hero areas of the Staff Portal; author new illustration in the same flat, geometric, limited-palette style rather than photographic or glossy imagery.
- **Do** pair every status pill's color with a text label.
- **Do** bundle Outfit and Plus Jakarta Sans locally; no external font service.
- **Do** use a colored ring, not added shadow, for live/attention states.
- **Do** keep the Passenger Portal on its own shell (navy band, My plans / What's on switch, sub-tabs, ticket stubs) in this token language, rather than shrinking the Staff Portal sidebar layout.
- **Do** let labels, state, structure, and feedback explain the screen. Add a hint only when The Self-Explaining Rule permits it.
- **Do** explain a business rule where it applies, for example in a refusal, or in one line where an expected action is missing ("Release opens at 18:15").

### Don't:

- **Don't** treat illustrated ornament as excluded decoration — it's a system pillar here, a direct reversal of the previous rule.
- **Don't** flatten the card radius or shadow back toward "modest corners" — 22px and a soft dual shadow are the committed shape and elevation, not a starting guess.
- **Don't** spend the amber accent family on anything other than "active now" / "live now" states.
- **Don't** rely on the Open Water meter fill's color alone for meaning (2.79:1 against its track) — always pair it with a text value.
- **Don't** apply the old staff title-case heading convention; both portals use sentence case, matching the reference throughout, including its own staff-portal nav and headings.
- **Don't** join two facts with " · " or write two sentences on one status line in new UI. Follow The One-Fact Line Rule.
- **Don't** promote this dashboard's specific 4-column grid, hero-banner composition, or sidebar nav inventory into a system-wide template — those are this screen's content and composition, not reusable rules. The palette, type, radius, elevation, and component language are what generalize.
- **Don't** add a hint that repeats a label or heading, describes what the screen shows, or explains how to use a visible control.
- **Don't** move a hint into a tooltip or replace a label with an icon and call the control self-explaining.
- **Don't** treat this document as evidence of implemented components, tested accessibility, or completed Phase 1 workflows — it records an approved visual direction, not a build.
