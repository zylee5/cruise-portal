package com.cruiseportal.dining.entry;

import java.time.Duration;
import java.time.Instant;

/** Entry boundaries use the session's stored instants and the server clock. */
record DiningEntryTimes(Instant startsAt, Instant endsAt) {
    Instant opensAt() {
        return startsAt.minusSeconds(600);
    }

    Instant graceEndsAt() {
        return startsAt.plusSeconds(900);
    }

    Instant cutoffAt() {
        return startsAt.plusSeconds(1800);
    }

    String state(Instant now) {
        return !now.isBefore(endsAt) ? "CLOSED" : now.isBefore(opensAt()) ? "NOT_OPEN" : "OPEN";
    }

    boolean late(Instant now) {
        return now.isAfter(graceEndsAt());
    }

    boolean exception(Instant now) {
        return now.isAfter(cutoffAt());
    }

    Integer lateMinutes(Instant now) {
        return late(now) ? Math.toIntExact(Duration.between(startsAt, now).toMinutes()) : null;
    }
}
