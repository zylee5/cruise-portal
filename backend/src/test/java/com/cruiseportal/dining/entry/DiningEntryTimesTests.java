package com.cruiseportal.dining.entry;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

class DiningEntryTimesTests {
    @Test
    void scanWindowIncludesOpeningAndExcludesEndAcrossSessionTimezones() {
        for (String zone : new String[] {"Asia/Kuala_Lumpur", "Pacific/Auckland", "America/New_York"}) {
            var start = LocalDateTime.parse("2026-11-14T12:00").atZone(ZoneId.of(zone)).toInstant();
            var times = new DiningEntryTimes(start, start.plusSeconds(6300));
            assertThat(times.state(times.opensAt().minusNanos(1))).isEqualTo("NOT_OPEN");
            assertThat(times.state(times.opensAt())).isEqualTo("OPEN");
            assertThat(times.state(times.endsAt().minusNanos(1))).isEqualTo("OPEN");
            assertThat(times.state(times.endsAt())).isEqualTo("CLOSED");
        }
    }

    @Test
    void graceAndCutoffAreInclusiveAndMinutesCountFullMinutesFromStart() {
        var start = Instant.parse("2026-11-14T04:00:00Z");
        var times = new DiningEntryTimes(start, start.plusSeconds(6300));
        assertThat(times.lateMinutes(start.minusSeconds(600))).isNull();
        assertThat(times.lateMinutes(times.graceEndsAt())).isNull();
        assertThat(times.lateMinutes(times.graceEndsAt().plusNanos(1))).isEqualTo(15);
        assertThat(times.lateMinutes(start.plusSeconds(20 * 60 + 59))).isEqualTo(20);
        assertThat(times.exception(times.cutoffAt())).isFalse();
        assertThat(times.exception(times.cutoffAt().plusNanos(1))).isTrue();
    }
}
