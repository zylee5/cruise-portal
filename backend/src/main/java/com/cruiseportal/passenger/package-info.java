/** Passenger module. See TDD Section 2 for ownership. */
@org.springframework.modulith.ApplicationModule(
        displayName = "Passenger",
        allowedDependencies = {"voyage::api", "audit::api"})
package com.cruiseportal.passenger;
