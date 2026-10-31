/** Dashboard module. See TDD Section 2 for ownership. */
@org.springframework.modulith.ApplicationModule(
        displayName = "Dashboard",
        allowedDependencies = {"voyage::api", "passenger::api", "dining::api", "activity::api"})
package com.cruiseportal.dashboard;
