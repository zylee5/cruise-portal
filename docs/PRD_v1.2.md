# CRUISE PASSENGER AND CREW OPERATIONS PORTAL

**PRODUCT REQUIREMENTS DOCUMENT (PRD)**

**Document version:** 1.2  
**Date:** 29 October 2026  
**Status:** Approved requirements baseline; unresolved decisions in Section 23  
**Language:** ASD-STE100 Simplified Technical English style  
**System scope:** One cruise ship with multiple voyages

---

# 1. PRODUCT OVERVIEW

## 1.1 Purpose

The Cruise Passenger and Crew Operations Portal is a web application.

The application manages passenger services and selected crew operations on one cruise ship.

The system supports these passenger operations:

- Online pre-check-in
- Identity verification
- Terminal check-in
- Cruise-card issue
- Boarding and disembarkation
- Dining reservations
- Activity reservations
- Attendance records
- Passenger notifications

The system also gives operational functions to authorized staff.

These staff include:

- Ship administrators
- Terminal staff
- Gangway staff
- Restaurant staff
- Activity venue staff

## 1.2 System Deployment

The system must support two deployment environments.

**Ship-local production environment**

The ship-local system must operate on the ship's local network.

Core onboard operations must not require an external internet connection.

Passengers must be able to use the ship-local portal over onboard Wi-Fi without buying an external-internet package.

**Cloud environment**

The cloud system must support online access.

The cloud environment must also support the portfolio demonstration.

The system must securely synchronize online pre-check-in data to the ship-local system.

## 1.3 System Architecture

The backend must use a modular monolith architecture.

PostgreSQL must be the primary relational database.

The backend must have separate modules for the applicable business functions.

The same application design must support ship-local and cloud deployment.

The technical design stage will specify these items:

- Backend framework
- Frontend framework
- Deployment infrastructure
- Synchronization protocol
- Internal communication methods

---

# 2. SYSTEM SCOPE

## 2.1 Included Functions

The system must support these functions:

1. Ship and voyage management
2. Passenger pre-check-in
3. Passenger identity verification
4. Terminal check-in
5. Cruise-card issue
6. Gangway operations
7. Passenger portal
8. Dining management
9. Activity management
10. Supervised children's activities
11. Staff account management
12. Role-based access control
13. Notifications and announcements
14. Manual payment records
15. Basic operational dashboard
16. Audit records
17. Data retention
18. Legal holds
19. Permanent data deletion
20. Restricted-record access
21. Restricted-record exports
22. Manual outage procedures
23. Recovery and record reconciliation

## 2.2 Excluded Functions

The system will not support these functions:

- Multiple-ship fleet management
- Housekeeping management
- Cabin service management
- Maintenance management
- Separate security incident management
- Complete crew human resources management
- Online payment processing
- Internal passenger billing accounts
- Payment gateway integration
- Advanced historical analytics
- Custom report builders
- Automatic offline scan authorization
- Microservices architecture

---

# 3. SHIP AND VOYAGE MANAGEMENT

## 3.1 Ship Structure

The system must manage one cruise ship.

The ship can have multiple voyages.

Restaurants and activity venues are permanent ship resources.

Each voyage has its own operational data.

Authorized staff can change the ship-local timezone during a voyage. The effect on existing schedules and reminders remains an open product decision (Section 23).

Voyage data includes:

- Passenger records
- Voyage schedules
- Dining sessions
- Activity sessions
- Reservations
- Attendance records
- Announcements
- Notifications

## 3.2 Voyage Status

The system must record the status of each voyage.

The voyage status and passenger movement status are different data items.

A passenger can be ashore during an active voyage.

A shore visit must not automatically end the passenger's voyage participation.

## 3.3 Early Disembarkation

Authorized staff must confirm permanent early disembarkation.

The system must record the action in the audit history.

The system must end the affected passenger's voyage participation.

The system must release capacity from that passenger's applicable future reservations.

The system must not automatically end the participation of other passengers in the same booking group.

## 3.4 Final Disembarkation

The system must use actual final-port arrival information.

Authorized staff must confirm passenger disembarkation through the applicable gangway process.

The system must not use the scheduled arrival time alone to complete passenger disembarkation.

---

# 4. PASSENGER PRE-CHECK-IN

## 4.1 Booking Group Verification

The primary guest must provide these items:

- Booking reference
- Primary passenger surname
- Email one-time password (OTP)

The system must verify the information before it permits pre-check-in.

The primary guest can enter information for passengers in the same booking group.

## 4.2 Passenger Information

The system must keep a separate pre-check-in form for each passenger.

The form must contain the required passenger information.

This information includes:

- Personal information
- Passport or identity-document details
- Full identity-document image
- Emergency-contact information
- Required declarations

## 4.3 Document Processing

The system must use optical character recognition (OCR) on uploaded identity documents.

The system must show the extracted information to the primary guest.

The primary guest must confirm the information.

The system must identify differences between the entered information and the extracted information.

A difference must not automatically prevent submission.

The system must show the difference to authorized staff for review.

## 4.4 Staff Review

Authorized staff must be able to review submitted pre-check-in forms.

Staff can approve information or request corrections.

If staff request a correction, the system must unlock the affected passenger's form.

The primary guest can correct the information in that form.

The primary guest must submit the form again.

The system must lock the form after the new submission.

The system must send an email notification when a correction is necessary.

## 4.5 Audit Records

The system must record these events:

- Initial submission
- Staff review
- Correction request
- Corrected submission
- Applicable approval

The audit history must identify the responsible user and the event time.

---

# 5. TERMINAL CHECK-IN AND CRUISE CARDS

## 5.1 Terminal Identity Verification

At the terminal, authorized staff must examine the passenger's original identity document.

Staff must compare the document information with the passenger record.

Staff must also compare the document photograph with the passenger.

The system must record the applicable verification results.

## 5.2 Cruise-Card Issue

Each passenger must receive an individual physical cruise card.

Each card must contain a unique opaque credential.

The credential must not directly show sensitive passenger information.

The system must link the credential to the applicable passenger record.

## 5.3 Passenger Portal Credentials

Each passenger must receive an individual temporary personal identification number (PIN).

The passenger must replace the temporary PIN at first login.

## 5.4 First Boarding

Authorized gangway staff must confirm the passenger's first boarding.

After this confirmation, the system must set the applicable passenger status to active and onboard.

The passenger can then use the applicable onboard reservation functions.

---

# 6. GANGWAY OPERATIONS

## 6.1 Cruise-Card Scan

Gangway staff must scan a passenger's cruise card for each applicable movement.

These movements include:

- First boarding
- Exit during a port visit
- Return from a port visit
- Final disembarkation

