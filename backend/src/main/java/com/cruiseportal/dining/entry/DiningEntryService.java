package com.cruiseportal.dining.entry;

import com.cruiseportal.audit.api.AuditEventDetails;
import com.cruiseportal.audit.api.AuditTrail;
import com.cruiseportal.dining.DiningLocks;
import com.cruiseportal.dining.DiningProblem;
import com.cruiseportal.dining.DiningSavepoint;
import com.cruiseportal.dining.entry.DiningEntryRepository.EntryRow;
import com.cruiseportal.dining.entry.DiningEntryRepository.Place;
import com.cruiseportal.dining.restaurant.RestaurantRepository;
import com.cruiseportal.dining.session.DiningSession;
import com.cruiseportal.dining.session.DiningSessionRepository;
import com.cruiseportal.passenger.api.PassengerAccess;
import com.cruiseportal.passenger.api.PassengerAccess.CardHolder;
import com.cruiseportal.passenger.api.PassengerAccess.Eligibility;
import com.cruiseportal.staffaccess.api.StaffAccess;
import com.cruiseportal.staffaccess.api.StaffAccess.VenueRef;
import com.cruiseportal.staffaccess.api.StaffAccess.VenueType;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Dining entry page, cruise-card scanning, admission confirmation, and no-show place release (D-03 to D-05). */
@Service
class DiningEntryService {
    static final String PERMISSION = "dining.attendance.scan";

    record Person(String givenName, String surname, boolean minor) {}

    record ManagerName(String givenName, String surname) {}

    record PartyMember(String givenName, String surname, boolean minor, String state) {}

    record Party(ManagerName manager, int size, long arrivedCount, List<PartyMember> people) {}

    record SessionHeader(UUID id, UUID restaurantId, String restaurantName, String priceType, String sessionDate,
            String mealPeriod, String localStart, String localEnd, String timezone, String startsAt, String endsAt,
            String admissionType, int seats) {}

    record EntryCounts(int entries, int reservationEntries, int walkInEntries, int expected, int released, int seatsLeft) {}

    record WaitingItem(UUID attendeeId, Person person, Party reservation) {}

    record ArrivedItem(Person person, String recordedAt, String admission, Integer lateMinutes, String reason) {}

    record ReleasedItem(UUID attendeeId, Person person, Party reservation, String releasedAt, String releasedByName) {}

    record EntryPage(SessionHeader session, String serverNow, String scanOpensAt, String graceEndsAt,
            String lateCutoffAt, String state, EntryCounts counts, List<WaitingItem> notArrived,
            List<ArrivedItem> arrived, List<ReleasedItem> released) {}

    record Conflict(String restaurantName, String sessionDate, String localStart, String localEnd, String kind) {}

    sealed interface EntryOutcome permits ScanClosed, ScanNotOpen, CardNotRecognised, CardNotValid, AlreadyRecorded,
            CannotAdmit, CannotAdmitLate, CanAdmitException, CanAdmitLate, CannotAdmitWalkIn, CanAdmitWalkIn, Admitted {}

    record ScanClosed() implements EntryOutcome {}

    record ScanNotOpen(String opensAt) implements EntryOutcome {}

    record CardNotRecognised() implements EntryOutcome {}

    record CardNotValid(Person person) implements EntryOutcome {}

    record AlreadyRecorded(Person person, String recordedAt, String recordedByName) implements EntryOutcome {}

    record CannotAdmit(Person person, Party reservation, String releasedAt, String reason, Conflict conflict)
            implements EntryOutcome {}

    record CannotAdmitLate(Person person, Party reservation, String releasedAt, String reason, Conflict conflict)
            implements EntryOutcome {}

    record CanAdmitException(Person person, Party reservation, String releasedAt, int seatsLeft,
            boolean placeHeld, UUID scanId) implements EntryOutcome {}

    record CanAdmitLate(Person person, Party reservation, String releasedAt, int seatsLeft, UUID scanId)
            implements EntryOutcome {}

    record CannotAdmitWalkIn(Person person, String reason, Conflict conflict) implements EntryOutcome {}

    record CanAdmitWalkIn(Person person, int seatsLeft, boolean mealLimitApplies, UUID scanId)
            implements EntryOutcome {}

    record Admitted(Person person, String admission, Integer lateMinutes, boolean placeWasReleased,
            boolean mealLimitApplies, Party reservation, int seatsLeft, String recordedAt) implements EntryOutcome {}

    record ReleaseResult(String name, String releasedAt) {}

    private record Evaluation(EntryOutcome outcome, String kind, String admission, Place place) {}

