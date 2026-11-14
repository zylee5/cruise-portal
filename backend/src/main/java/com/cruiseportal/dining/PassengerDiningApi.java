package com.cruiseportal.dining;

import com.cruiseportal.passenger.api.PassengerAccess;
import com.cruiseportal.passenger.api.PassengerRouteHandler;
import com.cruiseportal.voyage.api.VoyageDirectory;
import java.sql.Timestamp;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Component
class PassengerDiningApi implements PassengerRouteHandler {
    record Viewer(UUID passengerId, boolean adult, boolean eligible) {}
    record Window(String timezone, String today, List<String> dates, List<DiningSession.PassengerView> items, Viewer viewer) {}
    record GroupMember(UUID passengerId, String givenName, String surname, boolean minor, boolean onboard, boolean viewer) {}

    private final DiningMenus menus;
    private final MenuFiles files;
    private final PassengerAccess passengers;
    private final VoyageDirectory voyages;
    private final DiningStore store;
    private final JdbcTemplate jdbc;
    private final DiningReservations reservations;
    private final TransactionTemplate writes;

    PassengerDiningApi(PassengerAccess passengers, VoyageDirectory voyages, DiningStore store, JdbcTemplate jdbc,
            DiningReservations reservations, DiningMenus menus, MenuFiles files, PlatformTransactionManager manager) {
        this.passengers = passengers;
        this.menus = menus;
        this.files = files;
        this.voyages = voyages;
        this.store = store;
        this.jdbc = jdbc;
        this.reservations = reservations;
        this.writes = new TransactionTemplate(manager);
        this.writes.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
    }

    @Override
    public String prefix() {
        return "/dining";
    }

    @Override
    public Response handle(String method, String path, String body, UUID requestId) {
        try {
            if ("GET".equals(method) && path.startsWith("/dining/menu-files/")) {
                UUID fileId = DiningRequest.uuid(path.split("/")[3], "fileId");
                boolean visible = menuSessions().stream().anyMatch(session -> {
                    var menu = menus.passengerMenu(session);
                    return menu != null && menu.get("file") instanceof Map<?, ?> file && fileId.equals(file.get("id"));
                });
                if (!visible) {
                    throw new DiningProblem(404, "FILE_NOT_FOUND", "The file does not exist.");
                }
                var file = files.download(fileId);
                return new Response(200, new PassengerRouteHandler.FileBody(file.bytes(), file.headers()));
            }
            if ("GET".equals(method) && path.endsWith("/menu")) {
                UUID sessionId = DiningRequest.uuid(path.split("/")[3], "sessionId");
                var session = menuSessions().stream().filter(s -> s.id().equals(sessionId)).findFirst()
                        .orElseThrow(() -> new DiningProblem(404, "SESSION_NOT_FOUND", "The session does not exist."));
                return new Response(200, MenuContent.map("session", menus.sessionInfo(session, true), "menu", menus.passengerMenu(session)));
            }
            if ("POST".equals(method) && "/dining/reservations".equals(path)) {
                return writes.execute(status -> reservations.create(body));
            }
            if ("POST".equals(method) && path.startsWith("/dining/reservations/")) {
                var parts = path.substring("/dining/reservations/".length()).split("/");
                UUID id = DiningRequest.uuid(parts[0], "reservationId");
                if (parts.length == 2 && "attendees".equals(parts[1])) {
                    return writes.execute(status -> reservations.add(id, body));
                }
                if (parts.length == 4 && "attendees".equals(parts[1]) && "remove".equals(parts[3])) {
                    UUID passenger = DiningRequest.uuid(parts[2], "passengerId");
                    return writes.execute(status -> reservations.remove(id, passenger, body));
                }
                if (parts.length == 2 && "cancel".equals(parts[1])) {
                    return writes.execute(status -> reservations.cancel(id, body));
                }
            }
            if ("POST".equals(method) && path.startsWith("/dining/reservations/") && path.endsWith("/transfer")) {
                UUID id = DiningRequest.uuid(path.substring("/dining/reservations/".length(), path.length() - "/transfer".length()),
                        "reservationId");
                return writes.execute(status -> reservations.transfer(id, body));
            }
            if ("GET".equals(method) && path.startsWith("/dining/reservations/")) {
                UUID id = DiningRequest.uuid(path.substring("/dining/reservations/".length()), "reservationId");
                return new Response(200, reservations.read(id, passengers.currentPassengerId().orElseThrow(), reservations.now()));
            }
            if ("GET".equals(method) && "/dining/sessions".equals(path)) {
                return sessions();
            }
            if ("GET".equals(method) && "/dining/group".equals(path)) {
                return group();
            }
            throw new IllegalArgumentException("Unknown passenger dining route");
        } catch (DiningProblem problem) {
            var error = problem.response(requestId);
            return new Response(error.status(), error.body());
        }
    }

    private List<DiningSession> menuSessions() {
        var voyage = voyages.find(passengers.currentVoyageId().orElseThrow()).orElseThrow();
        var now = jdbc.queryForObject("SELECT clock_timestamp()", Timestamp.class).toInstant();
        var today = now.atZone(ZoneId.of(voyage.shipTimezone())).toLocalDate();
        var first = today.isBefore(voyage.startDate()) ? voyage.startDate() : today;
        var last = today.plusDays(2).isAfter(voyage.endDate()) ? voyage.endDate() : today.plusDays(2);
        return jdbc.query("SELECT * FROM dining_session WHERE voyage_id=? AND session_date BETWEEN ? AND ? AND ends_at>?",
                DiningSession::read, voyage.id(), first, last, Timestamp.from(now));
    }

    private Response group() {
        UUID actorId = passengers.currentPassengerId().orElseThrow();
        var actor = passengers.eligibility(List.of(actorId)).getFirst();
        if (!actor.adult()) {
            throw new DiningProblem(403, "ADULT_REQUIRED", "An adult must read the booking group.");
        }
        var items = passengers.groupMembers(actor.bookingGroupId()).stream().filter(member -> member.person().eligible())
                .map(member -> new GroupMember(member.person().passengerId(), member.person().givenName(), member.person().surname(),
                        !member.person().adult(), member.onboard(), actorId.equals(member.person().passengerId())))
                .sorted(Comparator.comparing(GroupMember::viewer).reversed()
                        .thenComparing(GroupMember::givenName).thenComparing(GroupMember::surname)).toList();
        return new Response(200, Map.of("items", items));
    }

    private Response sessions() {
        var voyage = voyages.find(passengers.currentVoyageId().orElseThrow()).orElseThrow();
        var now = jdbc.queryForObject("SELECT clock_timestamp()", Timestamp.class).toInstant();
        var today = now.atZone(ZoneId.of(voyage.shipTimezone())).toLocalDate();
        var first = today.isBefore(voyage.startDate()) ? voyage.startDate() : today;
        var last = today.plusDays(2).isAfter(voyage.endDate()) ? voyage.endDate() : today.plusDays(2);
        var dates = first.isAfter(last) ? List.<String>of() : first.datesUntil(last.plusDays(1)).map(Object::toString).toList();
        var viewer = passengers.eligibility(List.of(passengers.currentPassengerId().orElseThrow())).getFirst();
        var items = store.passengerSessions(voyage.id(), first, last, now).stream()
                .map(item -> reservations.forViewer(item, viewer.passengerId())).toList();
        return new Response(200, new Window(voyage.shipTimezone(), today.toString(), dates, items,
                new Viewer(viewer.passengerId(), viewer.adult(), viewer.eligible())));
    }
}
