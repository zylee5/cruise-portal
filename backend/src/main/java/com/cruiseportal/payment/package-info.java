/** Payment module. See TDD Section 2 for ownership. */
@org.springframework.modulith.ApplicationModule(
        displayName = "Payment",
        allowedDependencies = {"audit::api"})
package com.cruiseportal.payment;
