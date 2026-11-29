package com.cruiseportal.passenger.profile;

import com.cruiseportal.passenger.api.PassengerAccess;
import com.cruiseportal.passenger.login.PassengerPinLookup;
import com.cruiseportal.voyage.api.VoyageDirectory;
import java.time.Period;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

/** Implements the Passenger module public API and resolves signed-in passenger state. Public within passenger only. */
@Service
public class PassengerAccessService implements PassengerAccess {
    public record Actor(UUID id, UUID voyageId) {}
    public record SignedIn(UUID id, UUID voyageId, VoyageSummary summary) {}
    public record VoyageSummary(String givenName, String surname, String bookingReference, String shipName, String voyageName,
            String startDate, String endDate, String shipTimezone, String cabinLabel) {}

    private final PassengerRepository repository;
    private final VoyageDirectory voyages;
    private final PassengerPinLookup pins;

    PassengerAccessService(PassengerRepository repository, VoyageDirectory voyages, PassengerPinLookup pins) {
        this.repository = repository;
        this.voyages = voyages;
        this.pins = pins;
    }

    @Override
    public Optional<UUID> currentPassengerId() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.isAuthenticated() && authentication.getPrincipal() instanceof Actor actor
                ? Optional.of(actor.id()) : Optional.empty();
    }

    @Override
    public Optional<UUID> currentVoyageId() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.isAuthenticated() && authentication.getPrincipal() instanceof Actor actor
                ? Optional.of(actor.voyageId()) : Optional.empty();
    }

    @Override
    public Optional<CardHolder> findByCard(String credential, UUID voyageId) {
        if (credential == null || credential.isEmpty() || credential.length() > 128
                || credential.chars().anyMatch(value -> value < 32 || value > 126)) {
            return Optional.empty();
        }
        return repository.findByCard(pins.cardHash(credential), voyageId).map(row -> {
            var person = eligibility(row);
            return new CardHolder(person.passengerId(), person.givenName(), person.surname(), !person.adult(),
                    row.participationActive());
        });
    }

    @Override
    public Optional<CardHolder> cardHolder(UUID passengerId, UUID voyageId) {
        return repository.findCardHolder(passengerId, voyageId).map(row -> {
            var person = eligibility(row);
            return new CardHolder(person.passengerId(), person.givenName(), person.surname(), !person.adult(),
                    row.participationActive());
        });
    }

    @Override
    public List<Eligibility> eligibility(List<UUID> passengerIds) {
        return repository.findByIds(passengerIds).stream().map(this::eligibility).toList();
    }

    @Override
    public List<GroupMember> groupMembers(UUID bookingGroupId) {
        return repository.findGroupMembers(bookingGroupId).stream()
                .map(row -> new GroupMember(eligibility(row), row.onboard())).toList();
    }

    public Optional<SignedIn> eligiblePassenger(UUID passengerId) {
        return repository.findActivePassenger(passengerId)
                .flatMap(passenger -> voyages.find(passenger.voyageId(), passenger.cabinId())
                        .filter(VoyageDirectory.Voyage::active)
                        .map(voyage -> new SignedIn(passengerId, passenger.voyageId(), new VoyageSummary(
                                passenger.givenName(), passenger.surname(), passenger.bookingReference(),
                                voyage.shipName(), voyage.voyageName(), voyage.startDate(), voyage.endDate(),
                                voyage.shipTimezone(), voyage.cabinLabel()))));
    }

    private Eligibility eligibility(PassengerRepository.PersonRow row) {
        var voyage = voyages.find(row.voyageId()).orElseThrow();
        boolean adult = Period.between(row.birthDate(), voyage.startDate()).getYears() >= 18;
        return new Eligibility(row.id(), row.bookingGroupId(), row.voyageId(), row.givenName(), row.surname(),
                adult, row.participationActive() && "ACTIVE".equals(voyage.status()));
    }
}
