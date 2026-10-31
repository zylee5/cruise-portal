/** Activity module. See TDD Section 2 for ownership. */
@org.springframework.modulith.ApplicationModule(
        displayName = "Activity",
        allowedDependencies = {"voyage::api", "passenger::api", "staffaccess::api", "payment::api", "notification::api", "audit::api"})
package com.cruiseportal.activity;
