package com.cruiseportal.staffaccess.api;

import java.util.List;
import java.util.UUID;

public interface StaffAccess {
    enum VenueType { RESTAURANT, ACTIVITY_VENUE }
    record VenueRef(VenueType type, UUID venueId) {}

    StaffActor currentActor();
    boolean hasAdministrativePermission(String permission);
    List<UUID> venuesWithPermission(VenueType type, String permission);
    StaffActor requireAdministrativePermission(String permission);
    StaffActor requireVenuePermission(VenueRef venue, String permission);
}
