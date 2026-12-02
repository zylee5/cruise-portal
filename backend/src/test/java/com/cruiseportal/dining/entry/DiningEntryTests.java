package com.cruiseportal.dining.entry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

import com.cruiseportal.dining.DiningLocks;
import com.cruiseportal.dining.DiningProblem;
import com.cruiseportal.dining.DiningSavepoint;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.support.TransactionTemplate;

class DiningEntryTests extends DiningEntryTestSupport {
    @Test
    void reservedScanRecordsOnceWithExactPartyAndPageCounts() {
        var iris = passenger("Iris");
        var joel = passenger("Joel");
        var kai = passenger("Kai");
        jdbc.update("UPDATE passenger_passenger SET birth_date='2015-01-01' WHERE id=?", kai);
        var session = session(-5, 4, "RESERVATION_AND_WALK_IN");
        reserve(session, iris, joel, kai);
        var result = scan(session, "Iris");
        assertThat(result.path("result").asString()).isEqualTo("ADMITTED");
        assertThat(result.path("admission").asString()).isEqualTo("ON_TIME");
        assertThat(result.path("lateMinutes").isNull()).isTrue();
        assertThat(result.path("reservation").path("size").asInt()).isEqualTo(3);
        assertThat(result.path("reservation").path("arrivedCount").asInt()).isEqualTo(1);
        assertThat(result.path("reservation").path("people").get(2).path("minor").asBoolean()).isTrue();
        var second = scan(session, "Iris");
        assertThat(second.path("result").asString()).isEqualTo("ALREADY_RECORDED");
        assertThat(second.path("recordedAt")).isEqualTo(result.path("recordedAt"));
        assertThat(second.path("recordedByName").asString()).isEqualTo("Sam Lee");
        var page = page(session);
        assertThat(page.path("counts").path("entries").asInt()).isEqualTo(1);
        assertThat(page.path("counts").path("reservationEntries").asInt()).isEqualTo(1);
        assertThat(page.path("counts").path("expected").asInt()).isEqualTo(2);
        assertThat(page.path("counts").path("seatsLeft").asInt()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_entry", Integer.class)).isEqualTo(1);
    }

    @Test
    void scanWindowPrecedesCredentialChecksAndHistorySurvivesEnd() {
        passenger("Iris");
        var unopened = session(20, 2, "WALK_IN_ONLY");
        assertThat(scan(unopened, "unknown").path("result").asString()).isEqualTo("SCAN_NOT_OPEN");
        assertThat(page(unopened).path("state").asString()).isEqualTo("NOT_OPEN");
        var ended = session(-110, 2, "RESERVATION_ONLY");
        assertThat(scan(ended, "unknown").path("result").asString()).isEqualTo("SCAN_CLOSED");
        assertThat(page(ended).path("state").asString()).isEqualTo("CLOSED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_entry_scan", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE action LIKE 'DINING_%'", Integer.class)).isZero();
    }

    @Test
    void invalidAndInactiveCardsWriteNothing() {
        var iris = passenger("Iris");
        var session = session(-5, 2, "WALK_IN_ONLY");
        assertThat(scan(session, "unknown").path("result").asString()).isEqualTo("CARD_NOT_RECOGNISED");
        jdbc.update("UPDATE passenger_passenger SET participation_active=false WHERE id=?", iris);
        assertThat(scan(session, "Iris").path("result").asString()).isEqualTo("CARD_NOT_VALID");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_entry_scan", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE action LIKE 'DINING_%'", Integer.class)).isZero();
    }

