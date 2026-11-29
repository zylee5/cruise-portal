package com.cruiseportal.staffaccess.portal;

/** Thrown when waiting to enter the global staff lock exceeds the configured timeout (ARC-10). */
final class StaffLockTimeoutException extends RuntimeException {
    StaffLockTimeoutException() {
        super("Staff lock wait exceeded limit");
    }
}