The system must find the passenger record from the cruise-card credential.

The system must show the full identity-document image to authorized gangway staff.

Staff must compare the identity information with the passenger.

## 6.2 Movement Confirmation

A card scan must not automatically confirm passenger movement.

Authorized staff must explicitly confirm or reject the movement.

If staff confirm the movement, the system must update the passenger's movement status.

If staff reject the movement, they must enter a reason.

The system must not change movement status after a rejected scan.

## 6.3 Passenger Status

The system must keep voyage participation separate from physical location.

A passenger who returns from a port visit remains an active voyage participant.

Permanent early disembarkation requires the applicable authorized process.

## 6.4 Gangway Audit Records

The system must record these events:

- Card scans
- Confirmed movements
- Rejected movements
- Rejection reasons
- Authorized corrections

Only authorized personnel can access gangway identity and movement records.

---

# 7. PASSENGER PORTAL

## 7.1 Passenger Login

The passenger must log in with these credentials:

- Booking reference
- Individual PIN

At first login, the passenger must change the temporary PIN.

**Passenger login eligibility decision approved on 7 November 2026:**

A passenger can log in only when both conditions are true:

- The passenger's voyage participation is active.
- The voyage status is active.

A passenger with ended voyage participation cannot log in. A passenger cannot log in when the voyage is planned or completed. The login error must not show which condition failed.

## 7.2 Passenger Functions

The passenger portal must show the applicable information.

This information includes:

- Personal itinerary
- Dining reservations
- Activity reservations
- Saved activities
- Announcements
- Notifications
- Reminders
- Dining menus
- Activity information

## 7.3 Minor Passengers

A minor passenger can access the passenger portal.

A minor passenger cannot create or change reservations.

## 7.4 Personal Itinerary

The system must show only the passenger's own confirmed attendance items in the personal itinerary.

The system must provide a separate view for reservations that the passenger manages.

If an item is saved and reserved, the itinerary must show it only one time.

---

# 8. RESERVATION MANAGEMENT

## 8.1 Reservation Window

The reservation window must include:

- The current ship-local day
- The next two days

The window must not extend beyond the voyage end date.

Dining sessions and activity sessions must have separate default reservation times.

These times include:

- Reservation opening time
- Reservation closing time

Authorized staff can set different booking opening and closing times for individual sessions.

The following default times apply to dining and ordinary reservable activities:

| Setting | Dining | Ordinary reservable activities |
|---|---|---|
| Booking opens | 00:00 ship-local time, two calendar days before the session date | Same as dining |
| Booking closes | 30 minutes before scheduled start | 60 minutes before scheduled start |
| No-show grace period | 15 minutes after scheduled start | 10 minutes after scheduled start |
| Normal late-admission cutoff | 30 minutes after scheduled start | 15 minutes after scheduled start |

The booking window, no-show grace period and late-admission cutoff are separate rules.

## 8.2 Group Reservations

An eligible adult can create reservations for eligible passengers in the same booking group.

The system must record each passenger in a reservation separately.

A passenger must not have more than one active reserved place in the same session, including across different reservation records.

The system must keep the identity of the original reservation creator.

The system must also record the current reservation manager.

The reservation creator and the reservation manager can be different persons.

**Reservation eligibility decision approved on 8 November 2026:**

- An adult is a passenger who is 18 years old or older on the voyage start date. A birthday during the voyage does not change adult status.
- A passenger is eligible for a reservation when the passenger's voyage participation is active and the voyage status is active.
- The physical location of the passenger has no effect. An ashore passenger with active participation can reserve and can be an attendee.
- The reservation creator does not have to be an attendee. A reservation can contain only minor attendees.

**Dining reservation limits approved on 8 November 2026:**

These limits apply to each attendee separately. They do not apply to a manager who is not an attendee.

1. An attendee must not have two active reserved places in dining sessions with overlapping times. This rule applies across all restaurants. A session that starts at the end time of another session does not overlap it.
2. An attendee can have only one active reserved place at a complimentary restaurant for each meal period on each ship-local date.
3. A second reservation at a complimentary restaurant for the same meal period requires payment. Phase 1 rejects this reservation until the Payment module supports it. The charge and its rules are decided with the payment features.
4. A reservation at a paid restaurant does not count toward the limit in item 2. Item 1 still applies to it.
5. A complimentary walk-in admission counts toward the limit in item 2. A paid walk-in admission does not count. The walk-in feature applies this rule.

If one attendee in a reservation request fails a rule, the system must reject the complete request. The response must identify the failure for each affected attendee.

## 8.3 Reservation Changes

An eligible reservation manager can do these actions before the applicable cutoff:

- Add eligible attendees
- Remove attendees
- Cancel the reservation

An adult attendee can remove themselves from a reservation.

A minor cannot manage a reservation.

**Reservation change cutoff decision approved on 8 November 2026:**

| Action | Cutoff for complimentary dining |
|---|---|
| Add attendees | The effective booking closing time of the session |
| Remove attendees | The scheduled session start |
| Remove yourself as an adult attendee | The scheduled session start |
| Cancel the reservation | The scheduled session start |
| Transfer management | The scheduled session start |

- After the scheduled start, these actions are not available. Attendance and no-show rules (Section 8.5) then apply.
- A change to the booking closing time does not change the cutoff for removal, cancellation, or transfer.
- When the last active attendee leaves a reservation, the reservation status becomes cancelled. The system keeps the reservation history.
- The cancellation cutoff for paid dining is decided with the payment features. For paid dining, the cutoff controls the charge and refund result. It does not prevent the cancellation.

## 8.4 Reservation Manager Transfer

The reservation manager can transfer management to another eligible adult attendee.

If the manager permanently disembarks, the system must select an eligible replacement.

The same rule applies when the manager withdraws as an attendee.

The replacement must be an eligible adult who remains in the reservation.

The system must select the original reservation creator if that person remains an eligible adult attendee. Otherwise, it must select the earliest-added eligible adult attendee.

If no eligible adult attendee remains, the system must cancel the reservation (see the decision below).

When the system selects a replacement, the system must keep the other attendees in the reservation.

**No-eligible-adult decision approved on 10 November 2026:**

- This decision replaces the staff-managed state. The system does not set a reservation to staff-managed.
- The rule applies when the system must select a replacement manager. This occurs when the manager withdraws as an attendee or permanently disembarks.
- If no eligible adult attendee remains, the system cancels the reservation. The remaining attendees lose their places. The system keeps the reservation history.
- Before a manager withdraws, the portal must show the attendees who will lose their places.
- A manager who is not an attendee and stays eligible keeps the reservation active. This also applies when the reservation has only minor attendees.
- The withdrawal cutoff is the scheduled session start (Section 8.3).