    private final DiningEntryRepository entries;
    private final DiningSessionRepository sessions;
    private final RestaurantRepository restaurants;
    private final DiningLocks locks;
    private final DiningSavepoint savepoint;
    private final PassengerAccess passengers;
    private final StaffAccess staff;
    private final AuditTrail audit;
    private final ObjectMapper mapper;

    DiningEntryService(DiningEntryRepository entries, DiningSessionRepository sessions,
            RestaurantRepository restaurants, DiningLocks locks, DiningSavepoint savepoint,
            PassengerAccess passengers, StaffAccess staff, AuditTrail audit, ObjectMapper mapper) {
        this.entries = entries;
        this.sessions = sessions;
        this.restaurants = restaurants;
        this.locks = locks;
        this.savepoint = savepoint;
        this.passengers = passengers;
        this.staff = staff;
        this.audit = audit;
        this.mapper = mapper;
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    EntryPage page(UUID sessionId) {
        // Decision Q8 (ARC-10): entry page reads take no dining_session FOR UPDATE lock; writes lock below.
        var session = requireSession(sessionId, false);
        requirePermission(session);
        return buildPage(session, entries.now());
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    EntryOutcome scan(UUID sessionId, String credential, UUID requestId) {
        return savepoint.run(() -> {
            var initial = requireSession(sessionId, false);
            requirePermission(initial);
            Instant scanTime = entries.now();
            if (!"OPEN".equals(new DiningEntryTimes(initial.startsAt(), initial.endsAt()).state(scanTime))) {
                return evaluate(initial, null, scanTime).outcome();
            }
            var holder = passengers.findByCard(credential, initial.voyageId()).orElse(null);
            if (holder != null) {
                // Guarantee G5: always lock the passenger before locking the dining session.
                locks.lockPassengers(List.of(holder.passengerId()));
            }
            var current = requireSession(sessionId, true);
            Instant time = entries.now();
            if (holder != null) {
                holder = passengers.cardHolder(holder.passengerId(), current.voyageId()).orElse(null);
            }
            var evaluated = evaluate(current, holder, time);
            return finish(current, holder, evaluated, time, null, requestId);
        });
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    EntryOutcome admit(UUID sessionId, UUID scanId, String reason, UUID requestId) {
        return savepoint.run(() -> {
            var initial = requireSession(sessionId, false);
            requirePermission(initial);
            DiningProblem.require(scanId != null, "scanId");
            UUID actorAccountId = staff.currentActor().accountId();
            var decision = entries.findDecision(scanId, initial.id(), actorAccountId).orElseThrow(DiningEntryService::expired);
            DiningProblem.require(reason == null || reason.codePointCount(0, reason.length()) <= 200, "reason");
            DiningProblem.require("EXCEPTION".equals(decision.kind()) || reason == null || reason.isEmpty(), "reason");
            // Guarantee G5: always lock the passenger before locking the dining session.
            locks.lockPassengers(List.of(decision.passengerId()));
            var current = requireSession(initial.id(), true);
            decision = entries.findDecision(scanId, current.id(), actorAccountId).orElse(null);
            Instant time = entries.now();
            if (decision == null || decision.usedAt() != null || !time.isBefore(decision.createdAt().plusSeconds(120))) {
                throw expired();
            }
            var holder = passengers.cardHolder(decision.passengerId(), current.voyageId()).orElse(null);
            var evaluated = evaluate(current, holder, time);
            entries.markDecisionUsed(scanId, time);
            // A decision authorizes only the action that staff reviewed. Return changed decisions without recording entry.
            if (!decision.kind().equals(evaluated.kind())) {
                if (evaluated.admission() != null) {
                    // A newly reserved place needs a fresh scan, rather than a stale walk-in confirmation.
                    throw expired();
                }
                return offer(current, holder, evaluated, time);
            }
            return record(current, holder, evaluated, time, reason, requestId);
        });
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    ReleaseResult release(UUID sessionId, UUID mutationId, UUID attendeeId, UUID requestId) {
        return savepoint.run(() -> {
            var initial = requireSession(sessionId, false);
            requirePermission(initial);
            DiningProblem.require(mutationId != null, "mutationId");
            DiningProblem.require(attendeeId != null, "attendeeId");
            UUID actorAccountId = staff.currentActor().accountId();
            locks.lockEntryReceipt(actorAccountId, mutationId);
            byte[] digest = entries.releaseDigest(mutationId, attendeeId);
            String operation = "PLACE_RELEASE " + initial.id();
            var existing = entries.findReleaseReceipt(actorAccountId, mutationId).orElse(null);
            if (existing != null) {
                if (!operation.equals(existing.operation()) || !MessageDigest.isEqual(digest, existing.digest())) {
                    throw new DiningProblem(409, "REQUEST_ID_REUSED", "Use a new mutation ID for a different request.");
                }
                return mapper.readValue(existing.body(), ReleaseResult.class);
            }
            // Release does not acquire a passenger lock: it only removes an allocation and never adds one.
            var session = requireSession(initial.id(), true);
            Instant time = entries.now();
            if (!time.isBefore(session.endsAt())) {
                throw new DiningProblem(409, "SCAN_CLOSED", "The session has ended.");
            }
            if (time.isBefore(new DiningEntryTimes(session.startsAt(), session.endsAt()).graceEndsAt())) {
                throw new DiningProblem(409, "RELEASE_NOT_OPEN", "Release opens after the grace period.");
            }
            var place = entries.findAttendeePlace(attendeeId, session.id())
                    .orElseThrow(() -> new DiningProblem(404, "ATTENDEE_NOT_FOUND", "The attendee does not exist."));
            if (!"ACTIVE".equals(place.status())
                    || entries.findEntries(session.id()).stream().anyMatch(entry -> attendeeId.equals(entry.attendeeId()))
                    || !entries.findPlaces(session.id()).contains(place)) {
                throw new DiningProblem(409, "ATTENDEE_NOT_RELEASABLE", "This place cannot be released.");
            }
            sessions.activePlaces(session.id());
            entries.releaseAttendee(attendeeId, time, actorAccountId);
            entries.appendReservationHistory(place.reservationId(), "PLACE_RELEASE", actorAccountId);
            appendAudit(session.id(), "DINING_PLACE_RELEASE", null, time, requestId);
            var person = person(place.passengerId());
            var result = new ReleaseResult(person.givenName() + " " + person.surname(), time.toString());
            entries.saveReleaseReceipt(actorAccountId, mutationId, operation, digest, session.restaurantId(),
                    mapper.writeValueAsString(result));
            return result;
        });
    }

    @Scheduled(fixedDelay = 60000)
    void cleanup() {
        entries.deleteExpiredDecisions();
    }

    private EntryOutcome finish(DiningSession session, CardHolder holder, Evaluation evaluation,
            Instant time, String reason, UUID requestId) {
        if (evaluation.admission() != null) {
            return record(session, holder, evaluation, time, reason, requestId);
        }
        return offer(session, holder, evaluation, time);
    }

    private EntryOutcome offer(DiningSession session, CardHolder holder, Evaluation evaluated, Instant time) {
        if (evaluated.kind() == null) {
            return evaluated.outcome();
        }
        UUID scanId = entries.insertDecision(session.id(), holder.passengerId(), evaluated.kind(),
                staff.currentActor().accountId(), time);
        return switch (evaluated.outcome()) {
            case CanAdmitException outcome -> new CanAdmitException(outcome.person(), outcome.reservation(),
                    outcome.releasedAt(), outcome.seatsLeft(), outcome.placeHeld(), scanId);
            case CanAdmitLate outcome -> new CanAdmitLate(outcome.person(), outcome.reservation(),
                    outcome.releasedAt(), outcome.seatsLeft(), scanId);
            case CanAdmitWalkIn outcome -> new CanAdmitWalkIn(outcome.person(), outcome.seatsLeft(),
                    outcome.mealLimitApplies(), scanId);
            default -> evaluated.outcome();
        };
    }

    private Evaluation evaluate(DiningSession session, CardHolder holder, Instant time) {
        var times = new DiningEntryTimes(session.startsAt(), session.endsAt());
        if ("CLOSED".equals(times.state(time))) {
            return terminal(new ScanClosed());
        }
        if ("NOT_OPEN".equals(times.state(time))) {
            return terminal(new ScanNotOpen(times.opensAt().toString()));
        }
        if (holder == null) {
            return terminal(new CardNotRecognised());
        }
        var person = new Person(holder.givenName(), holder.surname(), holder.minor());
        if (!holder.participationActive()) {
            return terminal(new CardNotValid(person));
        }
        var existing = entries.findEntries(session.id()).stream()
                .filter(value -> value.passengerId().equals(holder.passengerId())).findFirst().orElse(null);
        if (existing != null) {
            return terminal(new AlreadyRecorded(person, existing.recordedAt().toString(),
                    staff.displayName(existing.recordedBy())));
        }
        int seats = seatsLeft(session);
        var place = entries.findPlaces(session.id()).stream()
                .filter(value -> value.passengerId().equals(holder.passengerId())).findFirst().orElse(null);
        boolean cutoff = times.exception(time);
        if (place != null) {
            boolean held = "ACTIVE".equals(place.status());
            var reservation = party(place.reservationId());
            if (held && !cutoff) {
                return new Evaluation(null, null, times.late(time) ? "LATE" : "ON_TIME", place);
            }
            String releasedAt = place.releasedAt() == null ? null : place.releasedAt().toString();
            if (!held) {
                String refusal = null;
                Conflict conflict = null;
                if (complimentary(session)) {
                    conflict = findConflict(holder.passengerId(), session, true);
                    if (conflict != null) {
                        refusal = "MEAL_LIMIT";
                    }
                }
                if (refusal == null) {
                    conflict = findConflict(holder.passengerId(), session, false);
                    if (conflict != null) {
                        refusal = "OVERLAP";
                    }
                }
                if (refusal == null && seats == 0) {
                    refusal = "NO_SEATS";
                }
                if (refusal != null) {
                    return terminal(cutoff ? new CannotAdmit(person, reservation, releasedAt, refusal, conflict)
                            : new CannotAdmitLate(person, reservation, releasedAt, refusal, conflict));
                }
            }
            EntryOutcome offerOutcome = cutoff
                    ? new CanAdmitException(person, reservation, releasedAt, seats, held, null)
                    : new CanAdmitLate(person, reservation, releasedAt, seats, null);
            return new Evaluation(offerOutcome, cutoff ? "EXCEPTION" : "LATE_RELEASED", null, place);
        }
        String refusal = null;
        Conflict conflict = null;
        boolean mealLimit = complimentary(session);
        if ("RESERVATION_ONLY".equals(session.settings().admission())) {
            refusal = "RESERVATION_ONLY";
        } else {
            if (mealLimit) {
                conflict = findConflict(holder.passengerId(), session, true);
                if (conflict != null) {
                    refusal = "MEAL_LIMIT";
                }
            }
            if (refusal == null) {
                conflict = findConflict(holder.passengerId(), session, false);
                if (conflict != null) {
                    refusal = "OVERLAP";
                }
            }
            if (refusal == null && seats == 0) {
                refusal = "NO_SEATS";
            }
        }
        if (refusal != null) {
            return terminal(new CannotAdmitWalkIn(person, refusal, conflict));
        }
        return new Evaluation(new CanAdmitWalkIn(person, seats, mealLimit, null), "WALK_IN", null, null);
    }

    private Conflict findConflict(UUID passengerId, DiningSession session, boolean mealLimit) {
        return entries.findConflict(passengerId, session, mealLimit)
                .map(row -> new Conflict(row.restaurantName(), row.sessionDate(), row.localStart(),
                        row.localEnd(), row.kind()))
                .orElse(null);
    }

    private Admitted record(DiningSession session, CardHolder holder, Evaluation evaluated,
            Instant time, String reason, UUID requestId) {
        var place = evaluated.place();
        boolean released = place != null && "RELEASED".equals(place.status());
        String admission = evaluated.admission() != null ? evaluated.admission()
                : "EXCEPTION".equals(evaluated.kind()) ? "EXCEPTION" : place == null ? "WALK_IN" : "LATE";
        boolean mealLimit = place == null && complimentary(session);
        Integer minutes = place == null ? null : new DiningEntryTimes(session.startsAt(), session.endsAt()).lateMinutes(time);
        UUID actorAccountId = staff.currentActor().accountId();
        if (released) {
            entries.restoreAttendee(place.id());
            entries.appendReservationHistory(place.reservationId(), "RELEASED_PLACE_ADMIT", actorAccountId);
        }
        entries.insertEntry(session.id(), holder.passengerId(), place == null ? null : place.id(), admission, minutes,
                released, "EXCEPTION".equals(admission) ? reason : null, mealLimit, actorAccountId, time);
        appendAudit(session.id(), "DINING_ENTRY", admission, time, requestId);
        if ("EXCEPTION".equals(admission)) {
            appendAudit(session.id(), "DINING_ENTRY_EXCEPTION", null, time, requestId);
        }
        return new Admitted(new Person(holder.givenName(), holder.surname(), holder.minor()),
                admission, minutes, released, mealLimit,
                place == null ? null : party(place.reservationId()), seatsLeft(session), time.toString());
    }

    private EntryPage buildPage(DiningSession session, Instant time) {
        var restaurant = restaurants.findById(session.restaurantId(), false).orElseThrow();
        var places = entries.findPlaces(session.id());
        var entryRows = entries.findEntries(session.id());
        var names = new HashMap<UUID, Person>();
        Function<UUID, Person> people = id -> names.computeIfAbsent(id, this::person);
        var parties = new HashMap<UUID, Party>();
        Function<UUID, Party> reservations = id -> parties.computeIfAbsent(id, value -> party(value, people));
        var arrivedIds = entryRows.stream().map(EntryRow::attendeeId).filter(Objects::nonNull).toList();
        var waiting = places.stream()
                .filter(place -> "ACTIVE".equals(place.status()) && !arrivedIds.contains(place.id()))
                .map(place -> new WaitingItem(place.id(), people.apply(place.passengerId()), reservations.apply(place.reservationId())))
                .sorted(Comparator.comparing(DiningEntryService::sortName))
                .toList();
        var arrived = entryRows.stream()
                .map(entry -> new ArrivedItem(people.apply(entry.passengerId()), entry.recordedAt().toString(),
                        entry.admission(), entry.lateMinutes(), entry.reason()))
                .toList();
        var released = places.stream()
                .filter(place -> "RELEASED".equals(place.status()))
                .sorted(Comparator.comparing(Place::releasedAt).reversed())
                .map(place -> new ReleasedItem(place.id(), people.apply(place.passengerId()),
                        reservations.apply(place.reservationId()), place.releasedAt().toString(),
                        staff.displayName(place.releasedBy())))
                .toList();
        var times = new DiningEntryTimes(session.startsAt(), session.endsAt());
        var header = new SessionHeader(session.id(), session.restaurantId(), restaurant.name(), restaurant.priceType(),
                session.settings().date().toString(), session.settings().mealPeriod(),
                session.settings().start().toString(), session.settings().end().toString(), session.timezone(),
                session.startsAt().toString(), session.endsAt().toString(), session.settings().admission(),
                session.settings().seats());
        var counts = new EntryCounts(entryRows.size(), arrivedIds.size(), entryRows.size() - arrivedIds.size(),
                waiting.size(), released.size(), seatsLeft(session));
        return new EntryPage(header, time.toString(), times.opensAt().toString(), times.graceEndsAt().toString(),
                times.cutoffAt().toString(), times.state(time), counts, waiting, arrived, released);
    }

    private static String sortName(WaitingItem row) {
        var manager = row.reservation().manager();
        var person = row.person();
        return manager.givenName() + " " + manager.surname() + " " + person.givenName() + " " + person.surname() + row.attendeeId();
    }

    private Party party(UUID reservationId) {
        return party(reservationId, this::person);
    }

    private Party party(UUID reservationId, Function<UUID, Person> names) {
        UUID managerId = entries.findReservationManager(reservationId);
        var people = entries.findPartyMembers(reservationId).stream().map(member -> {
            var person = names.apply(member.passengerId());
            String state = member.arrived() ? "ARRIVED" : "RELEASED".equals(member.status()) ? "RELEASED" : "NOT_ARRIVED";
            return new PartyMember(person.givenName(), person.surname(), person.minor(), state);
        }).toList();
        var manager = names.apply(managerId);
        long arrivedCount = people.stream().filter(member -> "ARRIVED".equals(member.state())).count();
        return new Party(new ManagerName(manager.givenName(), manager.surname()), people.size(), arrivedCount, people);
    }

    private Person person(UUID passengerId) {
        Eligibility person = passengers.eligibility(List.of(passengerId)).getFirst();
        return new Person(person.givenName(), person.surname(), !person.adult());
    }

    private DiningSession requireSession(UUID sessionId, boolean lock) {
        return sessions.findById(sessionId, lock)
                .orElseThrow(() -> new DiningProblem(404, "SESSION_NOT_FOUND", "The session does not exist."));
    }

    private void requirePermission(DiningSession session) {
        staff.requireVenuePermission(new VenueRef(VenueType.RESTAURANT, session.restaurantId()), PERMISSION);
    }

    private int seatsLeft(DiningSession session) {
        return Math.max(0, session.settings().seats() - sessions.activePlaces(session.id()));
    }

    private boolean complimentary(DiningSession session) {
        return "COMPLIMENTARY".equals(restaurants.findById(session.restaurantId(), false).orElseThrow().priceType());
    }

    private void appendAudit(UUID sessionId, String action, String reason, Instant time, UUID requestId) {
        var actor = staff.currentActor();
        audit.append(new AuditEventDetails(time, actor.accountId(), actor.staffId(), action,
                "DINING_SESSION", sessionId.toString(), "SUCCESS", requestId, reason, null));
    }

    private static Evaluation terminal(EntryOutcome outcome) {
        return new Evaluation(outcome, null, null, null);
    }

    private static DiningProblem expired() {
        return new DiningProblem(409, "SCAN_EXPIRED", "Scan the card again.");
    }
}
