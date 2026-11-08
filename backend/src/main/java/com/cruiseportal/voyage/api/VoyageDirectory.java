package com.cruiseportal.voyage.api;

import java.util.Optional;
import java.util.UUID;

public interface VoyageDirectory {
    record Voyage(String shipName, String voyageName, String startDate, String endDate, String shipTimezone,
            String cabinLabel, boolean active) {}

    Optional<Voyage> find(UUID voyageId, UUID cabinId);
}
