package com.cruiseportal.dining;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
        for (var time : new LocalDateTime[]{LocalDateTime.parse("2026-03-08T02:30"), LocalDateTime.parse("2026-11-01T01:30")}) {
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

    private static void assertInvalidField(DiningSession.Settings settings, String field) {
        assertThatThrownBy(() -> settings.validate(ZONE)).isInstanceOfSatisfying(DiningProblem.class, problem -> {
            var response = problem.response(UUID.randomUUID());
            assertThat(response.status()).isEqualTo(400);
            assertThat(((Map<?, ?>) response.body()).get("fields")).isEqualTo(java.util.List.of(field));
        });
    }
}
