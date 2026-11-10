package com.cruiseportal.passenger.api;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PassengerAccess {
    record Eligibility(UUID passengerId, UUID bookingGroupId, UUID voyageId, String givenName, String surname,
            boolean adult, boolean eligible) {}

    List<Eligibility> eligibility(List<UUID> passengerIds);
    Optional<UUID> currentPassengerId();
    Optional<UUID> currentVoyageId();
}
