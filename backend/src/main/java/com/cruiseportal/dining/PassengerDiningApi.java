package com.cruiseportal.dining;

import com.cruiseportal.passenger.api.PassengerAccess;
import com.cruiseportal.passenger.api.PassengerRouteHandler;
import com.cruiseportal.voyage.api.VoyageDirectory;
import java.sql.Timestamp;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
class PassengerDiningApi implements PassengerRouteHandler {
    record Window(String timezone, String today, List<String> dates, List<DiningSession.PassengerView> items) {}

    private final PassengerAccess passengers;
    private final VoyageDirectory voyages;
    private final DiningStore store;
    private final JdbcTemplate jdbc;

    PassengerDiningApi(PassengerAccess passengers, VoyageDirectory voyages, DiningStore store, JdbcTemplate jdbc) {
        this.passengers = passengers;
        this.voyages = voyages;
        this.store = store;
        this.jdbc = jdbc;
    }

    @Override
    public String prefix() {
        return "/dining";
    }

    @Override
    public Response handle(String method, String path, UUID requestId) {
        if (!"GET".equals(method) || !"/dining/sessions".equals(path)) {
            throw new IllegalArgumentException("Unknown passenger dining route");
        }
        var voyage = voyages.find(passengers.currentVoyageId().orElseThrow()).orElseThrow();
        var now = jdbc.queryForObject("SELECT clock_timestamp()", Timestamp.class).toInstant();
        var today = now.atZone(ZoneId.of(voyage.shipTimezone())).toLocalDate();
        var first = today.isBefore(voyage.startDate()) ? voyage.startDate() : today;
        var last = today.plusDays(2).isAfter(voyage.endDate()) ? voyage.endDate() : today.plusDays(2);
        var dates = first.isAfter(last) ? List.<String>of() : first.datesUntil(last.plusDays(1)).map(Object::toString).toList();
        var items = store.passengerSessions(voyage.id(), first, last, now);
        return new Response(200, new Window(voyage.shipTimezone(), today.toString(), dates, items));
    }
}
