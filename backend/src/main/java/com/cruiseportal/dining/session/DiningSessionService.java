package com.cruiseportal.dining.session;

import com.cruiseportal.audit.api.AuditEventDetails;
import com.cruiseportal.audit.api.AuditTrail;
import com.cruiseportal.dining.DiningJson;
import com.cruiseportal.dining.DiningProblem;
import com.cruiseportal.dining.DiningSavepoint;
import com.cruiseportal.dining.reservation.ReservationQueryService;
import com.cruiseportal.dining.restaurant.RestaurantRepository;
import com.cruiseportal.dining.session.DiningSession.Settings;
import com.cruiseportal.dining.session.DiningSession.View;
import com.cruiseportal.staffaccess.api.StaffAccess;
import com.cruiseportal.staffaccess.api.StaffAccess.VenueRef;
import com.cruiseportal.staffaccess.api.StaffAccess.VenueType;
import com.cruiseportal.staffaccess.api.StaffActor;
import com.cruiseportal.voyage.api.VoyageDirectory;
import com.cruiseportal.voyage.api.VoyageDirectory.Schedule;
import java.security.MessageDigest;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Dining session listing, single and batch scheduling, edits, and deletion (R-01, R-01.1). */
@Service
class DiningSessionService {
    private static final String RESTAURANT_PERMISSION = "dining.restaurants.manage";
    private static final String SESSION_PERMISSION = "dining.sessions.manage";
    private static final String MENU_PERMISSION = "dining.menus.manage";
    private static final String SCAN_PERMISSION = "dining.attendance.scan";
    private static final Set<String> MEAL_PERIODS = Set.of("BREAKFAST", "LUNCH", "DINNER");
    private static final Set<String> ADMISSION_TYPES = Set.of("RESERVATION_ONLY", "RESERVATION_AND_WALK_IN", "WALK_IN_ONLY");
    private static final Set<String> SCHEDULABLE_STATUSES = Set.of("PLANNED", "ACTIVE");

    record SessionInput(String sessionDate, String mealPeriod, String localStart, String localEnd, Integer seats,
            String admissionType, Optional<String> bookingOpensLocal, Optional<String> bookingClosesLocal,
            boolean nonObject, Set<String> invalidTypeFields) {
        static SessionInput of(String sessionDate, String mealPeriod, String localStart, String localEnd,
                Integer seats, String admissionType, Optional<String> bookingOpensLocal,
                Optional<String> bookingClosesLocal) {
            return new SessionInput(sessionDate, mealPeriod, localStart, localEnd, seats, admissionType,
                    bookingOpensLocal, bookingClosesLocal, false, Set.of());
        }

        static SessionInput nonObjectInput() {
            return new SessionInput(null, null, null, null, null, null, null, null, true, Set.of());
        }
    }

    record CreateSession(UUID restaurantId, UUID mutationId, UUID voyageId, SessionInput input, UUID requestId) {}

    record BatchPreview(UUID restaurantId, UUID voyageId, List<SessionInput> items) {}

    record BatchCreate(UUID restaurantId, UUID mutationId, UUID voyageId, List<SessionInput> items, UUID requestId) {}

    record ChangeSession(UUID sessionId, UUID mutationId, Long expectedRevision, SessionInput input, UUID requestId) {}

    record DeleteSession(UUID sessionId, UUID mutationId, Long expectedRevision, Boolean confirmed, UUID requestId) {}

    record SessionMutation(int status, View session) {}

    record Conflict(String mealPeriod, String localStart, String localEnd) {
        static Conflict from(Settings settings) {
            return new Conflict(settings.mealPeriod(), settings.start().toString(), settings.end().toString());
        }
    }

    record BatchItemResult(int index, String outcome, String reason, Conflict conflict, View session) {
        static BatchItemResult skipped(int index, String reason) {
            return new BatchItemResult(index, "SKIPPED", reason, null, null);
        }

        static BatchItemResult overlap(int index, Settings conflict) {
            return new BatchItemResult(index, "SKIPPED", "SESSION_OVERLAP", Conflict.from(conflict), null);
        }
    }

