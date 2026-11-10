package com.cruiseportal.passenger.api;

import java.util.Optional;
import java.util.UUID;

public interface PassengerAccess {
    Optional<UUID> currentPassengerId();
    Optional<UUID> currentVoyageId();
}
