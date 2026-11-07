package com.cruiseportal.staffaccess.api;

import java.util.List;
import java.util.UUID;

/** Registers a venue list with the staff HTTP security adapter. */
public interface StaffVenueDirectory {
    String ASSIGNMENT_PERMISSION = "staff.assignments.manage";

    record Venue(UUID id, String name) {}

    String path();
    List<Venue> list();
}
