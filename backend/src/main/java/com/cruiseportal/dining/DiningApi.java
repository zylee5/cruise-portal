package com.cruiseportal.dining;

import com.cruiseportal.audit.api.AuditEventDetails;
import com.cruiseportal.audit.api.AuditTrail;
import com.cruiseportal.dining.DiningSession.Settings;
import com.cruiseportal.dining.DiningStore.Restaurant;
import com.cruiseportal.dining.DiningStore.RestaurantSettings;
import com.cruiseportal.dining.reservation.ReservationQueryService;
import com.cruiseportal.staffaccess.api.StaffAccess;
import com.cruiseportal.staffaccess.api.StaffAccess.VenueRef;
import com.cruiseportal.staffaccess.api.StaffAccess.VenueType;
import com.cruiseportal.staffaccess.api.StaffActor;
import com.cruiseportal.staffaccess.api.StaffRouteHandler;
import com.cruiseportal.staffaccess.api.StaffVenueDirectory;
import com.cruiseportal.voyage.api.VoyageDirectory;
import com.cruiseportal.voyage.api.VoyageDirectory.Schedule;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

@Component
class DiningApi implements StaffRouteHandler {
    private static final String RESTAURANTS = "/dining/restaurants";
    private static final String RESTAURANT_PERMISSION = "dining.restaurants.manage";
    private static final String SESSION_PERMISSION = "dining.sessions.manage";

    private enum Action {
        RESTAURANT_CREATE, RESTAURANT_CHANGE, SESSION_CREATE, SESSION_CHANGE, SESSION_DELETE;

        String targetType() {
            return this == RESTAURANT_CREATE || this == RESTAURANT_CHANGE ? "RESTAURANT" : "DINING_SESSION";
        }
    }

    private record Mutation(StaffActor actor, UUID requestId, String operation, Action action, UUID target,
            DiningRequest request, UUID id, byte[] digest) {}
    private record Receipt(String operation, byte[] digest, UUID restaurant, int status, String body) {}
    private record RestaurantView(UUID id, String name, String priceType, String defaultAdmissionType, int defaultSeats,
            long revision, boolean sessionsManage, boolean reservationsAccess, boolean menusManage, boolean attendanceScan) {}

    private final DiningEntry entry;
    private final DiningMenus menus;
    private final StaffAccess access;
    private final VoyageDirectory voyages;
    private final AuditTrail audit;
    private final DiningStore store;
    private final DiningBatch batch;
    private final ReservationQueryService reservationQueries;
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final TransactionTemplate writeTransaction;

    DiningApi(StaffAccess access, VoyageDirectory voyages, AuditTrail audit, DiningStore store, DiningBatch batch,
            ReservationQueryService reservationQueries, DiningMenus menus, DiningEntry entry, JdbcTemplate jdbc,
            ObjectMapper mapper, PlatformTransactionManager manager) {
        this.entry = entry;
        this.access = access;
        this.menus = menus;
        this.voyages = voyages;
        this.audit = audit;
        this.store = store;
        this.batch = batch;
        this.reservationQueries = reservationQueries;
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.writeTransaction = new TransactionTemplate(manager);
        // Roll back a rejected write before the staff adapter renews the session.
        this.writeTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
    }

    @Override
    public String prefix() {
        return "/dining";
    }

    @Override
    public Response authorizeUpload(String path, UUID requestId) {
        try {
            menus.authorizedRestaurant("POST", path, requestId);
            return new Response(204, null);
        } catch (DiningProblem problem) {
            return problem.response(requestId);
        }
    }

    @Override
    public Response handle(String method, String path, Map<String, String> input, UUID requestId) {
        try {
            if (path.matches("/dining/sessions/[^/]+/entry(?:/[^/]+)?")) {
                return entry.handle(method, path, input, requestId);
            }
            if (menus.supports(path)) {
                return menus.handle(method, path, input, requestId);
            }
            if ("GET".equals(method)) {
                if (path.startsWith("/dining/sessions/") && path.endsWith("/reservations")) {
                    return new Response(200, reservationQueries.sessionReservations(UUID.fromString(path.split("/")[3])));
                }
                return new Response(200, Map.of("items", read(path, input)));
            }
            if (path.endsWith("/sessions/batch-preview")) {
                return previewBatch(UUID.fromString(path.split("/")[3]), input);
            }
            return writeTransaction.execute(status -> write(method, path, input, requestId));
        } catch (DiningProblem problem) {
            return problem.response(requestId);
        }
    }