**Manager transfer decision approved on 8 November 2026:** A transfer takes effect immediately. The new manager does not have to accept it. The cutoff is the scheduled session start (Section 8.3).

## 8.5 No-Shows

The system must record attendance for each reserved passenger.

After the applicable grace period, authorized staff can manually release unused individual places.

A time cutoff must not automatically cancel a reservation, change its status, or release capacity.

Late admission requires available capacity.

Late admission must also satisfy the applicable admission cutoff.

The system must audit authorized staff exceptions.

**No-show and late-admission decision approved on 12 and 13 November 2026:**

- Staff release the place of one attendee at a time, with a confirmation and no reason. The other attendees keep their places. No message is sent.
- After a release, the reservation shows "Place released" with the time on the line of that person, to the person and to the manager.
- A late attendee whose place is still held enters without a free seat. A released attendee needs a free seat.
- After the late-admission cutoff, only an authorized exception admits a reserved attendee. The reason is optional. The exception always creates an audit record. A released place needs a free seat. A held place does not.

---

# 9. DINING MANAGEMENT

## 9.1 Restaurant Sessions

Restaurants are permanent ship resources.

Each voyage can have different dining sessions.

Dining sessions must have fixed times and defined capacities.

Dining sessions in the same restaurant must not overlap.

The system will not assign individual restaurant tables.

**Restaurant and meal-period decision approved on 8 November 2026:**

- Each restaurant is complimentary or paid. Its sessions use this setting. Phase 1 dining reservations use complimentary restaurants until the Payment module supports paid dining.
- Each dining session has one meal period: breakfast, lunch, or dinner. The meal period is a label that staff select. The system does not limit it to a time of day.
- A restaurant can offer sessions for one, two, or all three meal periods.
- A restaurant can have more than one session for the same meal period on the same date.

**Session repeat and copy decision approved on 10 November 2026:**

- Authorized staff can add one new session on more than one date of the same voyage in one step.
- Authorized staff can copy the sessions of one date to other dates of the same voyage in one step.
- Each added session is a separate dining session. It has its own capacity, history, and audit record. Staff change or delete it as one session.
- The system does not keep a session template. A later change to one session does not change other sessions.
- The system does not add a session that breaks a session rule, for example an overlap. It adds the other sessions and shows each date or session that it did not add, with the reason.
- Staff see the result for each date or session before the system adds the sessions.

## 9.2 Dining Access Types

Restaurants can support:

- Reservations
- Permitted walk-ins
- Walk-in-only service

Reservations and admitted walk-ins must use the same applicable session capacity.

**Access type decision approved on 8 November 2026:** Each restaurant has a default access type. Each session can have a different access type that replaces the default.

## 9.3 Dining Attendance

Restaurant staff must use cruise-card scans to record passenger entry.

Dining attendance requires entry scans only.

The system will not require exit scans.

For this reason, the system cannot calculate exact live restaurant occupancy from scan records.

The dashboard must not show entry-scan totals as exact live occupancy.

**Dining entry decision approved on 12, 13, and 14 November 2026:**

- The attendance scan permission covers entry, walk-ins, place release, normal late admission, and admission after the cutoff.
- Scanning opens 10 minutes before the session start and closes at the session end.
- A card that the system does not find on the voyage of the session gives one result: "Card not recognised". Phase 1 has no admission by name.
- Walk-ins always need a staff action. Walk-ins are allowed until the session end while seats are free. The late-admission cutoff applies to reserved attendees only.
- A walk-in is refused when the passenger has another active reserved place for the same meal period and date at a complimentary restaurant.
- A reserved attendee who enters after the grace period shows the minutes late. This tag changes no rule.

## 9.4 Capacity and Late Admission

The system must manage capacity for each dining session.

No-show place release must follow Section 8.5.

Late admission requires available capacity.

Late admission must satisfy the applicable cutoff.

## 9.5 Restaurant Menus

The system must support these menu types:

- Permanent restaurant menu
- Daily breakfast menu
- Daily lunch menu
- Daily dinner menu
- Session-specific menu

A menu can contain structured dish information.

A menu can also contain PDF or image files.

Published daily menus must use the current-day-plus-two-days window.

**Menu library, menu plan, and rotation decision approved on 12 and 14 November 2026:**

- One rule applies to every restaurant. For a session, passengers see the menu planned for that date and meal period, if one exists, plus the permanent menu. A restaurant that plans no dates serves its permanent menu.
- Staff build menus once in a menu library for each restaurant. The library keeps menus across voyages. Staff select one library menu for each date and meal period in a menu plan. A rotation fills many dates in one step after a review.
- A date with no planned menu shows the permanent menu, with no message. "No menu yet" shows only when the permanent menu has nothing for that meal period.
- A meal keeps its menu as served after its last session on that date ends. A menu change applies to every meal still to come, also to a meal that is in service.
- Staff can remove the menu of a date. Staff can delete a library menu only when no current or future date uses it.
- A session change applies on top of the planned menu, or on top of the permanent menu when no menu is planned. A later library change keeps the session change.
- When staff set another menu for the date, remove its menu, or apply a rotation to it, the session changes of that meal are removed, because they refer to the dishes of the earlier menu (decision of 23 November 2026). Staff see a warning before they confirm. A session note and a session that uses a different menu do not change.
- The interface calls an addendum a "menu note". Menu changes publish at once, with no draft state. A replacement menu file that passes the checks waits until staff publish changes (decision of 23 November 2026). Dishes have a name and an optional description.
- Menu files are PDF, PNG, or JPEG, up to 5 MB. A PDF has up to 10 pages. An image has up to 6000 px on its long side (raised from 4000 px on 15 November 2026, so that a common phone photo fits). The system checks the type from the content and scans each file for malware.
- Significant menu changes (Section 9.7) come with the notification features. The system keeps a record of each menu change.

## 9.6 Session Menu Changes

A dining session must use its daily menu unless an applicable override exists.

Authorized staff can replace the complete menu for a session.

Staff can also change selected dishes.

For PDF or image menus, staff can upload a replacement file.

Staff can also add a clearly visible menu addendum.

## 9.7 Significant Menu Changes

Authorized staff can identify a menu change as significant.

The system must notify only the affected dining reservation attendees.

Routine menu changes must not automatically send notifications.

Authorized staff can make audited cancellation exceptions after the normal cancellation cutoff.

Staff can apply these exceptions to selected attendees.

**Note, 8 November 2026:** Complimentary dining has no cancellation cutoff before the scheduled start (Section 8.3). These exceptions therefore apply to paid dining. The payment features define their effect on charges and refunds.

