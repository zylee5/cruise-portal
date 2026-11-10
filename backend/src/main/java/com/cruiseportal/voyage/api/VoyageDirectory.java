package com.cruiseportal.voyage.api;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface VoyageDirectory {
    record Voyage(String shipName, String voyageName, String startDate, String endDate, String shipTimezone,
            String cabinLabel, boolean active) {}

    record Schedule(UUID id, String name, LocalDate startDate, LocalDate endDate, String status, String shipTimezone) {}

    Optional<Voyage> find(UUID voyageId, UUID cabinId);
    List<Schedule> list();
    Optional<Schedule> find(UUID voyageId);
}
