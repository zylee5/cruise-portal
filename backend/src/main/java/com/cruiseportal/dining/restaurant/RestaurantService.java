package com.cruiseportal.dining.restaurant;

import com.cruiseportal.audit.api.AuditEventDetails;
import com.cruiseportal.audit.api.AuditTrail;
import com.cruiseportal.dining.DiningProblem;
import com.cruiseportal.dining.DiningSavepoint;
import com.cruiseportal.dining.reservation.ReservationQueryService;
import com.cruiseportal.dining.restaurant.RestaurantRepository.Restaurant;
import com.cruiseportal.dining.restaurant.RestaurantRepository.RestaurantSettings;
import com.cruiseportal.staffaccess.api.StaffAccess;
import com.cruiseportal.staffaccess.api.StaffAccess.VenueType;
import com.cruiseportal.staffaccess.api.StaffActor;
import java.security.MessageDigest;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Dining restaurant listing, creation, and configuration updates (R-01). */
@Service
class RestaurantService {
    private static final String RESTAURANT_PERMISSION = "dining.restaurants.manage";
    private static final String SESSION_PERMISSION = "dining.sessions.manage";
    private static final String MENU_PERMISSION = "dining.menus.manage";
    private static final String SCAN_PERMISSION = "dining.attendance.scan";
    private static final Set<String> PRICE_TYPES = Set.of("COMPLIMENTARY");
    private static final Set<String> ADMISSION_TYPES = Set.of("RESERVATION_ONLY", "RESERVATION_AND_WALK_IN", "WALK_IN_ONLY");

    record VisibleRestaurant(UUID id, String name, String priceType, String defaultAdmissionType, int defaultSeats,
            long revision, boolean sessionsManage, boolean reservationsAccess, boolean menusManage, boolean attendanceScan) {}

    record CreateRestaurant(UUID mutationId, String name, String priceType, String defaultAdmissionType,
            Integer defaultSeats, UUID requestId) {}

    record ChangeRestaurant(UUID restaurantId, UUID mutationId, Long expectedRevision, String name, String priceType,
            String defaultAdmissionType, Integer defaultSeats, UUID requestId) {}

    record RestaurantMutation(int status, Restaurant restaurant) {}

    private final RestaurantRepository repository;
    private final StaffAccess access;
    private final AuditTrail audit;
    private final DiningSavepoint savepoint;
    private final ObjectMapper mapper;