---

# 10. ACTIVITY MANAGEMENT

## 10.1 Activity Types

The system must support three activity types.

### Open-Access Activities

Open-access activities do not accept reservations.

They do not require attendance scans.

Passengers can save these activities.

The system can send reminders for saved activities.

### Reservable Activities

These activities support reservations.

They must use entry attendance scans.

They can also use exit scans.

Exit scans are disabled by default for ordinary reservable activities. Authorized staff can enable exit scans for an individual session.

### Supervised Children's Activities

These activities require reservations.

They require entry and exit scans.

They also require the supervisor controls in Section 11.

## 10.2 Venue Scheduling

An activity venue must not have overlapping scheduled sessions.

This rule also applies to open-access activities.

Two sessions can occur directly after one another.

The system will not require a preparation interval between sessions.

A cancelled session must not block venue scheduling.

## 10.3 Activity Transfers

Staff must have the applicable session-management permission at the source venue.

Staff must also have this permission at the destination venue.

The destination must meet all applicable requirements.

These requirements include:

- Schedule availability
- Venue capacity
- Reservation capacity
- Physical attendance
- Supervisor requirements

The system must reject a transfer that exceeds destination capacity.

The system must not automatically cancel reservations to permit a transfer.

## 10.4 Activity Overruns

Staff must record actual session times.

An activity overrun must not automatically change the next session.

Authorized staff must make the necessary schedule changes.

The system must notify affected passengers when the applicable schedule changes.

## 10.5 Activity Rescheduling

When staff reschedule a session, the system must keep valid existing reservations.

The system must update the applicable reservation cutoffs.

The system must also update applicable reminders.

The system must notify affected attendees.

## 10.6 Activity Cancellation

When staff cancel a session, the system must cancel its reservations.

The system must notify the affected attendees.

If staff restore a cancelled session, the system must not restore its old reservations automatically.

Affected passengers must make new reservations when applicable.

The system must notify previously affected passengers about the restored session.

---

# 11. SUPERVISED CHILDREN'S ACTIVITIES

## 11.1 Child Eligibility

Supervised children's activities require reservations.

An activity can have minimum and maximum participant ages.

Each reservation group must have the required eligible adult supervisors.

An activity can have a maximum number of children per supervisor.

The system must apply this ratio separately to each reservation group.

The system must maintain the required ratio throughout the activity.

## 11.2 Capacity

Supervisors do not use child participant reservation places.

Supervisors count toward the venue's physical occupancy.

The system must apply the applicable physical capacity limit.

## 11.3 Child Entry

A child cannot enter before the required registered supervisors are present.

Staff must scan the cruise cards of the children and supervisors.

The system must record their entry separately.

One supervisor cannot serve two reservation groups at the same time when their sessions overlap.

## 11.4 Supervisor Replacement

Staff must verify each supervisor replacement.

The replacement must be an eligible active adult from the same booking group.

The replacement must complete the required cruise-card verification.

Staff can make a necessary supervisor replacement after the reservation cutoff.

Staff can also make a necessary replacement after the activity's actual end.

These exceptions support safe child collection.

## 11.5 Child Collection

Only the currently registered supervisor can collect a child.

Authorized staff must verify the supervisor.

Staff must scan the required cruise cards.

If another adult will collect the child, staff must first complete an authorized handover.

A child cannot independently leave a supervised activity.

A minor can independently leave an activity that does not require supervision.

## 11.6 Actual Activity End

Authorized venue staff must explicitly confirm the actual activity end.

After this confirmation, the system must stop new participant admissions.

The system must continue to permit necessary exit scans.

Staff can continue the required child collection process.

Staff can complete necessary supervisor handovers.

## 11.7 Final Attendance Closure

Authorized venue staff must confirm that all children have checked out.

Staff must also confirm that all supervisors have checked out.

Staff must confirm that the venue is physically clear.

The system must not automatically complete final attendance closure.

After final closure, the system must stop ordinary attendance scans.

Authorized historical corrections remain subject to Section 12.

---

# 12. ACTUAL SESSION TIMES AND HISTORICAL ATTENDANCE

## 12.1 Session Times

The system must keep scheduled and actual activity times separately.

The system must record:

- Scheduled start time
- Scheduled end time
- Actual start time
- Actual end time

Authorized venue staff must explicitly confirm actual start and end.

The system must use server timestamps for these confirmations.

## 12.2 Time Corrections

Authorized venue staff can correct actual start and end times.

Staff can correct times that another authorized staff member originally recorded.

Each correction requires a reason.

The system must preserve the original and corrected values.

The system must keep an immutable correction audit history.

Time corrections must not automatically change:

- Published schedules
- Reservation opening times
- Reservation closing times
- Passenger reminders

## 12.3 Attendance Corrections

Authorized venue staff can correct attendance records while the voyage remains active.

They must have the applicable venue permission.

A correction does not reopen ordinary attendance scans.

The system must keep the correction reason and previous values.

## 12.4 Safety Discrepancies

A historical correction can disagree with the original final safety clearance.

The system must record a visible discrepancy flag in the audit history.

The system must not automatically notify ship administrators or venue managers about this discrepancy.

## 12.5 Completed Voyages

When a voyage has the status `COMPLETED`, only authorized ship administrators can correct historical activity attendance.

Venue staff cannot make these corrections.

Ship administrators have no fixed post-voyage correction deadline.

The relevant records must still exist.

The administrator must also have the applicable restricted-record permissions when the retention period has expired.

All corrections require reasons and immutable audit history.

---
# 13. NOTIFICATIONS AND ANNOUNCEMENTS

## 13.1 Announcements

The system must support announcements for:

- All passengers in a voyage
- Selected passenger groups
- Selected bookings
- Selected cabins
- Attendees of selected sessions

## 13.2 Important Announcements

Important announcements can appear as banners on the passenger homepage.

Each passenger can dismiss a banner.

The system must record dismissal separately for each passenger.

## 13.3 Announcement History

Expired announcements must remain in recipient history while the system retains the applicable records.

Withdrawn announcements must remain available for authorized audit review.

The passenger portal must not continue to show withdrawn announcements as active announcements.

## 13.4 Reminders

Passengers can receive reminders for saved or reserved itinerary items.

The default reminder time is 30 minutes before the applicable item.

Passengers can change the reminder time for individual items.

## 13.5 Operational Notifications

The system must send the applicable notifications for:

- Session cancellation
- Session rescheduling
- Significant dining menu changes
- Pre-check-in correction requests
- Applicable activity and reservation changes

**Dining reservation notification decision approved on 8 November 2026:**