    record BatchReceiptBody(List<BatchItemResult> items) {}

    private record Candidate(Settings settings, Instant start, Instant end) {
        boolean overlaps(Candidate other) {
            return start.isBefore(other.end) && other.start.isBefore(end);
        }
    }

    private final DiningSessionRepository sessions;
    private final RestaurantRepository restaurants;
    private final VoyageDirectory voyages;
    private final StaffAccess access;
    private final AuditTrail audit;
    private final DiningSavepoint savepoint;
    private final ObjectMapper mapper;

    DiningSessionService(DiningSessionRepository sessions, RestaurantRepository restaurants, VoyageDirectory voyages,
            StaffAccess access, AuditTrail audit, DiningSavepoint savepoint, ObjectMapper mapper) {
        this.sessions = sessions;
        this.restaurants = restaurants;
        this.voyages = voyages;
        this.access = access;
        this.audit = audit;
        this.savepoint = savepoint;
        this.mapper = mapper;
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    List<Schedule> listVoyages() {
        if (!access.hasAdministrativePermission(RESTAURANT_PERMISSION)
                && access.venuesWithPermission(VenueType.RESTAURANT, SESSION_PERMISSION).isEmpty()
                && access.venuesWithPermission(VenueType.RESTAURANT, ReservationQueryService.RESERVATIONS_PERMISSION).isEmpty()
                && access.venuesWithPermission(VenueType.RESTAURANT, MENU_PERMISSION).isEmpty()
                && access.venuesWithPermission(VenueType.RESTAURANT, SCAN_PERMISSION).isEmpty()) {
            throw new AccessDeniedException("Access denied");
        }
        return voyages.list();
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    List<View> listSessions(UUID restaurantId, String voyageIdParam) {
        requireRestaurant(restaurantId);
        boolean readable = List.of(SESSION_PERMISSION, ReservationQueryService.RESERVATIONS_PERMISSION,
                MENU_PERMISSION, SCAN_PERMISSION).stream()
                .anyMatch(permission -> access.venuesWithPermission(VenueType.RESTAURANT, permission).contains(restaurantId));
        if (!readable) {
            throw new AccessDeniedException("Access denied");
        }
        Schedule voyage = voyage(parseUuid(voyageIdParam, "voyageId"));
        Instant now = sessions.now();
        return sessions.findByRestaurantAndVoyage(restaurantId, voyage.id()).stream()
                .map(session -> sessions.view(session, voyage, now))
                .toList();
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    List<BatchItemResult> previewBatch(BatchPreview command) {
        try {
            requireSessionPermission(command.restaurantId());
        } catch (AccessDeniedException denied) {
            throw new DiningProblem(403, "ACCESS_DENIED", "You do not have permission to preview these sessions.");
        }
        DiningProblem.require(command.voyageId() != null, "voyageId");
        var voyage = voyage(command.voyageId());
        checkSchedulable(voyage);
        return evaluateBatch(command.restaurantId(), voyage, command.items(), sessions.now(), false);
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    SessionMutation createSession(CreateSession command) {
        DiningProblem.require(command != null && command.mutationId() != null, "mutationId");
        var actor = access.currentActor();
        authorizeSessionWrite(actor, command.restaurantId(), "DINING_SESSION_CREATE", null, command.requestId());
        byte[] digest = sessions.createSessionDigest(command.mutationId(), command.voyageId(), command.input());
        String operation = "POST SESSION_CREATE " + command.restaurantId();
        return savepoint.run(() -> {
            var existing = sessions.findReceipt(actor.accountId(), command.mutationId()).orElse(null);
            if (existing != null) {
                verifyReplay(existing, operation, digest);
                return new SessionMutation(existing.status(), mapper.readValue(existing.body(), View.class));
            }
            DiningProblem.require(command.voyageId() != null, "voyageId");
            var voyage = voyage(command.voyageId());
            checkSchedulable(voyage);
            var settings = parseSettings(command.input(), voyage);
            Instant start = settings.validate(ZoneId.of(voyage.shipTimezone()));
            Instant now = sessions.now();
            if (start.isBefore(now)) {
                throw started("Select a start time in the future.");
            }
            var saved = sessions.createSession(command.restaurantId(), voyage.id(), voyage.shipTimezone(), settings, 0);
            versionAndAudit(actor, "DINING_SESSION_CREATE", saved.id(), saved.revision(), false, command.requestId());
            var view = sessions.view(saved, voyage, now);
            sessions.saveReceipt(actor.accountId(), command.mutationId(), operation, digest, command.restaurantId(),
                    201, mapper.writeValueAsString(view));
            return new SessionMutation(201, view);
        });
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    List<BatchItemResult> createBatch(BatchCreate command) {
        DiningProblem.require(command != null && command.mutationId() != null, "mutationId");
        var actor = access.currentActor();
        authorizeSessionWrite(actor, command.restaurantId(), "DINING_SESSION_CREATE", null, command.requestId());
        byte[] digest = sessions.batchCreateDigest(command.mutationId(), command.voyageId(), command.items());
        String operation = "POST SESSION_BATCH_CREATE " + command.restaurantId();
        return savepoint.run(() -> {
            var existing = sessions.findReceipt(actor.accountId(), command.mutationId()).orElse(null);
            if (existing != null) {
                verifyReplay(existing, operation, digest);
                return mapper.readValue(existing.body(), BatchReceiptBody.class).items();
            }
            DiningProblem.require(command.voyageId() != null, "voyageId");
            var voyage = voyage(command.voyageId());
            checkSchedulable(voyage);
            var results = evaluateBatch(command.restaurantId(), voyage, command.items(), sessions.now(), true);
            for (var item : results) {
                if (item.session() != null) {
                    versionAndAudit(actor, "DINING_SESSION_CREATE", item.session().id(),
                            item.session().revision(), false, command.requestId());
                }
            }
            sessions.saveReceipt(actor.accountId(), command.mutationId(), operation, digest, command.restaurantId(),
                    200, mapper.writeValueAsString(new BatchReceiptBody(results)));
            return results;
        });
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    View changeSession(ChangeSession command) {
        DiningProblem.require(command != null && command.mutationId() != null, "mutationId");
        var actor = access.currentActor();
        String operation = "PUT SESSION_CHANGE " + command.sessionId();
        byte[] digest = sessions.changeSessionDigest(command.mutationId(), command.expectedRevision(), command.input());
        var existing = sessions.findReceipt(actor.accountId(), command.mutationId()).orElse(null);
        boolean sameOperation = existing != null && operation.equals(existing.operation());
        // Decision Q9: lock the session row before permission check on non-replay writes.
        DiningSession current = sameOperation ? null : sessions.lockSession(command.sessionId())
                .orElseThrow(() -> missing("SESSION_NOT_FOUND", "The session"));
        UUID restaurantId = sameOperation ? existing.restaurantId() : current.restaurantId();
        authorizeSessionWrite(actor, restaurantId, "DINING_SESSION_CHANGE", command.sessionId(), command.requestId());
        return savepoint.run(() -> {
            if (existing != null) {
                verifyReplay(existing, operation, digest);
                return mapper.readValue(existing.body(), View.class);
            }
            checkRevision(command.expectedRevision(), current.revision());
            var voyage = voyage(current.voyageId());
            checkSchedulable(voyage);
            Instant now = sessions.now();
            if (!now.isBefore(current.endsAt())) {
                throw started("You cannot change a session after it ends.");
            }
            var settings = parseSettings(command.input(), voyage);
            int activePlaces = sessions.activePlaces(current.id());
            if (settings.seats() < activePlaces) {
                throw new DiningProblem(409, "SEATS_BELOW_RESERVED", "Seats must cover all reserved places.")
                        .details(Map.of("fields", List.of("seats")));
            }
            if (activePlaces > 0 && !settings.sameSchedule(current.settings())) {
                throw new DiningProblem(409, "SESSION_HAS_RESERVATIONS",
                        "You cannot change the schedule while passengers hold places.");
            }
            boolean sessionStarted = !now.isBefore(current.startsAt());
            if (sessionStarted && !settings.sameSchedule(current.settings())) {
                throw started("You cannot change the schedule after the session starts.");
            }
            Instant nextStart = settings.validate(ZoneId.of(current.timezone()));
            if (!sessionStarted && nextStart.isBefore(now)) {
                throw started("Select a start time in the future.");
            }
            var saved = sessions.changeSession(current.id(), settings);
            versionAndAudit(actor, "DINING_SESSION_CHANGE", saved.id(), saved.revision(), false, command.requestId());
            var view = sessions.view(saved, voyage, now);
            sessions.saveReceipt(actor.accountId(), command.mutationId(), operation, digest, restaurantId,
                    200, mapper.writeValueAsString(view));
            return view;
        });
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    void deleteSession(DeleteSession command) {
        DiningProblem.require(command != null && command.mutationId() != null, "mutationId");
        var actor = access.currentActor();
        String operation = "POST SESSION_DELETE " + command.sessionId();
        byte[] digest = sessions.deleteSessionDigest(command.mutationId(), command.expectedRevision(), command.confirmed());
        var existing = sessions.findReceipt(actor.accountId(), command.mutationId()).orElse(null);
        boolean sameOperation = existing != null && operation.equals(existing.operation());
        DiningSession current = sameOperation ? null : sessions.lockSession(command.sessionId())
                .orElseThrow(() -> missing("SESSION_NOT_FOUND", "The session"));
        UUID restaurantId = sameOperation ? existing.restaurantId() : current.restaurantId();
        authorizeSessionWrite(actor, restaurantId, "DINING_SESSION_DELETE", command.sessionId(), command.requestId());
        savepoint.run(() -> {
            if (existing != null) {
                verifyReplay(existing, operation, digest);
                return null;
            }
            checkRevision(command.expectedRevision(), current.revision());
            var voyage = voyage(current.voyageId());
            checkSchedulable(voyage);
            Instant now = sessions.now();
            DiningProblem.require(Boolean.TRUE.equals(command.confirmed()), "confirmed");
            if (sessions.hadReservations(current.id())) {
                throw new DiningProblem(409, "SESSION_HAS_RESERVATIONS",
                        "You cannot delete a session that has had reservations.");
            }
            if (!now.isBefore(current.startsAt())) {
                throw started("You cannot delete a session after it starts.");
            }
            versionAndAudit(actor, "DINING_SESSION_DELETE", current.id(), current.revision() + 1, true, command.requestId());
            sessions.deleteSession(current.id());
            sessions.saveReceipt(actor.accountId(), command.mutationId(), operation, digest, restaurantId, 204, "null");
            return null;
        });
    }

    private List<BatchItemResult> evaluateBatch(UUID restaurantId, Schedule voyage, List<SessionInput> rawItems,
            Instant now, boolean create) {
        var items = parseBatchItems(rawItems, voyage);
        var zone = ZoneId.of(voyage.shipTimezone());
        var results = new ArrayList<BatchItemResult>(items.size());
        var previewAdds = new ArrayList<Candidate>();
        for (int index = 0; index < items.size(); index++) {
            Settings settings = items.get(index);
            Instant start;
            try {
                start = settings.validate(zone);
            } catch (DiningProblem invalid) {
                String reason = invalid.fieldName().startsWith("booking") ? "INVALID_BOOKING_TIME" : "INVALID_TIME";
                results.add(BatchItemResult.skipped(index, reason));
                continue;
            }
            if (start.isBefore(now)) {
                results.add(BatchItemResult.skipped(index, "SESSION_STARTED"));
                continue;
            }
            var candidate = new Candidate(settings, start, settings.date().atTime(settings.end()).atZone(zone).toInstant());
            results.add(create ? createBatchItem(restaurantId, voyage, index, candidate, now)
                    : previewBatchItem(restaurantId, index, candidate, previewAdds));
        }
        return results;
    }

    private static List<Settings> parseBatchItems(List<SessionInput> rawItems, Schedule voyage) {
        DiningProblem.require(rawItems != null && rawItems.size() >= 1 && rawItems.size() <= 200, "items");
        var parsed = new ArrayList<Settings>(rawItems.size());
        var unique = new HashSet<Settings>();
        for (int index = 0; index < rawItems.size(); index++) {
            String field = "items[" + index + "]";
            SessionInput item = rawItems.get(index);
            DiningProblem.require(item != null && !item.nonObject(), field);
            Settings settings;
            try {
                settings = parseSettings(item, voyage);
            } catch (DiningProblem invalid) {
                throw DiningProblem.field(field + "." + invalid.fieldName());
            }
            DiningProblem.require(unique.add(settings), field);
            parsed.add(settings);
        }
        return parsed;
    }

    private BatchItemResult previewBatchItem(UUID restaurantId, int index, Candidate candidate,
            List<Candidate> earlierAdds) {
        var conflict = sessions.overlappingSession(restaurantId, candidate.start(), candidate.end());
        if (conflict.isEmpty()) {
            conflict = earlierAdds.stream().filter(candidate::overlaps).findFirst().map(Candidate::settings);
        }
        if (conflict.isPresent()) {
            return BatchItemResult.overlap(index, conflict.get());
        }
        earlierAdds.add(candidate);
        return new BatchItemResult(index, "ADD", null, null, null);
    }

    private BatchItemResult createBatchItem(UUID restaurantId, Schedule voyage, int index, Candidate candidate,
            Instant now) {
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                // Guarantee G3: each batch item runs in its own savepoint so overlap conflicts isolate cleanly.
                var saved = savepoint.run(() -> sessions.createSession(restaurantId, voyage.id(),
                        voyage.shipTimezone(), candidate.settings(), 1));
                return new BatchItemResult(index, "ADDED", null, null, sessions.view(saved, voyage, now));
            } catch (DiningProblem problem) {
                if (!"SESSION_OVERLAP".equals(problem.code())) {
                    throw problem;
                }
                var conflict = sessions.overlappingSession(restaurantId, candidate.start(), candidate.end());
                if (conflict.isPresent()) {
                    return BatchItemResult.overlap(index, conflict.get());
                }
            }
        }
        throw new IllegalStateException("Could not resolve the conflicting dining session.");
    }

    private void authorizeSessionWrite(StaffActor actor, UUID restaurantId, String action, UUID targetId, UUID requestId) {
        try {
            requireSessionPermission(restaurantId);
        } catch (AccessDeniedException denied) {
            appendAudit(actor, action, targetId, requestId, null);
            throw new DiningProblem(403, "ACCESS_DENIED", "You do not have permission for this change.");
        }
    }

    private void requireSessionPermission(UUID restaurantId) {
        requireRestaurant(restaurantId);
        access.requireVenuePermission(new VenueRef(VenueType.RESTAURANT, restaurantId), SESSION_PERMISSION);
    }

    private void requireRestaurant(UUID restaurantId) {
        restaurants.findById(restaurantId, false)
                .orElseThrow(() -> missing("RESTAURANT_NOT_FOUND", "The restaurant"));
    }

    private Schedule voyage(UUID id) {
        return voyages.find(id).orElseThrow(() -> missing("VOYAGE_NOT_FOUND", "The voyage"));
    }

    private void versionAndAudit(StaffActor actor, String action, UUID sessionId, long revision, boolean deleted,
            UUID requestId) {
        sessions.versionSession(sessionId, revision, actor.accountId(), deleted);
        appendAudit(actor, action, sessionId, requestId, revision);
    }

    private void appendAudit(StaffActor actor, String action, UUID targetId, UUID requestId, Long revision) {
        boolean denied = revision == null;
        audit.append(new AuditEventDetails(sessions.now(), actor.accountId(), actor.staffId(),
                action, "DINING_SESSION", targetId == null ? null : targetId.toString(),
                denied ? "DENIED" : "SUCCESS", requestId, denied ? "ACCESS_DENIED" : null, revision));
    }

    private static void verifyReplay(DiningSessionRepository.Receipt receipt, String operation, byte[] digest) {
        if (!operation.equals(receipt.operation()) || !MessageDigest.isEqual(digest, receipt.digest())) {
            throw new DiningProblem(409, "REQUEST_ID_REUSED", "Use a new mutation ID for a different change.");
        }
    }

    private static Settings parseSettings(SessionInput input, Schedule voyage) {
        DiningProblem.require(input != null, "sessionDate");
        var bad = input.invalidTypeFields();
        DiningProblem.require(!bad.contains("sessionDate"), "sessionDate");
        LocalDate date = parseDate(input.sessionDate(), "sessionDate");
        DiningProblem.require(!date.isBefore(voyage.startDate()) && !date.isAfter(voyage.endDate()), "sessionDate");

        DiningProblem.require(!bad.contains("localStart"), "localStart");
        LocalTime start = parseTime(input.localStart(), "localStart");

        DiningProblem.require(!bad.contains("localEnd"), "localEnd");
        LocalTime end = parseTime(input.localEnd(), "localEnd");
        DiningProblem.require(end.isAfter(start), "localEnd");

        DiningProblem.require(!bad.contains("mealPeriod") && input.mealPeriod() != null
                && MEAL_PERIODS.contains(input.mealPeriod()), "mealPeriod");

        DiningProblem.require(!bad.contains("seats") && input.seats() != null
                && input.seats() >= 1 && input.seats() <= 1000, "seats");

        DiningProblem.require(!bad.contains("admissionType") && input.admissionType() != null
                && ADMISSION_TYPES.contains(input.admissionType()), "admissionType");

        DiningProblem.require(!bad.contains("bookingOpensLocal"), "bookingOpensLocal");
        LocalDateTime opens = parseOptionalDateTime(input.bookingOpensLocal(), "bookingOpensLocal");

        DiningProblem.require(!bad.contains("bookingClosesLocal"), "bookingClosesLocal");
        LocalDateTime closes = parseOptionalDateTime(input.bookingClosesLocal(), "bookingClosesLocal");

        return new Settings(date, input.mealPeriod(), start, end, input.seats(), input.admissionType(), opens, closes);
    }

    private static UUID parseUuid(String value, String field) {
        DiningProblem.require(value != null && value.matches(DiningJson.UUID_PATTERN), field);
        return UUID.fromString(value);
    }

    private static LocalDate parseDate(String value, String field) {
        DiningProblem.require(value != null && value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}") && !value.startsWith("0000"), field);
        try {
            return LocalDate.parse(value);
        } catch (DateTimeException invalid) {
            throw DiningProblem.field(field);
        }
    }

    private static LocalTime parseTime(String value, String field) {
        DiningProblem.require(value != null && value.matches("[0-9]{2}:[0-9]{2}"), field);
        try {
            return LocalTime.parse(value);
        } catch (DateTimeException invalid) {
            throw DiningProblem.field(field);
        }
    }

    private static LocalDateTime parseOptionalDateTime(Optional<String> raw, String field) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        String value = raw.get();
        DiningProblem.require(value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}") && !value.startsWith("0000"), field);
        try {
            return LocalDateTime.parse(value);
        } catch (DateTimeException invalid) {
            throw DiningProblem.field(field);
        }
    }

    private static void checkSchedulable(Schedule voyage) {
        if (!SCHEDULABLE_STATUSES.contains(voyage.status())) {
            throw new DiningProblem(409, "VOYAGE_NOT_SCHEDULABLE", "Select a planned or active voyage.");
        }
    }

    private static void checkRevision(Long expectedRevision, long currentRevision) {
        DiningProblem.require(expectedRevision != null && expectedRevision >= 0, "expectedRevision");
        if (expectedRevision != currentRevision) {
            throw new DiningProblem(409, "REVISION_CONFLICT", "Reload the page to see the latest changes.");
        }
    }

    private static DiningProblem missing(String code, String subject) {
        return new DiningProblem(404, code, subject + " does not exist.");
    }

    private static DiningProblem started(String message) {
        return new DiningProblem(409, "SESSION_STARTED", message);
    }
}
