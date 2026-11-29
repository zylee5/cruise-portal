package com.cruiseportal.staffaccess.api;

import java.util.List;
import java.util.UUID;

public interface StaffAccess {
    String ASSIGNMENT_PERMISSION = "staff.assignments.manage";

    enum VenueType { RESTAURANT, ACTIVITY_VENUE }
    record VenueRef(VenueType type, UUID venueId) {}

    /** Returns the display name. Identity decryption stays in Staff & Access. */
    String displayName(UUID accountId);

    /** Returns the staff ID for audit records of an action that a background job completes for the account. */
    String staffId(UUID accountId);

    StaffActor currentActor();
    boolean hasAdministrativePermission(String permission);
    List<UUID> venuesWithPermission(VenueType type, String permission);
    StaffActor requireAdministrativePermission(String permission);
    StaffActor requireVenuePermission(VenueRef venue, String permission);

    /** F-10 contract, Decision 13: true when the cloud demo guard refuses a menu file upload by the current actor. */
    boolean refuseDemoGuardedUpload(String targetId, UUID requestId);
}