- The system must notify each affected attendee when a reservation manager removes that attendee or cancels the reservation.
- The system does not send a notification for a change that a passenger makes for only themselves. Examples: an attendee removes themselves, or a manager who is not an attendee cancels a reservation.
- The system does not send a notification for a manager transfer. The new manager sees the reservation in the managed-reservations view.
- Approved on 10 November 2026: the system must notify each remaining attendee when the system cancels a reservation because no eligible adult attendee remains (Section 8.4).
- A time change or a cancellation of a dining session with active reserved places requires a notification. Staff cannot make these changes until the notification function is available.

Phase 1 can release the reservation changes before the notification function. The notification function must then add the notifications in this list.

---

# 14. PAYMENT RECORDS

## 14.1 Payment Scope

The system must support complimentary and paid dining or activity reservations.

The system must show the applicable prices.

The system must initially support MYR and SGD. Each voyage must use one configured currency for prices, charges, external payment records and refunds. The system must not automatically convert currencies.

Each final attendee charge must be rounded to two decimal places with HALF_UP rounding before calculating reservation totals.

## 14.2 Manual Payment Records

Authorized staff can record payments that occur outside the portal.

The system must support these payment data items:

- Amount due
- Payment status
- Payment method
- Payment reference
- External payment record
- External refund record

The system must keep an audit history of applicable payment record changes.

Each charge must belong to an individual reservation attendee. The system must save its agreed amount and currency when the charge is created. Reservation totals must equal the sum of applicable attendee charges.

The system must support allocating one external payment across several attendees, partial allocations, recorded external refunds, and authorized adjustments. The system must preserve the applicable change history.

A paid reservation can be confirmed while unpaid and still reserve capacity. An unpaid balance must not automatically cancel the reservation or release capacity.

Dining admission must not require prior settlement. Staff must record the external dining payment after the meal. For paid activities, each attendee's required charge must be fully settled before that attendee is admitted.

Payment status and reservation status must be separate.

## 14.3 Excluded Payment Functions

The system must not process actual payments.

The system will not include:

- Payment gateway integration
- Internal onboard billing accounts
- Passenger folio balances
- Direct payment settlement

---

# 15. STAFF ACCOUNTS AND AUTHENTICATION

## 15.1 Staff ID

Each staff account must have a unique Staff ID.

The system must generate the Staff ID automatically.

The Staff ID must not change.

The system must not assign an old Staff ID to another person.

## 15.2 Staff Identity Data

The system must keep these data items:

- Full name
- Date of birth
- Identity-document type
- Issuing country
- Document number
- Applicable document expiration date

The system must support passports, national identity documents, and other approved document types.

Each staff account must have one current identity document.

The system must keep previous document versions in protected history.

**Phase 1 document decision approved on 4 November 2026:**

Manual staff account management initially accepts passports and national identity documents.
Other document types require approval before use.
Passports require an expiration date. National identity documents that do not expire can omit this date.
Show a warning during account creation when a passport expires within three months or is already expired.
Use the current ship-local date and add three calendar months. If necessary, adjust to the target month's last day.
Show the warning when expiration is on or before that date.
The warning must not prevent account creation. Document expiration must not block activation or automatically disable staff access.
This creation-time warning is part of F-06. Scheduled expiration warnings and acknowledgments remain outside F-06.

## 15.3 Staff Account Status

The system must support these statuses:

- `PENDING_ACTIVATION`
- `ACTIVE`
- `DISABLED`
- `ARCHIVED`

A disabled account must not have access.

When staff disable an account, the system must invalidate all its active sessions.

**Disable safeguards approved on 4 November 2026:**

Administrators must not disable their own accounts.
Administrators must not reset their own passwords (approved on 6 November 2026).
The system must prevent disabling the last active administrator with staff-account management permission.
These safeguards must remain effective during concurrent requests.

Account reactivation requires an administrator review of assignments and permissions.

Reactivation also requires explicit administrator confirmation and new authentication.

**F-06 reactivation review approved on 4 November 2026:**

Before reactivation, show the account's current administrative permissions.
Until F-08 introduces venue assignments, show “No venue assignments configured.”
Require explicit administrator confirmation of the access review. Preserve existing permissions.
The reactivated staff member must sign in again.
When F-08 introduces venue assignments, include them in the same review.

## 15.4 Archived Staff

Archived staff must keep their original Staff IDs.

The system must preserve historical attribution.

Archived staff must not appear in ordinary active staff lists.

When a former employee returns, authorized staff must verify the person's identity.

The administrator must restore the original account after the required checks and approval.

The system must not create a second account for the same confirmed employee.

## 15.5 Staff Account Creation

Administrators can create staff accounts manually.

**Manual activation decision approved on 4 November 2026:**

An administrator creates a manual account with a temporary password and status `PENDING_ACTIVATION`.
The temporary password expires 24 hours after issue.
Before activation, staff can sign in only to change their password or sign out.
Setting a permanent password activates the account.
If the temporary password expires, an administrator must issue another temporary password.

Administrators can also import staff accounts from CSV files.

CSV import must create new accounts only.

It must not automatically update existing staff accounts.

The import process must support:

- Data validation
- Duplicate identification
- Import preview
- Explicit approval
- Partial success for valid rows
- Error reports
- Audit records

## 15.6 Duplicate Detection

The system must identify possible duplicate staff accounts.

The system must use relevant identity information.

This information includes:

- Normalized names
- Date of birth
- Identity-document type
- Issuing country
- Document number

The system must support exact and approximate duplicate checks.

If a match is a former employee, the administrator must use the account restoration process.

If the person is different, an authorized administrator can approve a new account.

That approval requires verified identity and a recorded justification.

**Phase 1 duplicate-handling decision approved on 4 November 2026:**

Block account creation when document type, issuing country, and normalized document number match an existing current or previous identity document.
Include archived accounts in this check.
A matching normalized full name and date of birth produces a possible-duplicate warning, but does not itself block creation.
The identity-verification and recorded-justification requirements above still apply when an administrator approves creation for a different person.
Approximate matching, duplicate overrides, and former-employee restoration remain outside F-06.

**Duplicate comparison rules approved on 4 November 2026:**

Preserve entered identity details for display. Use standardized copies for duplicate comparisons.
For full names, ignore letter case and surrounding spaces. Treat repeated spaces as one. Preserve accents and punctuation.
Require exact dates of birth and document types. Compare issuing countries using codes selected from a fixed list.
For document numbers, ignore letter case, spaces, and hyphens. Preserve other characters and leading zeros.
These rules do not apply to passwords.

## 15.7 Staff Passwords