    private Response previewBatch(UUID restaurantId, Map<String, String> input) {
        try {
            requireSessionPermission(restaurantId);
        } catch (AccessDeniedException denied) {
            throw new DiningProblem(403, "ACCESS_DENIED", "You do not have permission to preview these sessions.");
        }
        var request = new DiningRequest(mapper.readTree(input.getOrDefault("_body", "{}")));
        var voyage = voyage(request.uuid("voyageId"));
        checkSchedulable(voyage);
        return new Response(200, Map.of("items", batch.evaluate(restaurantId, voyage, request, now(), false)));
    }

    private List<?> read(String path, Map<String, String> input) {
        if (RESTAURANTS.equals(path)) {
            boolean all = access.hasAdministrativePermission(RESTAURANT_PERMISSION)
                    || access.hasAdministrativePermission(StaffVenueDirectory.ASSIGNMENT_PERMISSION);
            var sessions = Set.copyOf(access.venuesWithPermission(VenueType.RESTAURANT, SESSION_PERMISSION));
            var reservations = Set.copyOf(access.venuesWithPermission(VenueType.RESTAURANT, ReservationQueryService.RESERVATIONS_PERMISSION));
            var menuAccess = Set.copyOf(access.venuesWithPermission(VenueType.RESTAURANT, DiningMenus.PERMISSION));
            var scanAccess = Set.copyOf(access.venuesWithPermission(VenueType.RESTAURANT, DiningMenus.SCAN_PERMISSION));
            return store.restaurants().stream()
                    .filter(restaurant -> all || sessions.contains(restaurant.id()) || reservations.contains(restaurant.id()) || menuAccess.contains(restaurant.id()) || scanAccess.contains(restaurant.id()))
                    .map(restaurant -> new RestaurantView(restaurant.id(), restaurant.name(), restaurant.priceType(),
                            restaurant.defaultAdmissionType(), restaurant.defaultSeats(), restaurant.revision(),
                            sessions.contains(restaurant.id()), reservations.contains(restaurant.id()), menuAccess.contains(restaurant.id()), scanAccess.contains(restaurant.id()))).toList();
        }
        if ("/dining/voyages".equals(path)) {
            if (!access.hasAdministrativePermission(RESTAURANT_PERMISSION)
                    && access.venuesWithPermission(VenueType.RESTAURANT, SESSION_PERMISSION).isEmpty()
                    && access.venuesWithPermission(VenueType.RESTAURANT, ReservationQueryService.RESERVATIONS_PERMISSION).isEmpty()
                    && access.venuesWithPermission(VenueType.RESTAURANT, DiningMenus.PERMISSION).isEmpty()
                    && access.venuesWithPermission(VenueType.RESTAURANT, DiningMenus.SCAN_PERMISSION).isEmpty()) {
                throw new AccessDeniedException("Access denied");
            }
            return voyages.list();
        }
        UUID restaurantId = UUID.fromString(path.split("/")[3]);
        restaurant(restaurantId, false);
        boolean readable = List.of(SESSION_PERMISSION, ReservationQueryService.RESERVATIONS_PERMISSION,
                DiningMenus.PERMISSION, DiningMenus.SCAN_PERMISSION).stream()
                .anyMatch(permission -> access.venuesWithPermission(VenueType.RESTAURANT, permission).contains(restaurantId));
        if (!readable) {
            throw new AccessDeniedException("Access denied");
        }
        Schedule voyage = voyage(DiningRequest.uuid(input.get("voyageId"), "voyageId"));
        Instant now = now();
        return store.sessions(restaurantId, voyage.id()).stream().map(session -> store.view(session, voyage, now)).toList();
    }

