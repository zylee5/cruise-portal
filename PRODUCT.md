# Product

<!-- impeccable:product-schema 1 -->

## Platform

web

## Sources of Truth

This record summarizes confirmed product context. It does not replace the approved requirements, technical design, implementation plan, or feature contracts:

- [PRD](docs/PRD_v1.2.md): approved product requirements and open decisions in Section 23.1.
- [TDD](docs/TDD_v0.17.md): approved technical design and implementation constraints.
- [Implementation plan](docs/IMPLEMENTATION_PLAN_Phase1.md): execution order and completion status. Phase 1 is the active phase.
- [Feature contracts](docs/contracts): approved feature-specific requirements.

Use these documents for detailed rules and approval gates. Resolve changes in the applicable source before updating this summary.

## Users

Passengers use the passenger portal to find onboard dining and ordinary activities, manage applicable reservations, and view their own itinerary and messages. Eligible adults can manage group reservations within their booking group. Minors can access the portal but cannot create or change reservations.

Authorized staff use a separate staff portal to manage the applicable services. Phase 1 includes administrators, restaurant staff, and activity venue staff, with access controlled by permissions and venue assignments. Terminal and gangway workflows belong to Phase 2.

## Product Purpose

Cruise Portal provides passenger services and selected crew operations for one cruise ship across multiple voyages.

Phase 1 must deliver a working passenger-services portfolio demonstration using fictional passenger and voyage data only. Passengers must be able to use dining and ordinary activity services. Authorized staff must manage those services under the approved eligibility, capacity, access, and audit rules. The first end-to-end business workflow is a dining reservation.

## Operating Context

The product has separate passenger and staff web applications. Each voyage has its own operational data. Restaurants, activity venues, and cabins are permanent ship resources. Booking groups contain voyage-specific passengers. Voyage participation and physical onboard or ashore status are separate facts.

Development and verification use Docker Compose. Phase 1 requires local implementation and verification before cloud deployment of the complete MVP. Fictional passengers may represent completed boarding and use simulated cruise-card scans and already-activated individual PINs. These arrangements do not remove eligibility or onboard-state requirements.

The eventual ship-local deployment must provide core onboard services over the ship network without external internet access. Passengers must be able to reach the portal through onboard Wi-Fi without buying an external-internet package. Ship-local deployment and cloud-to-ship synchronization belong to Phase 2. Phase 1 does not establish that they work.

## Capabilities and Constraints

Phase 1 covers voyage and passenger records, authentication, role-based access, and essential audit records.
Its passenger services include dining, ordinary activities, itineraries, saved activities, announcements, notifications, and reminders.
It also includes manual external-payment records and a basic operational dashboard. Implement these in the approved plan's order, one task at a time with developer approval gates.

Keep the passenger's personal itinerary separate from reservations they manage. The itinerary contains only that passenger's own confirmed attendance items. Group reservations retain individual attendee allocations and distinguish the original creator from the current manager.

Passenger login uses booking reference and individual PIN. Do not add a third login field. Staff login uses Staff ID and password. Protect private data and enforce access on the server. Essential security and audit controls apply in every phase.

Use the TDD's modular monolith, PostgreSQL, and separate React + TypeScript + Vite SPAs. Preserve module ownership and consistency rules. Core onboard functions must not acquire external-internet dependencies that prevent later ship-local operation.

Phase 1 excludes real pre-check-in, identity OCR, physical card issue, gangway confirmation, cloud-to-ship synchronization, supervised children's activities, and Phase 3 retention and restricted-export functions. The product excludes online payment processing, payment gateways, internal passenger billing accounts, fleet management, and the other functions listed in PRD Section 2.2.

Do not invent missing business rules or promote examples and unfinished feature contracts to approved decisions. Obtain approval for required feature contracts before dependent implementation. Do not claim real-data production, ship-local operation, or safety compliance on the basis of fictional-data demonstrations.

## Evidence on Hand

The repository contains the [backend](backend), [passenger application](frontend/passenger), and [staff application](frontend/staff).
[README.md](README.md) describes the available workflows and local demonstration setup. The implementation plan records task completion.
[DESIGN.md](DESIGN.md) records the approved visual system. Applicable contracts identify the approved [design references](docs/design).
Planned capabilities are requirements, not evidence of completed functionality. Demonstration content must be fictional.
Do not invent real passenger data, customer endorsements, operational results, or accessibility-conformance claims.

## Product Principles

- Complete a useful passenger workflow in small, reviewable increments, starting with dining.
- Preserve individual passenger eligibility, privacy, and attendance when someone manages a group reservation.
- Make operational state and capacity reliable through server checks, atomic changes, and required history.
- Keep essential authentication, authorization, and audit controls in every phase.
- Preserve the ability to operate core onboard services on the ship network without external internet.

## Open Decisions

Use [PRD Section 23.1](docs/PRD_v1.2.md#231-document-authority-and-open-product-decisions) for current open product decisions.
Use [TDD Section 10](docs/TDD_v0.17.md#10-open-decisions-and-implementation-gates) and the implementation plan for technical and feature-contract gates.
This record does not select defaults or maintain a separate decision list.
The documentation's English and Simplified Technical English conventions do not establish an interface-language requirement.