Staff must use passwords for authentication.

The system must use Argon2id to protect stored passwords.

Mandatory two-factor authentication is not required.

**Password creation decision approved on 4 November 2026:**

New temporary and permanent passwords must contain at least 15 Unicode code points and at most 256 UTF-8 bytes.
Permit spaces, Unicode characters, paste, and password managers.
Preserve the entered password exactly, including leading and trailing spaces.
Do not require a mixture of uppercase letters, lowercase letters, numbers, or symbols.
Reject common or compromised passwords using a locally bundled blocklist.
The permanent password must differ from the current temporary password.
Existing permanent passwords remain usable under the approved login rules.

Administrators can issue temporary passwords for account recovery.

**Generated temporary passwords approved on 6 November 2026:**

The system generates every temporary password. Administrators cannot choose one.
The system shows a new temporary password to the administrator one time and does not store it in readable form.

These temporary credentials must expire after 24 hours.

The staff member must change the temporary password at next login.

A password reset must invalidate all existing sessions for that account.

The system must apply login rate limits.

## 15.8 Staff Sessions

One staff account can have multiple active sessions.

Each session must have an independent inactivity timer.

The inactivity limit is 30 minutes.

Only qualifying user actions reset the timer.

Background polling and file downloads must not reset it.

**Exception, 28 November 2026, developer decision:** These requests reset the timer:

- the automatic reload of the staff dining entry page
- staff menu file downloads, and the staff menu editor reads while a file check runs

Other background polling and file downloads do not reset the timer.

**Session scope decision approved on 6 November 2026:**

Independent 30-minute inactivity timers remain required in Phase 1.
Qualifying user actions require approval in the staff-session feature contract before implementation.
Logout, account disabling, and password reset retain their existing session-revocation behavior.

Session viewing and individual revocation are deferred indefinitely, with no assigned implementation phase or date.
These functions do not block Phase 1 deployment or acceptance.
The following requirements apply when the deferred functions are implemented:

- Staff can see and revoke their own sessions.
- Authorized ship administrators can see and revoke other staff sessions.
- An administrator must give a reason when they revoke another staff member's session.
- The system must audit these actions.

## 15.9 Identity-Document Expiration

The system must give document expiration warnings at these times:

- 90 days before expiration
- 30 days before expiration
- 7 days before expiration
- On the expiration date

Document expiration must not automatically disable staff access.

Authorized administrators can acknowledge a warning.

They can also add an optional note.

The acknowledgment must be visible to other authorized administrators.

An acknowledgment must not remove the document expiration condition.

It must not prevent future scheduled warnings.

The system must audit each acknowledgment.

**On-demand attention marks approved on 6 November 2026:**

The staff-account list marks each pending or active account that has an expired temporary password, or a document that has expired or expires within three calendar months of the ship-local date. The mark shows the reason. Authorized administrators see the marks when they open the list.
These marks are not a scheduled warning. It does not send a notification, store an acknowledgment, or block access.
Scheduled warnings and acknowledgments remain outside Phase 1 account management.

---

# 16. ROLE-BASED ACCESS CONTROL

## 16.1 Access Rules

The backend must check the applicable permissions for protected operations.

The system must also check the applicable restaurant or activity venue assignment.

One staff identity must work across the authorized crew interfaces.

## 16.2 Restaurant Roles

Only authorized ship administrators can manage shared restaurant role definitions.

Administrators can:

- Create roles
- Change roles
- Delete unused roles
- Assign roles
- Remove assignments

A staff member can have one role at each restaurant.

The staff member can have different roles at different restaurants.

Assignments must continue across voyages until authorized staff change them.

## 16.3 Restaurant Permissions

Restaurant roles can contain permissions for:

- Reservation access
- Attendance scans
- Menu management
- Session management
- Late cancellation exceptions

The backend must check the applicable role and restaurant before each protected action.

## 16.4 Changes to Shared Roles

Before an administrator changes a shared role, the system must show an impact preview.

The preview must identify affected staff and restaurants.

It must also show added and removed permissions.

The administrator must explicitly confirm the change.

The system must apply the confirmed change immediately.

The system must audit the change.

The system must not delete a role while staff still have that role.

## 16.5 Activity Venue Roles

Activity venues must use the same shared role model.

A staff member can have one role at each activity venue.

Roles can differ between venues.

Assignments must continue across voyages until changed.

Activity permissions include:

- Session management
- Attendance operations
- Actual time confirmation
- Applicable attendance corrections

A session transfer requires the appropriate permission at both venues.

## 16.6 Administrative Permissions

The system must use separate permissions for applicable administrative functions.

These functions include:

- Staff account management
- Role management
- Staff assignment management
- Completed-voyage attendance corrections
- Retention policy management
- Legal hold management
- Retention cleanup approval
- Restricted-record access

An ordinary venue assignment must not automatically give these administrative permissions.

---

# 17. BASIC OPERATIONAL DASHBOARD

## 17.1 Dashboard Purpose

The dashboard must show information about current ship operations.

## 17.2 Dashboard Data

The dashboard must show applicable available data.

This data includes:

- Current voyage passenger totals
- Number of passengers onboard
- Number of passengers ashore
- Current-day reservations
- Dining session status
- Activity session status
- Reservation capacity use
- Recorded attendance totals

## 17.3 Data Accuracy

The dashboard must use the available operational records.

It must not identify dining entry counts as exact live restaurant occupancy.

Dining does not use exit scans.

## 17.4 Excluded Reports

The system will not include:

- Dedicated historical analytics
- Voyage comparison reports
- Historical trend charts
- Custom report builders
- Scheduled analytical reports

---

# 18. DATA RETENTION AND LEGAL HOLDS

## 18.1 Retention Policies

Authorized administrators must be able to set retention periods by data category.

The categories include:

- Passenger identity records
- Staff identity records
- Attendance records
- Reservation records
- Notification records
- Gangway and security records
- Audit records

Different categories can have different retention periods.

## 18.2 Expired Records

When a record reaches its retention limit, the system must stop ordinary access.

The record must remain in protected storage until authorized cleanup occurs.

Mandatory legal disposal requirements take priority where applicable.

## 18.3 Legal Holds

Authorized administrators can create legal holds for applicable records.

An active legal hold must prevent deletion of the records that it covers.

A legal hold must not automatically give a person permission to view records.

Authorized administrators must formally release applicable legal holds.

A record cannot be deleted while an applicable legal hold remains active.

## 18.4 Retention Cleanup

The system must identify expired records.

It must prepare a cleanup impact preview.

The preview must identify eligible records and applicable exclusions.

An authorized ship administrator must review the preview.

The administrator must explicitly approve cleanup.