    @Test
    void walkInRulesUseReservationOnlyThenWholeDayMealThenOverlapThenCapacity() {
        var iris = passenger("Iris");
        var later = session(120, 2, "RESERVATION_ONLY");
        reserve(later, iris);
        var restricted = session(-5, 2, "RESERVATION_ONLY");
        assertThat(scan(restricted, "Iris").path("reason").asString()).isEqualTo("RESERVATION_ONLY");
        var walk = session(-5, 1, "RESERVATION_AND_WALK_IN");
        var conflict = scan(walk, "Iris");
        assertThat(conflict.path("reason").asString()).isEqualTo("MEAL_LIMIT");
        assertThat(conflict.path("conflict").path("kind").asString()).isEqualTo("RESERVATION");
        var joel = passenger("Joel");
        var overlap = session(-5, 2, "RESERVATION_ONLY");
        jdbc.update("UPDATE dining_session SET meal_period='LUNCH' WHERE id=?", overlap);
        reserve(overlap, joel);
        assertThat(scan(walk, "Joel").path("reason").asString()).isEqualTo("OVERLAP");
        var kai = passenger("Kai");
        reserve(walk, kai);
        passenger("Lena");
        assertThat(scan(walk, "Lena").path("reason").asString()).isEqualTo("NO_SEATS");
    }

    @Test
    void complimentaryWalkInNeedsClickWorksAfterCutoffAndBlocksReservationAndAnotherWalkIn() {
        var iris = passenger("Iris");
        var session = session(-40, 2, "WALK_IN_ONLY");
        var offer = scan(session, "Iris");
        assertThat(offer.path("result").asString()).isEqualTo("CAN_ADMIT_WALK_IN");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_entry", Integer.class)).isZero();
        var result = admit(session, offer);
        assertThat(result.path("admission").asString()).isEqualTo("WALK_IN");
        assertThat(result.path("mealLimitApplies").asBoolean()).isTrue();
        assertThat(result.path("reservation").isNull()).isTrue();
        assertThat(result.path("seatsLeft").asInt()).isEqualTo(1);
        var later = session(120, 2, "RESERVATION_ONLY");
        var refused = reservation(later, iris);
        assertThat(refused.path("code").asString()).isEqualTo("DINING_LIMIT");
        assertThat(refused.path("attendees").get(0).path("reason").asString()).isEqualTo("MEAL_LIMIT");
        var other = session(-10, 2, "WALK_IN_ONLY");
        var again = scan(other, "Iris");
        assertThat(again.path("reason").asString()).isEqualTo("MEAL_LIMIT");
        assertThat(again.path("conflict").path("kind").asString()).isEqualTo("ENTRY");
    }

    @Test
    void paidWalkInDoesNotCountTowardMealLimitButStillChecksOverlap() {
        var iris = passenger("Iris");
        var session = session(-10, 2, "WALK_IN_ONLY");
        jdbc.update("UPDATE restaurant SET price_type='PAID' WHERE id=(SELECT restaurant_id FROM dining_session WHERE id=?)", session);
        assertThat(admit(session, scan(session, "Iris")).path("mealLimitApplies").asBoolean()).isFalse();
        assertThat(reservation(session(120, 2, "RESERVATION_ONLY"), iris).path("id").isString()).isTrue();
    }

