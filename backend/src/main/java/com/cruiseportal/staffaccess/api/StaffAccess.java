package com.cruiseportal.staffaccess.api;

import java.util.UUID;

public interface StaffAccess {
    enum VenueType { RESTAURANT, ACTIVITY_VENUE }
    record VenueRef(VenueType type, UUID venueId) {}

    StaffActor currentActor();
    StaffActor requireAdministrativePermission(String permission);
    StaffActor requireVenuePermission(VenueRef venue, String permission);
}
