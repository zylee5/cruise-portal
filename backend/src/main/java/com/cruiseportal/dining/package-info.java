/** Dining module. See TDD Section 2 for ownership. */
@org.springframework.modulith.ApplicationModule(
        displayName = "Dining",
        allowedDependencies = {"voyage::api", "passenger::api", "staffaccess::api", "payment::api", "notification::api", "audit::api"})
package com.cruiseportal.dining;
