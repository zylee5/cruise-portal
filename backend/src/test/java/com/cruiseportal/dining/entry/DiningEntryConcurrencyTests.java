package com.cruiseportal.dining.entry;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class DiningEntryConcurrencyTests extends DiningEntryTestSupport {
    @Test
    void walkInsForLastSeatSerializeAndLoserGetsNewNoSeatsResult() throws Exception {
        passenger("Iris");
        passenger("Joel");
        var session = session(-5, 1, "WALK_IN_ONLY");
        var first = scan(session, "Iris");
        var second = scan(session, "Joel");
        var results = race(() -> admit(session, first), () -> admit(session, second));
        assertThat(results).extracting(result -> result.path("result").asString()).containsExactlyInAnyOrder("ADMITTED", "CANNOT_ADMIT_WALK_IN");
        assertThat(results.stream().filter(result -> !result.has("admission")).findFirst().orElseThrow().path("reason").asString()).isEqualTo("NO_SEATS");
        assertThat(store.activePlaces(session)).isEqualTo(1);
    }

    @Test
    void reservationAndWalkInForLastSeatUseSameLockAndAllocatedSeatCount() throws Exception {
        passenger("Iris");
        var joel = passenger("Joel");
        var session = session(5, 1, "RESERVATION_AND_WALK_IN");
        var offer = scan(session, "Iris");
        var results = race(() -> admit(session, offer), () -> reservation(session, joel));
        long successful = results.stream().filter(result -> "ADMITTED".equals(result.path("result").asString()) || result.has("id")).count();
        assertThat(successful).isEqualTo(1);
        assertThat(store.activePlaces(session)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT (SELECT count(*) FROM dining_entry)+(SELECT count(*) FROM dining_reservation_attendee)", Integer.class)).isEqualTo(1);
    }

    @Test
    void duplicateReservedScansProduceOneEntryAndOneAlreadyRecorded() throws Exception {
        var iris = passenger("Iris");
        var session = session(-5, 1, "RESERVATION_ONLY");
        reserve(session, iris);
        var results = race(() -> scan(session, "Iris"), () -> scan(session, "Iris"));
        assertThat(results).extracting(result -> result.path("result").asString()).containsExactlyInAnyOrder("ADMITTED", "ALREADY_RECORDED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_entry", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE action='DINING_ENTRY'", Integer.class)).isEqualTo(1);
    }

    @Test
    void releaseRetriesUseOneReceiptAndOneHistoryRecord() throws Exception {
        var iris = passenger("Iris");
        var session = session(-20, 1, "RESERVATION_ONLY");
        reserve(session, iris);
        UUID attendee = attendee(session, iris);
        UUID mutation = UUID.randomUUID();
        var results = race(() -> release(session, attendee, mutation), () -> release(session, attendee, mutation));
        assertThat(results.get(0)).isEqualTo(results.get(1));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_mutation_receipt", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_reservation_history", Integer.class)).isEqualTo(1);
        assertThat(store.activePlaces(session)).isZero();
    }

    @Test
    void samePassengerConcurrentWalkInsAtDifferentRestaurantsCannotBreakMealLimit() throws Exception {
        passenger("Iris");
        var first = session(-5, 1, "WALK_IN_ONLY");
        var second = session(-5, 1, "WALK_IN_ONLY");
        var one = scan(first, "Iris");
        var two = scan(second, "Iris");
        var results = race(() -> admit(first, one), () -> admit(second, two));
        assertThat(results).extracting(result -> result.path("result").asString()).containsExactlyInAnyOrder("ADMITTED", "CANNOT_ADMIT_WALK_IN");
        assertThat(results.stream().filter(result -> !result.has("admission")).findFirst().orElseThrow().path("reason").asString()).isEqualTo("MEAL_LIMIT");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_entry", Integer.class)).isEqualTo(1);
    }
}
