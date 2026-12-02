package com.cruiseportal.dining.entry;

import com.cruiseportal.ApiError;
import com.cruiseportal.SessionActivity;
import com.cruiseportal.dining.DiningJson;
import com.cruiseportal.dining.entry.DiningEntryService.Admitted;
import com.cruiseportal.dining.entry.DiningEntryService.AlreadyRecorded;
import com.cruiseportal.dining.entry.DiningEntryService.CanAdmitException;
import com.cruiseportal.dining.entry.DiningEntryService.CanAdmitLate;
import com.cruiseportal.dining.entry.DiningEntryService.CanAdmitWalkIn;
import com.cruiseportal.dining.entry.DiningEntryService.CannotAdmit;
import com.cruiseportal.dining.entry.DiningEntryService.CannotAdmitLate;
import com.cruiseportal.dining.entry.DiningEntryService.CannotAdmitWalkIn;
import com.cruiseportal.dining.entry.DiningEntryService.CardNotRecognised;
import com.cruiseportal.dining.entry.DiningEntryService.CardNotValid;
import com.cruiseportal.dining.entry.DiningEntryService.Conflict;
import com.cruiseportal.dining.entry.DiningEntryService.EntryOutcome;
import com.cruiseportal.dining.entry.DiningEntryService.EntryPage;
import com.cruiseportal.dining.entry.DiningEntryService.Party;
import com.cruiseportal.dining.entry.DiningEntryService.Person;
import com.cruiseportal.dining.entry.DiningEntryService.ReleaseResult;
import com.cruiseportal.dining.entry.DiningEntryService.ScanClosed;
import com.cruiseportal.dining.entry.DiningEntryService.ScanNotOpen;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.annotation.JsonDeserialize;

@RestController
@RequestMapping(value = "/api/v1/staff/dining/sessions/{sessionId}/entry", produces = MediaType.APPLICATION_JSON_VALUE)
class DiningEntryController {
    record ScanDiningEntryRequest(
            @JsonDeserialize(using = DiningJson.LenientString.class) String credential) {}

    record AdmitDiningEntryRequest(
            @JsonDeserialize(using = DiningJson.StrictUuid.class) UUID scanId,
            @JsonDeserialize(using = DiningJson.StrictNullableString.class) String reason) {}

    record ReleaseDiningEntryRequest(
            @JsonDeserialize(using = DiningJson.StrictUuid.class) UUID mutationId,
            @JsonDeserialize(using = DiningJson.StrictUuid.class) UUID attendeeId) {}

    record PersonResponse(String givenName, String surname, boolean minor) {}

    record ManagerNameResponse(String givenName, String surname) {}

    record PartyMemberResponse(String givenName, String surname, boolean minor, String state) {}

    record PartyResponse(ManagerNameResponse manager, int size, long arrivedCount, List<PartyMemberResponse> people) {}

    record SessionHeaderResponse(UUID id, UUID restaurantId, String restaurantName, String priceType, String sessionDate,
            String mealPeriod, String localStart, String localEnd, String timezone, String startsAt, String endsAt,
            String admissionType, int seats) {}

    record EntryCountsResponse(int entries, int reservationEntries, int walkInEntries, int expected, int released,
            int seatsLeft) {}

    record WaitingItemResponse(UUID attendeeId, PersonResponse person, PartyResponse reservation) {}

    record ArrivedItemResponse(PersonResponse person, String recordedAt, String admission, Integer lateMinutes,
            String reason) {}

    record ReleasedItemResponse(UUID attendeeId, PersonResponse person, PartyResponse reservation, String releasedAt,
            String releasedByName) {}

    record DiningEntryPageResponse(SessionHeaderResponse session, String serverNow, String scanOpensAt,
            String graceEndsAt, String lateCutoffAt, String state, EntryCountsResponse counts,
            List<WaitingItemResponse> notArrived, List<ArrivedItemResponse> arrived,
            List<ReleasedItemResponse> released) {}

    record ConflictResponse(String restaurantName, String sessionDate, String localStart, String localEnd, String kind) {}

    sealed interface DiningEntryOutcomeResponse permits ScanClosedResponse, ScanNotOpenResponse,
            CardNotRecognisedResponse, CardNotValidResponse, AlreadyRecordedResponse, CannotAdmitResponse,
            CannotAdmitLateResponse, CanAdmitExceptionResponse, CanAdmitLateResponse, CannotAdmitWalkInResponse,
            CanAdmitWalkInResponse, AdmittedResponse {}