Before deletion, the system must do another check of record eligibility.

The system must also check applicable legal holds.

## 18.5 Disposal Method

The system must permanently delete eligible expired records after the required approval.

The system will not provide an anonymization option.

The system must audit cleanup approvals and deletion results.

Audit records must not keep copies of the deleted data.

Remaining audit data must follow its own retention rules.

## 18.6 Backup Deletion

When retention cleanup deletes a record, the system must also delete backups that contain that record.

This requirement includes affected database and file-storage backups.

The system must remove affected backup copies immediately.

The cleanup preview must show the effect on disaster recovery.

Backup deletion can make a backup chain unusable.

The system must not report complete deletion before it confirms removal of applicable copies.

---

# 19. RESTRICTED HISTORICAL RECORDS

## 19.1 Restricted Access

Expired records must not remain available through ordinary passenger or staff functions.

Only specially authorized administrators can access these records.

## 19.2 Category Permissions

The system must use category-specific restricted-record permissions.

For example, permission to view expired attendance records does not permit access to expired identity documents.

Viewing permission must also permit downloads from the same authorized category.

The system will not use separate download permissions.

## 19.3 Access Audit

Every restricted-record access attempt must create an audit event.

The audit event must identify:

- Administrator Staff ID
- Authenticated session
- Record reference
- Data category
- Access time
- Access operation
- Authorization result

An access reason is not mandatory.

Legal holds must not automatically give access permission.

## 19.4 Bulk Record Exports

Authorized administrators can select multiple restricted records for export.

Before export, the system must show an impact preview.

The preview must identify the applicable categories and records.

The administrator must explicitly confirm the export.

The system must verify permissions again before it creates the export.

The system must audit the export operation.

## 19.5 Export File Format

The system must create one ZIP archive for each bulk export.

The ZIP archive must not use archive-level encryption.

The ZIP archive must contain category-specific files.

Structured data can use CSV files.

Document records must keep their applicable original file formats.

The archive must include `manifest.json`.

The manifest must describe the exported records and files.

It must contain applicable export identifiers and integrity information.

## 19.6 Export Owner

Only the administrator who creates and confirms an export can download that ZIP.

The system must identify the export owner by immutable Staff ID.

Another administrator cannot download the archive, even with the same category permissions.

Another administrator must create a separate export.

## 19.7 Export Lifetime

An export ZIP must remain available for 15 minutes after successful generation.

The system must not start this timer before generation is complete.

The export owner can download the ZIP more than one time during this period.

Each download must have a separate audit event.

A download must not extend the 15-minute period.

After expiration, the system must reject new download requests.

The system must also reject new resume requests.

The system must delete the temporary archive after expiration.

## 19.8 Downloads at Expiration

A download can start before the ZIP expires.

If that download continues after expiration, the system must let the authorized transfer finish.

The system must not permit a new download after expiration.

If a transfer is still active, the system must delay physical deletion until the transfer ends.

## 19.9 Security-Related Download Termination

The system must stop an active download if one of these events occurs:

- The administrator account becomes disabled.
- A required category permission is removed.
- The associated session is explicitly revoked.
- The associated session expires from inactivity.

The system must stop the affected transfer promptly.

A change to an unrelated category permission must not stop the transfer.

Revocation of another valid session must not stop this transfer.

The system must audit each interrupted transfer.

## 19.10 Export Generation

The system must link each export job to its creator and initiating session.

The system must cancel an export job if the initiating session expires.

The same rule applies if the initiating session is explicitly revoked.

The system must cancel the export if the creator's account becomes disabled.

It must also cancel the export if a required category permission is removed.

The system must not continue with a smaller set of categories after such a permission change.

The system must remove partial export files after cancellation.

The system must record the cancellation in the audit history.

Before an archive becomes available, the system must verify authorization again.

## 19.11 Temporary Protection During Generation

During ZIP generation, the system must temporarily protect the selected records from ordinary retention cleanup.

The system must end this protection when generation completes.

It must also end the protection if generation fails or is cancelled.

This protection must not continue indefinitely.

This protection is not a legal hold.

It must not override mandatory legal disposal.

## 19.12 Mandatory Disposal During Generation

If mandatory legal disposal affects any selected record, the system must cancel the complete export.

The system must give priority to the mandatory disposal.

The system must remove partial export files.

The system must release temporary record protection.

The administrator must create a new export for any remaining eligible records.

## 19.13 Disposal After ZIP Generation

If mandatory legal disposal affects a record inside a generated ZIP, the system must invalidate the complete ZIP immediately.

The system must block new downloads.

It must also stop active downloads.

The system must delete the temporary ZIP.

The same invalidation rule applies when ordinary approved cleanup deletes an included record.

A completed ZIP must not delay approved ordinary retention cleanup.

## 19.14 Export Invalidation Audit

The system must record these items:

- Export ID
- Affected record references
- Invalidation reason
- Event time
- Download interruption results

The system cannot remove data that a user has already downloaded to an external device.

## 19.15 Manual Revocation

The system will not provide a general manual ZIP revocation function.

Normal expiration, access changes, and retention disposal must use their established rules.

---

# 20. OUTAGES AND RECOVERY

## 20.1 External Internet Failure

The ship-local system must continue to operate when external internet service is unavailable.

Core onboard functions must use the local network.

## 20.2 Local Server or Network Failure

If the local server fails, crew must use the manual fallback procedures.

If the ship-local network fails, crew must also use these procedures.

Electronic operations must stop safely when the necessary services are unavailable.

## 20.3 Manual Safety Procedures

Authorized crew must manually verify passenger identities when necessary.

Crew must record applicable passenger movements.

Staff must continue to apply the required child-supervision procedures.

Manual procedures must not remove safety or identity verification requirements.

## 20.4 Recovery

After the system returns to service, authorized staff must enter the manual records.

Staff must reconcile these records with existing system data.

Reconciliation must include:

- Event time
- Responsible staff member
- Required explanation
- Conflict review
- Audit history

## 20.5 Excluded Offline Functions

The system will not give devices independent offline scan authorization.

The system will not implement automatic synchronization of locally queued scan events.

---

# 21. SECURITY AND AUDIT REQUIREMENTS

## 21.1 Access Control

The backend must enforce staff account permissions.

It must enforce the applicable venue or restaurant scope.

It must enforce active session requirements.

The frontend alone must not control authorization.

## 21.2 Sensitive Data

The system must protect passenger and staff identity documents.

It must prevent unauthorized access to sensitive data.

It must also prevent unauthorized downloads.

Expired records must use the restricted access rules.

## 21.3 Audit Events

The system must record applicable sensitive operations.

