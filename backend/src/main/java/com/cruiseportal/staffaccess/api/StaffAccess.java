package com.cruiseportal.staffaccess.api;

public interface StaffAccess {
    StaffActor currentActor();
    StaffActor requireAdministrativePermission(String permission);
}
