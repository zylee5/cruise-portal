package com.cruiseportal.dining.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cruiseportal.dining.DiningProblem;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DiningSessionTests {
    private static final ZoneId ZONE = ZoneId.of("America/New_York");

    @Test
    void rejectsNonexistentAndAmbiguousScheduleTimes() {
        for (var time : new LocalDateTime[] {LocalDateTime.parse("2026-03-08T02:30"), LocalDateTime.parse("2026-11-01T01:30")}) {
            var settings = new DiningSession.Settings(time.toLocalDate(), "BREAKFAST", time.toLocalTime(), LocalTime.of(8, 0),
                    100, "RESERVATION_ONLY", null, null);
            assertInvalidField(settings, "localStart");
        }
    }

    @Test
    void rejectsAmbiguousBookingOverridesAndWalkInOverrides() {
        var ambiguous = new DiningSession.Settings(LocalDate.of(2026, 11, 1), "LUNCH", LocalTime.NOON, LocalTime.of(13, 0),
                100, "RESERVATION_ONLY", null, LocalDateTime.parse("2026-11-01T01:30"));
        assertInvalidField(ambiguous, "bookingClosesLocal");
        var walkIn = new DiningSession.Settings(LocalDate.of(2026, 11, 1), "LUNCH", LocalTime.NOON, LocalTime.of(13, 0),
                100, "WALK_IN_ONLY", LocalDateTime.parse("2026-11-01T03:00"), null);
        assertInvalidField(walkIn, "bookingOpensLocal");
    }

    @Test
    void passengerAvailabilityAppliesOpeningClosingAndFullPrecedence() {
        var settings = new DiningSession.Settings(LocalDate.of(2026, 11, 10), "DINNER", LocalTime.of(18, 0), LocalTime.of(19, 0),
                42, "RESERVATION_AND_WALK_IN", LocalDateTime.parse("2026-11-10T16:00"), LocalDateTime.parse("2026-11-10T17:00"));
        var session = passengerSession(settings);
        // New York is UTC-05 on this date. Compare absolute instants in the stored session timezone.
        Instant opens = Instant.parse("2026-11-10T21:00:00Z");
        Instant closes = Instant.parse("2026-11-10T22:00:00Z");
        assertThat(session.passengerView("Fictional", "COMPLIMENTARY", 0, opens.minusNanos(1)).availability()).isEqualTo("NOT_YET_OPEN");
        assertThat(session.passengerView("Fictional", "COMPLIMENTARY", 42, opens).availability()).isEqualTo("OPEN");
        assertThat(session.passengerView("Fictional", "COMPLIMENTARY", 0, opens).availability()).isEqualTo("FULL");
        var belowZero = session.passengerView("Fictional", "COMPLIMENTARY", -1, closes.minusNanos(1));
        assertThat(belowZero.seatsLeft()).isZero();
        assertThat(belowZero.availability()).isEqualTo("FULL");
        assertThat(session.passengerView("Fictional", "COMPLIMENTARY", 0, closes).availability()).isEqualTo("CLOSED");
        assertThat(session.passengerView("Fictional", "COMPLIMENTARY", 42, closes.plusNanos(1)).availability()).isEqualTo("CLOSED");
    }

    @Test
    void passengerWalkInOnlyHasNoBookingTimesAndTakesPrecedenceOverCapacity() {
        var settings = new DiningSession.Settings(LocalDate.of(2026, 11, 10), "DINNER", LocalTime.of(18, 0), LocalTime.of(19, 0),
                42, "WALK_IN_ONLY", null, null);
        var view = passengerSession(settings).passengerView("Fictional", "COMPLIMENTARY", 0, Instant.parse("2026-11-10T22:00:00Z"));
        assertThat(view.availability()).isEqualTo("WALK_IN_ONLY");
        assertThat(view.bookingOpensLocal()).isNull();
        assertThat(view.bookingClosesLocal()).isNull();
    }

    private static DiningSession passengerSession(DiningSession.Settings settings) {
        return new DiningSession(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), ZONE.getId(), settings,
                settings.date().atTime(settings.start()).atZone(ZONE).toInstant(),
                settings.date().atTime(settings.end()).atZone(ZONE).toInstant(), 0);
    }

    private static void assertInvalidField(DiningSession.Settings settings, String field) {
        assertThatThrownBy(() -> settings.validate(ZONE)).isInstanceOfSatisfying(DiningProblem.class, problem -> {
            var response = problem.response(UUID.randomUUID());
            assertThat(response.status()).isEqualTo(400);
            assertThat(((Map<?, ?>) response.body()).get("fields")).isEqualTo(java.util.List.of(field));
        });
    }
}
