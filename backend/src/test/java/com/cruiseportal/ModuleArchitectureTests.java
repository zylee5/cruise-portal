package com.cruiseportal;

import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;

import static org.assertj.core.api.Assertions.assertThat;

class ModuleArchitectureTests {
    @Test
    void exactlyTheTenApprovedModulesExistAndRespectTheirBoundaries() {
        var modules = ApplicationModules.of(CruisePortalApplication.class);
        assertThat(modules.stream().map(module -> module.getIdentifier().toString()).collect(Collectors.toSet()))
                .isEqualTo(Set.of("voyage", "passenger", "staffaccess", "dining", "activity",
                        "notification", "payment", "passengerexperience", "dashboard", "audit"));
        modules.verify();
    }
}