    @Test
    void releaseIsIndividualIdempotentVisibleToBothAndRestoresOnLateAdmission() {
        var iris = passenger("Iris");
        var joel = passenger("Joel");
        var session = session(-20, 2, "RESERVATION_AND_WALK_IN");
        var reservation = reserve(session, iris, joel);
        UUID attendee = attendee(session, joel);
        UUID mutation = UUID.randomUUID();
        var released = release(session, attendee, mutation);
        assertThat(release(session, attendee, mutation)).isEqualTo(released);
        assertThat(release(session, attendee(session, iris), mutation).path("code").asString()).isEqualTo("REQUEST_ID_REUSED");
        assertThat(page(session).path("counts").path("seatsLeft").asInt()).isEqualTo(1);
        assertThat(page(session).path("released").get(0).path("releasedByName").asString()).isEqualTo("Sam Lee");
        for (UUID viewer : List.of(iris, joel)) {
            var view = queries.read(reservation, viewer, now());
            assertThat(view.status()).isEqualTo("ACTIVE");
            assertThat(view.attendees()).hasSize(2);
            assertThat(view.attendees().get(1).status()).isEqualTo("RELEASED");
            assertThat(view.attendees().get(1).releasedAt()).matches("[0-9]{2}:[0-9]{2}");
        }
        var voyages = org.mockito.Mockito.mock(com.cruiseportal.voyage.api.VoyageDirectory.class);
        var day = now().atZone(ZoneId.of(timezone)).toLocalDate();
        org.mockito.Mockito.when(voyages.find(voyage)).thenReturn(java.util.Optional.of(new com.cruiseportal.voyage.api.VoyageDirectory.Schedule(voyage, "Entry voyage", day.minusDays(2), day.plusDays(5), "ACTIVE", timezone)));
        var plans = com.cruiseportal.dining.reservation.ReservationServices.create(jdbc, store, restaurants, new DiningLocks(jdbc),
                new DiningSavepoint(manager), passengers, voyages, staff, mapper).queries();
        assertThat(plans.itinerary(joel).items().getFirst().attendees().get(1).status()).isEqualTo("RELEASED");
        assertThat(plans.managed(iris).getFirst().attendees()).hasSize(2);
        var late = scan(session, "Joel");
        assertThat(late.path("result").asString()).isEqualTo("CAN_ADMIT_LATE");
        var admitted = admit(session, late);
        assertThat(admitted.path("admission").asString()).isEqualTo("LATE");
        assertThat(admitted.path("placeWasReleased").asBoolean()).isTrue();
        assertThat(admitted.path("lateMinutes").asInt()).isGreaterThanOrEqualTo(20);
        assertThat(queries.read(reservation, joel, now()).attendees().get(1).releasedAt()).isNull();
        assertThat(jdbc.queryForList("SELECT action FROM dining_reservation_history ORDER BY revision", String.class))
                .containsExactly("PLACE_RELEASE", "RELEASED_PLACE_ADMIT");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_reservation_history WHERE actor_staff_account_id=?", Integer.class, actor)).isEqualTo(2);
        assertThat(release(session, attendee, UUID.randomUUID()).path("code").asString()).isEqualTo("ATTENDEE_NOT_RELEASABLE");
    }

    @Test
    void releaseErrorsAndNoAutomaticReleaseOrReservationChangesAfterStart() {
        var iris = passenger("Iris");
        var session = session(-5, 1, "RESERVATION_ONLY");
        var reservation = reserve(session, iris);
        assertThat(release(session, attendee(session, iris), UUID.randomUUID()).path("code").asString()).isEqualTo("RELEASE_NOT_OPEN");
        var late = session(-20, 1, "RESERVATION_ONLY");
        reserve(late, iris);
        assertThat(release(late, UUID.randomUUID(), UUID.randomUUID()).path("code").asString()).isEqualTo("ATTENDEE_NOT_FOUND");
        assertThat(page(late).path("counts").path("expected").asInt()).isEqualTo(1);
        assertThat(scan(late, "Iris").path("admission").asString()).isEqualTo("LATE");
        viewer.set(iris);
        assertThatThrownBy(() -> new TransactionTemplate(manager).execute(status -> reservations.cancel(reservation, UUID.randomUUID(), 0)))
                .isInstanceOfSatisfying(DiningProblem.class, problem -> assertThat(problem.code()).isEqualTo("CHANGE_CLOSED"));
    }

    @Test
    void releasedAttendeeNeedsSeatBeforeAndAfterCutoffHeldAttendeeDoesNot() {
        var iris = passenger("Iris");
        var joel = passenger("Joel");
        var late = session(-20, 1, "RESERVATION_AND_WALK_IN");
        reserve(late, iris);
        release(late, attendee(late, iris), UUID.randomUUID());
        assertThat(admit(late, scan(late, "Joel")).path("result").asString()).isEqualTo("ADMITTED");
        assertThat(scan(late, "Iris").path("result").asString()).isEqualTo("CANNOT_ADMIT_LATE");
        var exception = session(-40, 1, "RESERVATION_AND_WALK_IN");
        reserve(exception, iris, joel);
        release(exception, attendee(exception, iris), UUID.randomUUID());
        assertThat(scan(exception, "Iris").path("result").asString()).isEqualTo("CANNOT_ADMIT");
        var held = scan(exception, "Joel");
        assertThat(held.path("placeHeld").asBoolean()).isTrue();
        assertThat(held.path("seatsLeft").asInt()).isZero();
        assertThat(admit(exception, held).path("admission").asString()).isEqualTo("EXCEPTION");
    }

