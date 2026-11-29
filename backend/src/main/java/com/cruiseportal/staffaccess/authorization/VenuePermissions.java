package com.cruiseportal.staffaccess.authorization;

import com.cruiseportal.staffaccess.api.StaffAccess.VenueType;
import java.util.List;
import java.util.Map;

/** Catalog of approved Phase 1 venue permissions (F-08). Public within the staffaccess module only. */
public final class VenuePermissions {
    public static final Map<VenueType, List<String>> CATALOG = Map.of(
            VenueType.RESTAURANT, List.of("dining.reservations.access", "dining.attendance.scan",
                    "dining.menus.manage", "dining.sessions.manage", "dining.late-cancellation.exception"),
            VenueType.ACTIVITY_VENUE, List.of("activity.sessions.manage", "activity.attendance.operate",
                    "activity.actual-times.confirm", "activity.attendance.correct"));

    private VenuePermissions() {}
}