These operations include:

- Identity verification
- Gangway movement decisions
- Attendance corrections
- Staff account changes
- Role changes
- Administrative approvals
- Restricted-record access
- Restricted-record exports
- Data deletion
- Legal hold actions

## 21.4 Correction History

When the requirements specify immutable correction history, the system must keep the original values.

It must also keep the corrected values.

The system must record the responsible person and the correction time.

---

# 22. IMPLEMENTATION ROADMAP

The project must use three implementation phases.

Each phase must result in a working application.

The team must implement passenger services before the terminal check-in and gangway workflows.

This changes the implementation order. It does not remove the confirmed product requirements.

## 22.1 Phase 1: Passenger Services (MVP)

Phase 1 is the minimum viable product (MVP).

The team must first implement the system functions necessary for passenger services.

These functions include:

- Basic ship and voyage data
- Passenger and booking-group data
- Passenger authentication
- Staff accounts and authentication
- Essential role-based access control
- Restaurant and activity venue assignments
- Essential audit records

Independent staff inactivity timers remain required.
Staff session viewing and individual revocation are excluded from Phase 1 under Section 15.8.

The team must then implement dining services first.

Dining functions include:

- Restaurant and dining session management
- Dining menus
- Dining reservations and cancellations
- Session capacity and reservation eligibility checks
- Dining attendance

The team must then implement ordinary activity services.

Activity functions include:

- Activity sessions and venue scheduling
- Open-access activities
- Ordinary activity reservations
- Activity attendance
- Group reservation management

Phase 1 must also include:

- Passenger itinerary
- Reminders
- Notifications and announcements
- Manual payment records
- Basic operational dashboard

Phase 1 is a portfolio demonstration that uses fictional passenger and voyage data only.

These test records can represent passengers who have already completed boarding. The system can use simulated cruise-card scans and test credentials for Phase 1 workflows.

This test arrangement must not remove the required passenger eligibility and onboard-status checks.

Real passenger pre-check-in, cruise-card issue, and gangway confirmation come in Phase 2.

**Phase 1 result:** A working passenger-services portal. Passengers can use dining and ordinary activity services. Authorized staff can manage the applicable services.

## 22.2 Phase 2: Pre-Check-In, Terminal, and Gangway

Phase 2 must implement the passenger check-in and boarding workflows.

These functions include:

- Booking group verification
- Online pre-check-in
- Passenger identity-document submission and OCR review
- Staff review and correction requests
- Terminal identity verification
- Cruise-card issue
- Passenger temporary PIN issue and first-login change
- Gangway entry and exit
- Passenger movement and voyage participation status
- Permanent early disembarkation
- Final disembarkation
- Secure synchronization of online pre-check-in data to the ship-local system
- Applicable staff identity and account management functions
- Manual fallback and authorized reconciliation for outages

The team must connect these workflows to the existing passenger-services functions.

After staff confirm first boarding, the system must use the confirmed passenger state for reservation eligibility.

**Phase 2 result:** A connected passenger journey. The system supports pre-check-in, terminal processing, boarding, and onboard passenger services.

## 22.3 Phase 3: Advanced Operations and Data Protection

Phase 3 must include:

- Supervised children's activities
- Supervisor requirements
- Supervisor handovers
- Child collection controls
- Advanced attendance correction rules
- Safety clearance procedures
- Remaining advanced operational rules
- Configurable retention policies
- Legal holds
- Administrator-approved permanent record deletion
- Deletion of affected backups
- Restricted-record access
- Restricted-record bulk exports
- Export expiration and invalidation
- Export and retention cleanup coordination

Supervised children's activities must not become operational before all required safety controls are complete.

**Phase 3 result:** A system with all confirmed operational and data-protection functions.

## 22.4 Security in All Phases

Each phase must include the security controls necessary for its functions.

The project must not delay essential authentication, authorization, audit records, or data protection until Phase 3.

## 22.5 Phase 1 Implementation Order

The team will implement Phase 1 in this order:

1. Minimum foundation and fictional test records
2. Dining reservation workflow
3. Remaining dining functions
4. Ordinary activity services
5. Notifications, reminders, and manual payment records
6. Basic operational dashboard and phase completion checks

The first end-to-end workflow is a dining reservation.

The team can add functions in small, working increments.

---

# 23. UNSPECIFIED IMPLEMENTATION DETAILS

This document contains the confirmed product requirements.

It does not specify all implementation details.

The technical design stage will specify items such as:

- Database tables
- Database indexes
- REST API endpoints
- API request and response formats
- Frontend framework
- Backend framework
- UI layouts
- Deployment configuration
- Internal event-processing methods
- Unspecified configuration values

The technical design must follow the confirmed product requirements.

This document does not introduce new functional requirements for these unspecified items.

## 23.1 Document Authority and Open Product Decisions

This PRD is the authoritative source for product behavior and business rules. The complementary TDD defines how the system implements them. A technical example must not introduce new product behavior.

The following product decisions remain unresolved:

- Cancellation cutoff for paid dining and its effect on charges and refunds. Decide with the payment features. The complimentary dining cutoffs are approved in Section 8.3.
- Cancellation and attendee-modification cutoffs for ordinary reservable activities. Booking closing times do not define these cutoffs by default.

The adult age threshold and reference date were resolved on 8 November 2026 (Section 8.2).
- Effect of a ship-local timezone change on existing published schedules and reminders.

The team must confirm each decision before completing the dependent feature. An AI coding agent must not assume an unspecified business rule. Approved decisions must be recorded in this PRD; implementation details belong in the TDD or feature contract.

---

# 24. COMPLETION CRITERIA

The completed system must meet all confirmed requirements.

The project must meet these conditions:

1. The system manages one ship and multiple voyages.
2. Passengers can complete the required pre-check-in process.
3. Authorized staff can verify passenger identities.
4. The system records cruise-card and gangway operations correctly.
5. Passenger status and voyage status remain separate.
6. Reservations follow the applicable eligibility and capacity rules.
7. Attendance follows the applicable session and permission rules.
8. Supervised children's activities apply all required safety controls.
9. Staff access follows the assigned roles and permissions.
10. Sensitive actions create the required audit records.
11. Expired records follow the confirmed retention rules.
12. Legal holds prevent unauthorized record disposal.
13. Approved cleanup permanently deletes eligible records and affected backups.
14. Restricted-record exports follow the confirmed access and lifetime rules.
15. Onboard operations work without an external internet connection.
16. The backend uses the selected modular monolith architecture.
17. PostgreSQL is the primary database.
18. The system supports ship-local and cloud deployment.
19. The project delivers working functions in the three approved phases.