    @Test
    void exceptionReasonIsOptionalBoundedAndStoredOnlyInEntry() {
        var iris = passenger("Iris");
        var session = session(-40, 1, "RESERVATION_ONLY");
        reserve(session, iris);
        release(session, attendee(session, iris), UUID.randomUUID());
        var offer = scan(session, "Iris");
        String reason = "🚢".repeat(200);
        assertThat(call(session, "admit", Map.of("scanId", offer.path("scanId").asString(), "reason", reason + "x")).path("code").asString()).isEqualTo("INVALID_REQUEST");
        var admitted = call(session, "admit", Map.of("scanId", offer.path("scanId").asString(), "reason", reason));
        assertThat(admitted.path("result").asString()).isEqualTo("ADMITTED");
        assertThat(admitted.path("placeWasReleased").asBoolean()).isTrue();
        assertThat(jdbc.queryForObject("SELECT exception_reason FROM dining_entry", String.class)).isEqualTo(reason);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE action='DINING_ENTRY_EXCEPTION'", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE reason_code='EXCEPTION'", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT jsonb_agg(to_jsonb(a))::text FROM audit_event a", String.class)).doesNotContain(reason);
    }

    @Test
    void decisionIsBoundToStaffSessionExpiryAndOneUseAndRechecksCapacity() {
        passenger("Iris");
        var joel = passenger("Joel");
        var session = session(-5, 1, "WALK_IN_ONLY");
        assertThat(call(session, "admit", Map.of("scanId", UUID.randomUUID())).path("code").asString()).isEqualTo("SCAN_EXPIRED");
        var offer = scan(session, "Iris");
        String id = offer.path("scanId").asString();
        jdbc.update("UPDATE dining_entry_scan SET created_at=clock_timestamp()-interval '2 minutes' WHERE id=?", UUID.fromString(id));
        assertThat(admit(session, offer).path("code").asString()).isEqualTo("SCAN_EXPIRED");
        offer = scan(session, "Iris");
        var other = staffAccount();
        jdbc.update("UPDATE dining_entry_scan SET staff_account_id=? WHERE id=?", other, UUID.fromString(offer.path("scanId").asString()));
        assertThat(admit(session, offer).path("code").asString()).isEqualTo("SCAN_EXPIRED");
        offer = scan(session, "Iris");
        assertThat(admit(session(-5, 1, "WALK_IN_ONLY"), offer).path("code").asString()).isEqualTo("SCAN_EXPIRED");
        assertThat(admit(session, scan(session, "Joel")).path("result").asString()).isEqualTo("ADMITTED");
        assertThat(admit(session, offer).path("reason").asString()).isEqualTo("NO_SEATS");
        var second = session(-5, 1, "WALK_IN_ONLY");
        jdbc.update("UPDATE dining_session SET meal_period='LUNCH' WHERE id=?", second);
        // SEC-07: overlapping walk-in is refused even with a different meal period.
        var overlapRefusal = scan(second, "Joel");
        assertThat(overlapRefusal.path("result").asString()).isEqualTo("CANNOT_ADMIT_WALK_IN");
        assertThat(overlapRefusal.path("reason").asString()).isEqualTo("OVERLAP");
        // Non-overlapping multi-meal walk-in (different time window) succeeds and consumes the scan decision once.
        var third = session(-5, 1, "WALK_IN_ONLY");
        jdbc.update("UPDATE dining_session SET meal_period='LUNCH' WHERE id=?", third);
        var kai = passenger("Kai");
        var kaiOffer = scan(third, "Kai");
        assertThat(admit(third, kaiOffer).path("result").asString()).isEqualTo("ADMITTED");
        assertThat(admit(third, kaiOffer).path("code").asString()).isEqualTo("SCAN_EXPIRED");
        jdbc.update("UPDATE dining_entry_scan SET created_at=clock_timestamp()-interval '2 days' WHERE passenger_id=?", kai);
        service.cleanup();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_entry_scan WHERE passenger_id=?", Integer.class, kai)).isZero();
    }