    record ScanClosedResponse(String result) implements DiningEntryOutcomeResponse {}

    record ScanNotOpenResponse(String result, String opensAt) implements DiningEntryOutcomeResponse {}

    record CardNotRecognisedResponse(String result) implements DiningEntryOutcomeResponse {}

    record CardNotValidResponse(String result, PersonResponse person) implements DiningEntryOutcomeResponse {}

    record AlreadyRecordedResponse(String result, PersonResponse person, String recordedAt, String recordedByName)
            implements DiningEntryOutcomeResponse {}

    record CannotAdmitResponse(String result, PersonResponse person, PartyResponse reservation, String releasedAt,
            String reason, ConflictResponse conflict) implements DiningEntryOutcomeResponse {}

    record CannotAdmitLateResponse(String result, PersonResponse person, PartyResponse reservation, String releasedAt,
            String reason, ConflictResponse conflict) implements DiningEntryOutcomeResponse {}

    record CanAdmitExceptionResponse(String result, PersonResponse person, PartyResponse reservation, String releasedAt,
            int seatsLeft, boolean placeHeld, UUID scanId) implements DiningEntryOutcomeResponse {}

    record CanAdmitLateResponse(String result, PersonResponse person, PartyResponse reservation, String releasedAt,
            int seatsLeft, UUID scanId) implements DiningEntryOutcomeResponse {}

    record CannotAdmitWalkInResponse(String result, PersonResponse person, String reason, ConflictResponse conflict)
            implements DiningEntryOutcomeResponse {}

    record CanAdmitWalkInResponse(String result, PersonResponse person, int seatsLeft, boolean mealLimitApplies,
            UUID scanId) implements DiningEntryOutcomeResponse {}

    record AdmittedResponse(String result, PersonResponse person, String admission, Integer lateMinutes,
            boolean placeWasReleased, boolean mealLimitApplies, PartyResponse reservation, int seatsLeft,
            String recordedAt) implements DiningEntryOutcomeResponse {}

    record ReleasePlaceResponse(String name, String releasedAt) {}

    private final DiningEntryService service;

    DiningEntryController(DiningEntryService service) {
        this.service = service;
    }

    @GetMapping
    @SessionActivity(SessionActivity.Kind.RENEWS)
    DiningEntryPageResponse page(@PathVariable UUID sessionId) {
        return toPageResponse(service.page(sessionId));
    }

    @PostMapping("/scan")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    DiningEntryOutcomeResponse scan(@PathVariable UUID sessionId, @RequestBody ScanDiningEntryRequest request,
            HttpServletRequest http) {
        return toOutcomeResponse(service.scan(sessionId, request.credential(), requestId(http)));
    }

    @PostMapping("/admit")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    DiningEntryOutcomeResponse admit(@PathVariable UUID sessionId, @RequestBody AdmitDiningEntryRequest request,
            HttpServletRequest http) {
        return toOutcomeResponse(service.admit(sessionId, request.scanId(), request.reason(), requestId(http)));
    }

    @PostMapping("/release")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    ReleasePlaceResponse release(@PathVariable UUID sessionId, @RequestBody ReleaseDiningEntryRequest request,
            HttpServletRequest http) {
        return toReleaseResponse(service.release(sessionId, request.mutationId(), request.attendeeId(), requestId(http)));
    }

    static DiningEntryPageResponse toPageResponse(EntryPage source) {
        var header = source.session();
        var counts = source.counts();
        return new DiningEntryPageResponse(
                new SessionHeaderResponse(header.id(), header.restaurantId(), header.restaurantName(), header.priceType(),
                        header.sessionDate(), header.mealPeriod(), header.localStart(), header.localEnd(),
                        header.timezone(), header.startsAt(), header.endsAt(), header.admissionType(), header.seats()),
                source.serverNow(), source.scanOpensAt(), source.graceEndsAt(), source.lateCutoffAt(), source.state(),
                new EntryCountsResponse(counts.entries(), counts.reservationEntries(), counts.walkInEntries(),
                        counts.expected(), counts.released(), counts.seatsLeft()),
                source.notArrived().stream().map(item -> new WaitingItemResponse(
                        item.attendeeId(), toPerson(item.person()), toParty(item.reservation()))).toList(),
                source.arrived().stream().map(item -> new ArrivedItemResponse(
                        toPerson(item.person()), item.recordedAt(), item.admission(), item.lateMinutes(), item.reason())).toList(),
                source.released().stream().map(item -> new ReleasedItemResponse(
                        item.attendeeId(), toPerson(item.person()), toParty(item.reservation()),
                        item.releasedAt(), item.releasedByName())).toList());
    }

