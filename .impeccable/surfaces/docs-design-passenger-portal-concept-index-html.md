---
version: 1
slug: "docs-design-passenger-portal-concept-index-html"
primary_target: "docs/design/passenger-portal-concept/index.html"
related_targets: []
---

# Passenger portal concept

Scope: concept mockup of the essential passenger portal shell and how the F-09 sign-in and voyage summary join it. Mode: Operate. Phone first; one tablet/desktop frame.

Audience and job: a fictional passenger on board checks what they have planned, then finds and reserves dining and activities in the 3-day window. Eligible adults manage group reservations; minors only view.

Constraints: PRD 7, 8, 9, 10.1, 13, 14.1. Fictional F-04 fixture data. Show the approved complimentary-dining change deadlines (PRD 8.3). Show no paid-dining or activity cutoff (open decisions, PRD 23.1). No online payment.

## Direction contract

THESIS: Two jobs, two modes: "My plans" (what I have) and "What's on" (what I can get). Refuses the category-default hub of equal tiles and a five-tab bar.
OWN-WORLD: Bridge at Dusk tokens. Navy top band holds wordmark, bell, avatar, and the segmented mode switch. Sea Mist ground, 22px white cards, teal meters with text, amber ring only for "now".
STORY: The passenger sees today's own items first, trusts that only their confirmed items are there, then switches to What's on to reserve.
FIRST VIEWPORT: navy band (wordmark, bell count, avatar; mode switch full width), sub-tabs Itinerary/Managed/Saved, dismissible important banner, then today's ticket stubs.
FORM: Plans | What's on segmented shell, position 7 of 7, with ticket-stub items (fused from the jet-age ticket wallet challenger). seed: none (unavailable)
FINISH: unreviewed and undocumented is unfinished; this build ends with the finish review, the verdict, DESIGN.md, and every shipping raster carrying its provenance

## Unresolved

- Whether saved-only open-access items appear in My Itinerary (PRD 7.4 / A-07). Concept keeps them in Saved only.
- Cancellation and attendee-change cutoffs for paid dining and for ordinary reservable activities (PRD 23.1). The complimentary-dining cutoffs are approved in PRD 8.3.
