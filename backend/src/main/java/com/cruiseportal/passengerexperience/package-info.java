/** Passenger Experience module. See TDD Section 2 for ownership. */
@org.springframework.modulith.ApplicationModule(
        displayName = "Passenger Experience",
        allowedDependencies = {"passenger::api", "dining::api"})
package com.cruiseportal.passengerexperience;
