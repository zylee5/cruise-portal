package com.cruiseportal.dining.menu.file;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** F-10.4: the cloud-only scan setting and the AWS S3 storage settings. */
@ExtendWith(OutputCaptureExtension.class)
class MenuDemoSettingsTests {
    private final ApplicationContextRunner context = new ApplicationContextRunner().withUserConfiguration(MenuScannerConfiguration.class);

    @Test
    void theScanIsOnByDefaultInEveryProfile() {
        context.run(started -> assertThat(started.getBean(MenuScanner.class)).isInstanceOf(ClamdMenuScanner.class));
        context.withInitializer(c -> c.getEnvironment().setActiveProfiles("demo"))
                .run(started -> assertThat(started.getBean(MenuScanner.class).skipsMalwareScan()).isFalse());
    }

    @Test
    void offStopsTheBackendOutsideTheDemoProfile() {
        context.withPropertyValues("dining.files.malware-scan=off").run(started -> assertThat(started).hasFailed());
        context.withPropertyValues("dining.files.malware-scan=off").withInitializer(c -> c.getEnvironment().setActiveProfiles("local"))
                .run(started -> assertThat(started).hasFailed());
        assertThatThrownBy(() -> MenuScannerConfiguration.select("off", false, "clamav", 3310))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("only in the demo profile");
    }

    @Test
    void offInTheDemoProfileSkipsOnlyClamavAndLogsOneWarning(CapturedOutput output) {
        context.withPropertyValues("dining.files.malware-scan=off").withInitializer(c -> c.getEnvironment().setActiveProfiles("demo"))
                .run(started -> {
                    var scanner = started.getBean(MenuScanner.class);
                    assertThat(scanner.skipsMalwareScan()).isTrue();
                    assertThat(scanner.scan(new byte[] {1, 2, 3})).isNull();
                });
        assertThat(output.getAll().split("The menu malware scan is disabled", -1)).hasSize(2);
    }

    @Test
    void anyOtherScanValueStopsTheBackend() {
        for (String value : new String[] {"OFF", "On", "", "false", "no"}) {
            assertThatThrownBy(() -> MenuScannerConfiguration.select(value, true, "clamav", 3310)).as(value)
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("on or off");
        }
    }

    @Test
    void storageNeedsARegionAndBothKeysOrNeither() throws Exception {
        assertThatThrownBy(() -> new S3MenuStorage("", "", "", "", "bucket")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new S3MenuStorage("", "ap-southeast-1", "key-only", "", "bucket")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new S3MenuStorage("", "ap-southeast-1", "", "secret-only", "bucket")).isInstanceOf(IllegalStateException.class);
        // Cloud: no endpoint and no keys. The client uses the standard AWS S3 endpoint and the server role.
        try (var cloud = new S3MenuStorage("", "ap-southeast-1", "", "", "bucket")) {
            assertThat(cloud).isNotNull();
        }
    }
}