    @Test
    void permissionDenialAndAuditFailureLeaveNoEntryOrCapacityChange() {
        var iris = passenger("Iris");
        var session = session(-5, 1, "RESERVATION_ONLY");
        reserve(session, iris);
        doThrow(new IllegalStateException("Test audit failure")).when(audit).append(any());
        assertThatThrownBy(() -> scan(session, "Iris")).hasMessageContaining("Test audit failure");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_entry", Integer.class)).isZero();
        doThrow(new AccessDeniedException("Denied")).when(staff).requireVenuePermission(any(), any());
        assertThatThrownBy(() -> page(session)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> scan(session, "Iris")).isInstanceOf(AccessDeniedException.class);
        assertThat(store.activePlaces(session)).isEqualTo(1);
    }

    @Test
    void groupReservationRejectsTheWholeRequestWhenOneAttendeeAlreadyWalkedIn() {
        var iris = passenger("Iris");
        var joel = passenger("Joel");
        var walk = session(-5, 2, "WALK_IN_ONLY");
        admit(walk, scan(walk, "Iris"));
        var later = session(120, 2, "RESERVATION_ONLY");
        viewer.set(joel);
        assertThatThrownBy(() -> new TransactionTemplate(manager).execute(status -> reservations.create(UUID.randomUUID(), later, List.of(iris, joel))))
                .isInstanceOfSatisfying(DiningProblem.class, problem -> assertThat(problem.code()).isEqualTo("DINING_LIMIT"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_reservation", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_reservation_history", Integer.class)).isZero();
    }