    RestaurantService(RestaurantRepository repository, StaffAccess access, AuditTrail audit,
            DiningSavepoint savepoint, ObjectMapper mapper) {
        this.repository = repository;
        this.access = access;
        this.audit = audit;
        this.savepoint = savepoint;
        this.mapper = mapper;
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    List<VisibleRestaurant> list() {
        boolean all = access.hasAdministrativePermission(RESTAURANT_PERMISSION)
                || access.hasAdministrativePermission(StaffAccess.ASSIGNMENT_PERMISSION);
        var sessions = Set.copyOf(access.venuesWithPermission(VenueType.RESTAURANT, SESSION_PERMISSION));
        var reservations = Set.copyOf(access.venuesWithPermission(VenueType.RESTAURANT,
                ReservationQueryService.RESERVATIONS_PERMISSION));
        var menuAccess = Set.copyOf(access.venuesWithPermission(VenueType.RESTAURANT, MENU_PERMISSION));
        var scanAccess = Set.copyOf(access.venuesWithPermission(VenueType.RESTAURANT, SCAN_PERMISSION));
        return repository.findAll().stream()
                .filter(restaurant -> all || sessions.contains(restaurant.id()) || reservations.contains(restaurant.id())
                        || menuAccess.contains(restaurant.id()) || scanAccess.contains(restaurant.id()))
                .map(restaurant -> new VisibleRestaurant(restaurant.id(), restaurant.name(), restaurant.priceType(),
                        restaurant.defaultAdmissionType(), restaurant.defaultSeats(), restaurant.revision(),
                        sessions.contains(restaurant.id()), reservations.contains(restaurant.id()),
                        menuAccess.contains(restaurant.id()), scanAccess.contains(restaurant.id())))
                .toList();
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    RestaurantMutation create(CreateRestaurant command) {
        DiningProblem.require(command != null && command.mutationId() != null, "mutationId");
        var actor = access.currentActor();
        authorizeWrite(actor, "DINING_RESTAURANT_CREATE", null, command.requestId());
        byte[] digest = repository.createDigest(command.mutationId(), command.name(), command.priceType(),
                command.defaultAdmissionType(), command.defaultSeats());
        String operation = "POST RESTAURANT_CREATE null";
        return savepoint.run(() -> {
            var replayed = replay(actor.accountId(), command.mutationId(), operation, digest);
            if (replayed != null) {
                return replayed;
            }
            var settings = validateSettings(command.name(), command.priceType(),
                    command.defaultAdmissionType(), command.defaultSeats());
            var saved = repository.save(null, settings);
            repository.saveVersion(saved.id(), actor.accountId());
            appendAudit(actor, "DINING_RESTAURANT_CREATE", saved.id(), command.requestId(), saved.revision());
            repository.saveReceipt(actor.accountId(), command.mutationId(), operation, digest, 201,
                    mapper.writeValueAsString(saved));
            return new RestaurantMutation(201, saved);
        });
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    RestaurantMutation change(ChangeRestaurant command) {
        DiningProblem.require(command != null && command.mutationId() != null, "mutationId");
        var actor = access.currentActor();
        authorizeWrite(actor, "DINING_RESTAURANT_CHANGE", command.restaurantId(), command.requestId());
        byte[] digest = repository.changeDigest(command.mutationId(), command.expectedRevision(), command.name(),
                command.priceType(), command.defaultAdmissionType(), command.defaultSeats());
        String operation = "PUT RESTAURANT_CHANGE " + command.restaurantId();
        return savepoint.run(() -> {
            var replayed = replay(actor.accountId(), command.mutationId(), operation, digest);
            if (replayed != null) {
                return replayed;
            }
            var current = repository.findById(command.restaurantId(), true)
                    .orElseThrow(() -> new DiningProblem(404, "RESTAURANT_NOT_FOUND", "The restaurant does not exist."));
            DiningProblem.require(command.expectedRevision() != null && command.expectedRevision() >= 0, "expectedRevision");
            if (command.expectedRevision() != current.revision()) {
                throw new DiningProblem(409, "REVISION_CONFLICT", "Reload the page to see the latest changes.");
            }
            var settings = validateSettings(command.name(), command.priceType(),
                    command.defaultAdmissionType(), command.defaultSeats());
            var saved = repository.save(command.restaurantId(), settings);
            repository.saveVersion(saved.id(), actor.accountId());
            appendAudit(actor, "DINING_RESTAURANT_CHANGE", saved.id(), command.requestId(), saved.revision());
            repository.saveReceipt(actor.accountId(), command.mutationId(), operation, digest, 200,
                    mapper.writeValueAsString(saved));
            return new RestaurantMutation(200, saved);
        });
    }

    private void authorizeWrite(StaffActor actor, String action, UUID targetId, UUID requestId) {
        try {
            access.requireAdministrativePermission(RESTAURANT_PERMISSION);
        } catch (AccessDeniedException denied) {
            appendAudit(actor, action, targetId, requestId, null);
            throw new DiningProblem(403, "ACCESS_DENIED", "You do not have permission for this change.");
        }
    }

    private RestaurantMutation replay(UUID actorAccountId, UUID mutationId, String operation, byte[] digest) {
        var existing = repository.findReceipt(actorAccountId, mutationId).orElse(null);
        if (existing == null) {
            return null;
        }
        if (!operation.equals(existing.operation()) || !MessageDigest.isEqual(digest, existing.digest())) {
            throw new DiningProblem(409, "REQUEST_ID_REUSED", "Use a new mutation ID for a different change.");
        }
        return new RestaurantMutation(existing.status(), mapper.readValue(existing.body(), Restaurant.class));
    }

    private static RestaurantSettings validateSettings(String suppliedName, String priceType,
            String defaultAdmissionType, Integer defaultSeats) {
        DiningProblem.require(suppliedName != null, "name");
        String name = suppliedName.strip();
        DiningProblem.require(!name.isEmpty() && name.codePointCount(0, name.length()) <= 80
                && suppliedName.codePoints().noneMatch(
                        cp -> Character.isISOControl(cp) || Character.getType(cp) == Character.SURROGATE), "name");
        DiningProblem.require(priceType != null && PRICE_TYPES.contains(priceType), "priceType");
        DiningProblem.require(defaultAdmissionType != null && ADMISSION_TYPES.contains(defaultAdmissionType),
                "defaultAdmissionType");
        DiningProblem.require(defaultSeats != null && defaultSeats >= 1 && defaultSeats <= 1000, "defaultSeats");
        return new RestaurantSettings(name, priceType, defaultAdmissionType, defaultSeats);
    }

    private void appendAudit(StaffActor actor, String action, UUID targetId, UUID requestId, Long revision) {
        boolean denied = revision == null;
        audit.append(new AuditEventDetails(repository.now(), actor.accountId(), actor.staffId(),
                action, "RESTAURANT", targetId == null ? null : targetId.toString(),
                denied ? "DENIED" : "SUCCESS", requestId, denied ? "ACCESS_DENIED" : null, revision));
    }
}