    private Response write(String method, String path, Map<String, String> input, UUID requestId) {
        var parts = path.split("/");
        UUID target = parts.length > 3 ? UUID.fromString(parts[3]) : null;
        var action = action(path, parts);
        var actor = access.currentActor();
        String json = input.getOrDefault("_body", "{}");
        var request = new DiningRequest(mapper.readTree(json));
        var id = request.uuid("mutationId");
        byte[] digest = jdbc.queryForObject("SELECT sha256(convert_to((?::jsonb)::text,'UTF8'))", byte[].class, json);
        boolean batchCreate = path.endsWith("/sessions/batch");
        String operation = method + " " + (batchCreate ? "SESSION_BATCH_CREATE" : action) + " " + target;
        var mutation = new Mutation(actor, requestId, operation, action, target, request, id, digest);
        Receipt receipt = receipt(mutation);
        boolean sameOperation = receipt != null && operation.equals(receipt.operation());
        boolean restaurantWrite = "RESTAURANT".equals(action.targetType());
        DiningSession current = null;
        UUID restaurantId = target;
        if (action == Action.SESSION_CHANGE || action == Action.SESSION_DELETE) {
            if (sameOperation) {
                restaurantId = receipt.restaurant();
            } else {
                current = store.lockSession(target).orElseThrow(() -> missing("SESSION_NOT_FOUND", "The session"));
                restaurantId = current.restaurantId();
            }
        }

        try {
            if (restaurantWrite) {
                access.requireAdministrativePermission(RESTAURANT_PERMISSION);
            } else {
                requireSessionPermission(restaurantId);
            }
        } catch (AccessDeniedException denied) {
            event(mutation, action == Action.SESSION_CREATE ? null : target, null);
            return new DiningProblem(403, "ACCESS_DENIED", "You do not have permission for this change.").response(requestId);
        }
        if (receipt != null) {
            if (!sameOperation || !java.security.MessageDigest.isEqual(digest, receipt.digest())) {
                throw new DiningProblem(409, "REQUEST_ID_REUSED", "Use a new mutation ID for a different change.");
            }
            return new Response(receipt.status(), receipt.status() == 204 ? null : mapper.readTree(receipt.body()));
        }

        Response result = switch (action) {
            case RESTAURANT_CREATE, RESTAURANT_CHANGE -> writeRestaurant(mutation);
            case SESSION_CREATE -> batchCreate ? createBatch(mutation) : createSession(mutation);
            case SESSION_CHANGE, SESSION_DELETE -> changeSession(mutation, current);
        };
        jdbc.update("""
                INSERT INTO dining_mutation_receipt(actor_account_id,client_request_id,operation,payload_digest,
                    restaurant_id,result_status,result_body)
                VALUES (?,?,?,?,?,?,?::jsonb)
                """, actor.accountId(), id, operation, digest, restaurantWrite ? null : restaurantId, result.status(),
                mapper.writeValueAsString(result.body()));
        return result;
    }

    private Response writeRestaurant(Mutation mutation) {
        var request = mutation.request();
        UUID id = mutation.target();
        if (id != null) {
            checkRevision(request, restaurant(id, true).revision());
        }
        String supplied = request.text("name");
        String name = supplied.strip();
        DiningProblem.require(!name.isEmpty() && name.codePointCount(0, name.length()) <= 80
                && supplied.codePoints().noneMatch(cp -> Character.isISOControl(cp) || Character.getType(cp) == Character.SURROGATE), "name");
        var settings = new RestaurantSettings(name, request.choice("priceType", Set.of("COMPLIMENTARY")),
                request.choice("defaultAdmissionType", DiningRequest.ADMISSION_TYPES), request.seats("defaultSeats"));
        var saved = store.saveRestaurant(id, settings);
        store.versionRestaurant(saved.id(), mutation.actor().accountId());
        event(mutation, saved.id(), saved.revision());
        return new Response(id == null ? 201 : 200, saved);
    }

    private Response createSession(Mutation mutation) {
        var voyage = voyage(mutation.request().uuid("voyageId"));
        checkSchedulable(voyage);
        var settings = Settings.from(mutation.request(), voyage);
        Instant start = settings.validate(ZoneId.of(voyage.shipTimezone()));
        Instant now = now();
        if (start.isBefore(now)) {
            throw started("Select a start time in the future.");
        }
        var saved = store.createSession(mutation.target(), voyage.id(), voyage.shipTimezone(), settings, 0);
        versionSession(mutation, saved.id(), saved.revision(), false);
        return new Response(201, store.view(saved, voyage, now));
    }

    private Response createBatch(Mutation mutation) {
        var voyage = voyage(mutation.request().uuid("voyageId"));
        checkSchedulable(voyage);
        var results = batch.evaluate(mutation.target(), voyage, mutation.request(), now(), true);
        for (var item : results) {
            if (item.session() != null) {
                versionSession(mutation, item.session().id(), item.session().revision(), false);
            }
        }
        return new Response(200, Map.of("items", results));
    }