    @Test
    void auditFailureRollsBackReadmissionHistoryCapacityAndDecisionUse() {
        var iris = passenger("Iris");
        var session = session(-40, 1, "RESERVATION_ONLY");
        reserve(session, iris);
        release(session, attendee(session, iris), UUID.randomUUID());
        var offer = scan(session, "Iris");
        doThrow(new IllegalStateException("Test exception audit failure")).when(audit).append(any());
        assertThatThrownBy(() -> admit(session, offer)).hasMessageContaining("Test exception audit failure");
        assertThat(jdbc.queryForObject("SELECT status FROM dining_reservation_attendee", String.class)).isEqualTo("RELEASED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_reservation_history", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_entry", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT used_at IS NULL FROM dining_entry_scan WHERE id=?", Boolean.class, UUID.fromString(offer.path("scanId").asString()))).isTrue();
        assertThat(store.activePlaces(session)).isZero();
    }

    @Test
    void staleWalkInDecisionCannotAdmitANewlyReservedPlace() {
        var iris = passenger("Iris");
        var session = session(5, 1, "RESERVATION_AND_WALK_IN");
        var offer = scan(session, "Iris");
        reservation(session, iris);
        assertThat(admit(session, offer).path("code").asString()).isEqualTo("SCAN_EXPIRED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_entry", Integer.class)).isZero();
        assertThat(scan(session, "Iris").path("result").asString()).isEqualTo("ADMITTED");
    }

    @Test
    void entryIsImmutableAndUniqueActivePlaceRemainsProtectedAfterReadmission() {
        var iris = passenger("Iris");
        var session = session(-20, 1, "RESERVATION_ONLY");
        var reservation = reserve(session, iris);
        release(session, attendee(session, iris), UUID.randomUUID());
        admit(session, scan(session, "Iris"));
        for (String sql : List.of("UPDATE dining_entry SET admission='EXCEPTION'", "DELETE FROM dining_entry", "TRUNCATE dining_entry")) {
            assertThatThrownBy(() -> jdbc.execute(sql)).hasMessageContaining("Dining history is immutable");
        }
        assertThatThrownBy(() -> jdbc.update("INSERT INTO dining_reservation_attendee(reservation_id,session_id,passenger_id) VALUES (?,?,?)", reservation, session, iris))
                .hasMessageContaining("dining_attendee_active_session_passenger");
    }

    @Test
    void preStartCheckInBlocksCancelRemoveAutoCancelAndDirectDatabaseTransition() {
        var iris = passenger("Iris");
        var joel = passenger("Joel");
        var kai = passenger("Kai");
        jdbc.update("UPDATE passenger_passenger SET birth_date='2015-01-01' WHERE id=?", kai);
        // Starts in 5 minutes (inside the 10-minute pre-start check-in opening window).
        var session = session(5, 4, "RESERVATION_ONLY");
        var res = reserve(session, iris, joel, kai);
        assertThat(scan(session, "Kai").path("result").asString()).isEqualTo("ADMITTED");

        var view = queries.read(res, iris, now());
        assertThat(view.attendees().get(0).entered()).isFalse();
        assertThat(view.attendees().get(1).entered()).isFalse();
        assertThat(view.attendees().get(2).entered()).isTrue();

        viewer.set(iris);
        // Cancel is refused because Kai already checked in.
        assertThatThrownBy(() -> new TransactionTemplate(manager).execute(status -> reservations.cancel(res, UUID.randomUUID(), view.revision())))
                .isInstanceOfSatisfying(DiningProblem.class, problem -> {
                    assertThat(problem.status()).isEqualTo(409);
                    assertThat(problem.code()).isEqualTo("ENTRY_ALREADY_RECORDED");
                });
        // Removing Kai (checked in) is refused.
        assertThatThrownBy(() -> new TransactionTemplate(manager).execute(status -> reservations.remove(res, kai, UUID.randomUUID(), view.revision())))
                .isInstanceOfSatisfying(DiningProblem.class, problem -> assertThat(problem.code()).isEqualTo("ENTRY_ALREADY_RECORDED"));
        // Removing Joel (not checked in) succeeds because Iris still manages and no auto-cancel cancels Kai.
        var afterRemove = new TransactionTemplate(manager).execute(status -> reservations.remove(res, joel, UUID.randomUUID(), view.revision()));
        assertThat(afterRemove.reservation().attendees()).hasSize(2);
        // Now only Iris (manager) and Kai (minor, checked in) remain; Iris leaving would trigger AUTO_CANCEL -> blocked.
        long revAfter = afterRemove.reservation().revision();
        assertThatThrownBy(() -> new TransactionTemplate(manager).execute(status -> reservations.remove(res, iris, UUID.randomUUID(), revAfter)))
                .isInstanceOfSatisfying(DiningProblem.class, problem -> assertThat(problem.code()).isEqualTo("ENTRY_ALREADY_RECORDED"));
        assertThat(queries.read(res, iris, now()).status()).isEqualTo("ACTIVE");

        // V20 database trigger refuses direct status transitions out of ACTIVE once dining_entry exists.
        UUID kaiAttendee = attendee(session, kai);
        for (String nextStatus : List.of("CANCELLED", "REMOVED", "RELEASED")) {
            assertThatThrownBy(() -> jdbc.update("UPDATE dining_reservation_attendee SET status=? WHERE id=?", nextStatus, kaiAttendee))
                    .hasMessageContaining("Cannot change attendee status after dining entry is recorded");
        }
    }

    @Test
    void releasedAttendeeCannotBeReadmittedWhenConflictingBookingOrWalkInExists() {
        var iris = passenger("Iris");
        var late = session(-20, 4, "RESERVATION_AND_WALK_IN");
        reserve(late, iris);
        release(late, attendee(late, iris), UUID.randomUUID());

        // Scan offers late re-admission before conflict; then Iris books a later complimentary dinner -> admit re-checks under lock!
        var offer = scan(late, "Iris");
        assertThat(offer.path("result").asString()).isEqualTo("CAN_ADMIT_LATE");
        var laterDinner = session(180, 4, "RESERVATION_ONLY");
        reserve(laterDinner, iris);
        var blockedOnAdmit = admit(late, offer);
        assertThat(blockedOnAdmit.path("result").asString()).isEqualTo("CANNOT_ADMIT_LATE");
        assertThat(blockedOnAdmit.path("reason").asString()).isEqualTo("MEAL_LIMIT");
        assertThat(blockedOnAdmit.path("conflict").path("restaurantName").asString()).isNotBlank();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_entry WHERE session_id=?", Integer.class, late)).isZero();

        // Fresh scan also refuses with CANNOT_ADMIT_LATE + MEAL_LIMIT.
        var lateScan = scan(late, "Iris");
        assertThat(lateScan.path("result").asString()).isEqualTo("CANNOT_ADMIT_LATE");
        assertThat(lateScan.path("reason").asString()).isEqualTo("MEAL_LIMIT");

        // After the 30-minute cutoff, EXCEPTION admission is also hard-blocked by MEAL_LIMIT or OVERLAP.
        var joel = passenger("Joel");
        var exceptionSession = session(-40, 4, "RESERVATION_AND_WALK_IN");
        reserve(exceptionSession, joel);
        release(exceptionSession, attendee(exceptionSession, joel), UUID.randomUUID());
        var overlappingPaid = session(-35, 4, "WALK_IN_ONLY");
        jdbc.update("UPDATE restaurant SET price_type='PAID' WHERE id=(SELECT restaurant_id FROM dining_session WHERE id=?)", overlappingPaid);
        jdbc.update("UPDATE dining_session SET meal_period='LUNCH' WHERE id=?", overlappingPaid);
        assertThat(admit(overlappingPaid, scan(overlappingPaid, "Joel")).path("result").asString()).isEqualTo("ADMITTED");
        var blockedException = scan(exceptionSession, "Joel");
        assertThat(blockedException.path("result").asString()).isEqualTo("CANNOT_ADMIT");
        assertThat(blockedException.path("reason").asString()).isEqualTo("OVERLAP");
        assertThat(blockedException.path("conflict").path("kind").asString()).isEqualTo("ENTRY");
    }

    @Test
    void walkInEntryBlocksOverlappingReservationsAndWalkInsEvenInPaidOrOtherMealSessions() {
        var iris = passenger("Iris");
        var paidWalkIn = session(-10, 4, "WALK_IN_ONLY");
        jdbc.update("UPDATE restaurant SET price_type='PAID' WHERE id=(SELECT restaurant_id FROM dining_session WHERE id=?)", paidWalkIn);
        assertThat(admit(paidWalkIn, scan(paidWalkIn, "Iris")).path("result").asString()).isEqualTo("ADMITTED");

        // Overlapping session with a different meal period and PAID restaurant: walk-in and reservation both refused with OVERLAP.
        var overlappingPaid = session(5, 4, "RESERVATION_AND_WALK_IN");
        jdbc.update("UPDATE restaurant SET price_type='PAID' WHERE id=(SELECT restaurant_id FROM dining_session WHERE id=?)", overlappingPaid);
        jdbc.update("UPDATE dining_session SET meal_period='LUNCH' WHERE id=?", overlappingPaid);
        var walkInRefusal = scan(overlappingPaid, "Iris");
        assertThat(walkInRefusal.path("result").asString()).isEqualTo("CANNOT_ADMIT_WALK_IN");
        assertThat(walkInRefusal.path("reason").asString()).isEqualTo("OVERLAP");
        assertThat(walkInRefusal.path("conflict").path("kind").asString()).isEqualTo("ENTRY");

        var resRefusal = reservation(overlappingPaid, iris);
        assertThat(resRefusal.path("code").asString()).isEqualTo("DINING_LIMIT");
        assertThat(resRefusal.path("attendees").get(0).path("reason").asString()).isEqualTo("OVERLAP");

        // Same session booking after walk-in is refused with ALREADY_IN_SESSION.
        var sameSession = session(5, 4, "RESERVATION_AND_WALK_IN");
        var joel = passenger("Joel");
        assertThat(admit(sameSession, scan(sameSession, "Joel")).path("result").asString()).isEqualTo("ADMITTED");
        var duplicateRefusal = reservation(sameSession, joel);
        assertThat(duplicateRefusal.path("code").asString()).isEqualTo("DINING_LIMIT");
        assertThat(duplicateRefusal.path("attendees").get(0).path("reason").asString()).isEqualTo("ALREADY_IN_SESSION");

        // Non-overlapping later lunch session still succeeds.
        var nonOverlapping = session(180, 4, "RESERVATION_AND_WALK_IN");
        jdbc.update("UPDATE dining_session SET meal_period='LUNCH' WHERE id=?", nonOverlapping);
        assertThat(reservation(nonOverlapping, iris).path("id").isString()).isTrue();
    }
}
