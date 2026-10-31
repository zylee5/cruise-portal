/** Notification module. See TDD Section 2 for ownership. */
@org.springframework.modulith.ApplicationModule(
        displayName = "Notification",
        allowedDependencies = {"passenger::api", "audit::api"})
package com.cruiseportal.notification;