    static DiningEntryOutcomeResponse toOutcomeResponse(EntryOutcome source) {
        return switch (source) {
            case ScanClosed ignored -> new ScanClosedResponse("SCAN_CLOSED");
            case ScanNotOpen outcome -> new ScanNotOpenResponse("SCAN_NOT_OPEN", outcome.opensAt());
            case CardNotRecognised ignored -> new CardNotRecognisedResponse("CARD_NOT_RECOGNISED");
            case CardNotValid outcome -> new CardNotValidResponse("CARD_NOT_VALID", toPerson(outcome.person()));
            case AlreadyRecorded outcome -> new AlreadyRecordedResponse("ALREADY_RECORDED",
                    toPerson(outcome.person()), outcome.recordedAt(), outcome.recordedByName());
            case CannotAdmit outcome -> new CannotAdmitResponse("CANNOT_ADMIT",
                    toPerson(outcome.person()), toParty(outcome.reservation()), outcome.releasedAt(),
                    outcome.reason(), toConflict(outcome.conflict()));
            case CannotAdmitLate outcome -> new CannotAdmitLateResponse("CANNOT_ADMIT_LATE",
                    toPerson(outcome.person()), toParty(outcome.reservation()), outcome.releasedAt(),
                    outcome.reason(), toConflict(outcome.conflict()));
            case CanAdmitException outcome -> new CanAdmitExceptionResponse("CAN_ADMIT_EXCEPTION",
                    toPerson(outcome.person()), toParty(outcome.reservation()), outcome.releasedAt(),
                    outcome.seatsLeft(), outcome.placeHeld(), outcome.scanId());
            case CanAdmitLate outcome -> new CanAdmitLateResponse("CAN_ADMIT_LATE",
                    toPerson(outcome.person()), toParty(outcome.reservation()), outcome.releasedAt(),
                    outcome.seatsLeft(), outcome.scanId());
            case CannotAdmitWalkIn outcome -> new CannotAdmitWalkInResponse("CANNOT_ADMIT_WALK_IN",
                    toPerson(outcome.person()), outcome.reason(), toConflict(outcome.conflict()));
            case CanAdmitWalkIn outcome -> new CanAdmitWalkInResponse("CAN_ADMIT_WALK_IN",
                    toPerson(outcome.person()), outcome.seatsLeft(), outcome.mealLimitApplies(), outcome.scanId());
            case Admitted outcome -> new AdmittedResponse("ADMITTED",
                    toPerson(outcome.person()), outcome.admission(), outcome.lateMinutes(),
                    outcome.placeWasReleased(), outcome.mealLimitApplies(),
                    toParty(outcome.reservation()), outcome.seatsLeft(), outcome.recordedAt());
        };
    }

    static ReleasePlaceResponse toReleaseResponse(ReleaseResult source) {
        return new ReleasePlaceResponse(source.name(), source.releasedAt());
    }

    private static PersonResponse toPerson(Person source) {
        return source == null ? null : new PersonResponse(source.givenName(), source.surname(), source.minor());
    }

    private static PartyResponse toParty(Party source) {
        return source == null ? null : new PartyResponse(
                new ManagerNameResponse(source.manager().givenName(), source.manager().surname()),
                source.size(), source.arrivedCount(),
                source.people().stream().map(member -> new PartyMemberResponse(
                        member.givenName(), member.surname(), member.minor(), member.state())).toList());
    }

    private static ConflictResponse toConflict(Conflict source) {
        return source == null ? null : new ConflictResponse(source.restaurantName(), source.sessionDate(),
                source.localStart(), source.localEnd(), source.kind());
    }

    private static UUID requestId(HttpServletRequest request) {
        Object value = request.getAttribute(ApiError.REQUEST_ID_ATTRIBUTE);
        return value instanceof UUID id ? id : UUID.randomUUID();
    }
}
