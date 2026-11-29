package com.cruiseportal.dining.menu.file;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

/** Selects the menu malware scanner (D-01-D-02 contract, Decision 9, cloud exception). */
@Configuration
public class MenuScannerConfiguration {
    private static final Logger LOG = LoggerFactory.getLogger(MenuScannerConfiguration.class);

    @Bean
    MenuScanner menuScanner(Environment environment, @Value("${dining.files.malware-scan:on}") String mode,
            @Value("${dining.files.scanner-host:clamav}") String host, @Value("${dining.files.scanner-port:3310}") int port) {
        return select(mode, environment.acceptsProfiles(Profiles.of("demo")), host, port);
    }

    public static MenuScanner select(String mode, boolean demoProfile, String host, int port) {
        switch (mode) {
            case "on" -> {
                return new ClamdMenuScanner(host, port);
            }
            case "off" -> {
                if (!demoProfile) {
                    throw new IllegalStateException("MENU_MALWARE_SCAN=off is permitted only in the demo profile.");
                }
                LOG.warn("The menu malware scan is disabled. Menu files that pass the other checks record the scan result SKIPPED.");
                return new SkippedMenuScanner();
            }
            default -> throw new IllegalStateException("Set MENU_MALWARE_SCAN to on or off.");
        }
    }

    /** Cloud only. The size, type, and parse checks still run. */
    static final class SkippedMenuScanner implements MenuScanner {
        @Override
        public String scan(byte[] content) {
            return null;
        }

        @Override
        public boolean skipsMalwareScan() {
            return true;
        }
    }
}
