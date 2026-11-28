package com.cruiseportal.dining;

import com.cruiseportal.dining.reservation.ReservationQueryService;
import com.cruiseportal.voyage.api.VoyageDirectory.Schedule;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Set;
import java.util.UUID;

/** A dining session row. Public for the dining capability packages. */
public record DiningSession(UUID id, UUID restaurantId, UUID voyageId, String timezone, Settings settings,
        Instant startsAt, Instant endsAt, long revision) {

    public record Settings(LocalDate date, String mealPeriod, LocalTime start, LocalTime end, int seats, String admission,
            LocalDateTime opens, LocalDateTime closes) {
        static Settings from(DiningRequest request, Schedule voyage) {
            LocalDate date = request.date("sessionDate");
            DiningProblem.require(!date.isBefore(voyage.startDate()) && !date.isAfter(voyage.endDate()), "sessionDate");
            LocalTime start = request.time("localStart");
            LocalTime end = request.time("localEnd");
            DiningProblem.require(end.isAfter(start), "localEnd");
            return new Settings(date, request.choice("mealPeriod", Set.of("BREAKFAST", "LUNCH", "DINNER")),
                    start, end, request.seats("seats"), request.choice("admissionType", DiningRequest.ADMISSION_TYPES),
                    request.optionalDateTime("bookingOpensLocal"), request.optionalDateTime("bookingClosesLocal"));
        }

        boolean sameSchedule(Settings current) {
            return date.equals(current.date) && mealPeriod.equals(current.mealPeriod)
                    && start.equals(current.start) && end.equals(current.end);
        }

        Instant validate(ZoneId zone) {
            Instant begins = instant(date.atTime(start), zone, "localStart");
            Instant ends = instant(date.atTime(end), zone, "localEnd");
            DiningProblem.require(ends.isAfter(begins), "localEnd");
            if (walkInOnly()) {
                DiningProblem.require(opens == null, "bookingOpensLocal");
                DiningProblem.require(closes == null, "bookingClosesLocal");
            } else {
                var opening = effectiveOpens();
                var closing = effectiveCloses(begins, zone);
                Instant openingInstant = instant(opening, zone, "bookingOpensLocal");
                Instant closingInstant = instant(closing, zone, "bookingClosesLocal");
                DiningProblem.require(!opening.isBefore(defaultOpens()), "bookingOpensLocal");
                DiningProblem.require(!closingInstant.isAfter(begins), "bookingClosesLocal");
                DiningProblem.require(openingInstant.isBefore(closingInstant),
                        opens != null && closes == null ? "bookingOpensLocal" : "bookingClosesLocal");
            }
            return begins;
        }

        private boolean walkInOnly() {
            return "WALK_IN_ONLY".equals(admission);
        }

        private LocalDateTime defaultOpens() {
            return date.minusDays(2).atStartOfDay();
        }

        private LocalDateTime effectiveOpens() {
            return walkInOnly() ? null : (opens == null ? defaultOpens() : opens);
        }

        private LocalDateTime effectiveCloses(Instant begins, ZoneId zone) {
            return walkInOnly() ? null : (closes == null ? begins.minusSeconds(1800).atZone(zone).toLocalDateTime() : closes);
        }

        private static Instant instant(LocalDateTime time, ZoneId zone, String field) {
            var offsets = zone.getRules().getValidOffsets(time);
            DiningProblem.require(offsets.size() == 1, field);
            return time.toInstant(offsets.getFirst());
        }
    }

    public record View(UUID id, UUID restaurantId, UUID voyageId, String sessionDate, String mealPeriod, String localStart,
            String localEnd, String timezone, String startsAt, String endsAt, int seats, String admissionType,
            String bookingOpensLocal, String bookingClosesLocal, String effectiveBookingOpensLocal,
            String effectiveBookingClosesLocal, boolean editable, long revision, int activePlaces, boolean hadReservations) {}

    public record PassengerView(UUID id, UUID restaurantId, String restaurantName, String priceType, String sessionDate,
            String mealPeriod, String localStart, String localEnd, String timezone, String startsAt, String endsAt,
            String admissionType, int seats, int seatsLeft, String bookingOpensLocal, String bookingClosesLocal,
            String availability, ReservationQueryService.Mine mine, ReservationQueryService.OwnConflict ownConflict) {
        public PassengerView forViewer(ReservationQueryService.Mine value, ReservationQueryService.OwnConflict conflict) {
            return new PassengerView(id, restaurantId, restaurantName, priceType, sessionDate, mealPeriod,
                    localStart, localEnd, timezone, startsAt, endsAt, admissionType, seats, seatsLeft,
                    bookingOpensLocal, bookingClosesLocal, availability, value, conflict);
        }
    }

    public PassengerView passengerView(String restaurantName, String priceType, int seatsLeft, Instant now) {
        var zone = ZoneId.of(timezone);
        var opens = settings.effectiveOpens();
        var closes = settings.effectiveCloses(startsAt, zone);
        int remaining = Math.max(0, seatsLeft);
        String availability;
        if (settings.walkInOnly()) {
            availability = "WALK_IN_ONLY";
        } else if (now.isBefore(opens.atZone(zone).toInstant())) {
            availability = "NOT_YET_OPEN";
        } else if (!now.isBefore(closes.atZone(zone).toInstant())) {
            availability = "CLOSED";
        } else {
            availability = remaining == 0 ? "FULL" : "OPEN";
        }
        return new PassengerView(id, restaurantId, restaurantName, priceType, settings.date().toString(),
                settings.mealPeriod(), settings.start().toString(), settings.end().toString(), timezone,
                startsAt.toString(), endsAt.toString(), settings.admission(), settings.seats(), remaining,
                local(opens), local(closes), availability, null, null);
    }

    public View view(Schedule voyage, Instant now, int activePlaces, boolean hadReservations) {
        return new View(id, restaurantId, voyageId, settings.date().toString(), settings.mealPeriod(),
                settings.start().toString(), settings.end().toString(), timezone, startsAt.toString(), endsAt.toString(),
                settings.seats(), settings.admission(), local(settings.opens()), local(settings.closes()),
                local(settings.effectiveOpens()), local(settings.effectiveCloses(startsAt, ZoneId.of(timezone))),
                !"COMPLETED".equals(voyage.status()) && now.isBefore(endsAt), revision, activePlaces, hadReservations);
    }

    private static String local(LocalDateTime value) {
        return value == null ? null : value.toString();
    }

    public static DiningSession read(ResultSet rs, int row) throws SQLException {
        var settings = new Settings(rs.getObject("session_date", LocalDate.class), rs.getString("meal_period"),
                rs.getObject("local_start", LocalTime.class), rs.getObject("local_end", LocalTime.class),
                rs.getInt("seats"), rs.getString("admission_type"), rs.getObject("booking_opens_local", LocalDateTime.class),
                rs.getObject("booking_closes_local", LocalDateTime.class));
        return new DiningSession(rs.getObject("id", UUID.class), rs.getObject("restaurant_id", UUID.class),
                rs.getObject("voyage_id", UUID.class), rs.getString("timezone"), settings,
                rs.getObject("starts_at", OffsetDateTime.class).toInstant(), rs.getObject("ends_at", OffsetDateTime.class).toInstant(),
                rs.getLong("revision"));
    }
}
