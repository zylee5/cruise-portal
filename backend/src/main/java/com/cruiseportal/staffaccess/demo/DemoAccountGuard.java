package com.cruiseportal.staffaccess.demo;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

/**
 * The cloud demo guard (F-10 contract, Decision 13). It protects the published demo accounts from changes that would
 * stop other visitors from using them. It is active only with DEMO_ACCOUNT_GUARD=on in the demo profile.
 * Public within the staffaccess module only.
 */
@Component
public class DemoAccountGuard {
    private static final Logger LOG = LoggerFactory.getLogger(DemoAccountGuard.class);
    private final boolean enabled;

    @Autowired
    public DemoAccountGuard(Environment environment, @Value("${staff.demo-account-guard:off}") String mode) {
        this(mode, environment.acceptsProfiles(Profiles.of("demo")));
    }

    public DemoAccountGuard(String mode, boolean demoProfile) {
        enabled = switch (mode) {
            case "off" -> false;
            case "on" -> {
                if (!demoProfile) {
                    throw new IllegalStateException("DEMO_ACCOUNT_GUARD=on is permitted only in the demo profile.");
                }
                LOG.info("The demo account guard is on. The published demo accounts refuse protected changes.");
                yield true;
            }
            default -> throw new IllegalStateException("Set DEMO_ACCOUNT_GUARD to on or off.");
        };
    }

    public boolean enabled() {
        return enabled;
    }
}