    private Response changeSession(Mutation mutation, DiningSession current) {
        checkRevision(mutation.request(), current.revision());
        var voyage = voyage(current.voyageId());
        checkSchedulable(voyage);
        Instant now = now();
        if (mutation.action() == Action.SESSION_DELETE) {
            var confirmation = mutation.request().body().path("confirmed");
            DiningProblem.require(confirmation.isBoolean() && confirmation.booleanValue(), "confirmed");
            if (store.hadReservations(current.id())) {
                throw new DiningProblem(409, "SESSION_HAS_RESERVATIONS", "You cannot delete a session that has had reservations.");
            }
            if (!now.isBefore(current.startsAt())) {
                throw started("You cannot delete a session after it starts.");
            }
            versionSession(mutation, current.id(), current.revision() + 1, true);
            store.deleteSession(current.id());
            return new Response(204, null);
        }
        if (!now.isBefore(current.endsAt())) {
            throw started("You cannot change a session after it ends.");
        }
        var settings = Settings.from(mutation.request(), voyage);
        int activePlaces = store.activePlaces(current.id());
        if (settings.seats() < activePlaces) {
            throw new DiningProblem(409, "SEATS_BELOW_RESERVED", "Seats must cover all reserved places.")
                    .details(Map.of("fields", List.of("seats")));
        }
        if (activePlaces > 0 && !settings.sameSchedule(current.settings())) {
            throw new DiningProblem(409, "SESSION_HAS_RESERVATIONS", "You cannot change the schedule while passengers hold places.");
        }
        boolean started = !now.isBefore(current.startsAt());
        if (started && !settings.sameSchedule(current.settings())) {
            throw started("You cannot change the schedule after the session starts.");
        }
        Instant nextStart = settings.validate(ZoneId.of(current.timezone()));
        if (!started && nextStart.isBefore(now)) {
            throw started("Select a start time in the future.");
        }
        var saved = store.changeSession(current.id(), settings);
        versionSession(mutation, saved.id(), saved.revision(), false);
        return new Response(200, store.view(saved, voyage, now));
    }

    private Receipt receipt(Mutation mutation) {
        return jdbc.query("""
                SELECT operation,payload_digest,restaurant_id,result_status,result_body FROM dining_mutation_receipt
                WHERE actor_account_id=? AND client_request_id=?
                """, (rs, n) -> new Receipt(rs.getString(1), rs.getBytes(2), rs.getObject(3, UUID.class),
                        rs.getInt(4), rs.getString(5)), mutation.actor().accountId(), mutation.id()).stream().findFirst().orElse(null);
    }

    private void versionSession(Mutation mutation, UUID id, long revision, boolean deleted) {
        store.versionSession(id, revision, mutation.actor().accountId(), deleted);
        event(mutation, id, revision);
    }

    private void event(Mutation mutation, UUID id, Long revision) {
        boolean denied = revision == null;
        audit.append(new AuditEventDetails(now(), mutation.actor().accountId(), mutation.actor().staffId(),
                "DINING_" + mutation.action(), mutation.action().targetType(), id == null ? null : id.toString(),
                denied ? "DENIED" : "SUCCESS", mutation.requestId(), denied ? "ACCESS_DENIED" : null, revision));
    }

    private Instant now() {
        return jdbc.queryForObject("SELECT clock_timestamp()", Timestamp.class).toInstant();
    }

    private static Action action(String path, String[] parts) {
        if (RESTAURANTS.equals(path)) {
            return Action.RESTAURANT_CREATE;
        }
        if (path.startsWith(RESTAURANTS + "/")) {
            return parts.length == 4 ? Action.RESTAURANT_CHANGE : Action.SESSION_CREATE;
        }
        return parts.length == 4 ? Action.SESSION_CHANGE : Action.SESSION_DELETE;
    }

    private Restaurant restaurant(UUID id, boolean lock) {
        return store.restaurant(id, lock).orElseThrow(() -> missing("RESTAURANT_NOT_FOUND", "The restaurant"));
    }

    private void requireSessionPermission(UUID restaurantId) {
        restaurant(restaurantId, false);
        access.requireVenuePermission(new VenueRef(VenueType.RESTAURANT, restaurantId), SESSION_PERMISSION);
    }

    private Schedule voyage(UUID id) {
        return voyages.find(id).orElseThrow(() -> missing("VOYAGE_NOT_FOUND", "The voyage"));
    }

    private static void checkSchedulable(Schedule voyage) {
        if (!Set.of("PLANNED", "ACTIVE").contains(voyage.status())) {
            throw new DiningProblem(409, "VOYAGE_NOT_SCHEDULABLE", "Select a planned or active voyage.");
        }
    }

    private static void checkRevision(DiningRequest request, long currentRevision) {
        if (request.revision() != currentRevision) {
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
