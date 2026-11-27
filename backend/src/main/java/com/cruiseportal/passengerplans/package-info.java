/** Passenger Plans module. See TDD Section 2 for ownership. */
@org.springframework.modulith.ApplicationModule(
        displayName = "Passenger Plans",
        allowedDependencies = {"passenger::api", "dining::api"})
package com.cruiseportal.passengerplans;
