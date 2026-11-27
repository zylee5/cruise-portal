package com.cruiseportal.dining;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.amazon.awssdk.auth.credentials.ProfileCredentialsProvider;
import software.amazon.awssdk.profiles.ProfileFile;

class MenuIdentityRotationTests {
    @TempDir Path directory;

    @Test
    void runningProviderReadsTheRenewedSession() throws Exception {
        Path session = directory.resolve("session.json");
        Path config = directory.resolve("config");
        Files.writeString(config, "[default]\ncredential_process = /bin/cat " + session + "\n");
        Instant firstExpiry = Instant.now().plusSeconds(3);
        Files.writeString(session, credentials("initial", firstExpiry));
        var profile = ProfileFile.builder().type(ProfileFile.Type.CONFIGURATION).content(config).build();
        try (var provider = ProfileCredentialsProvider.builder().profileFile(profile).profileName("default").build()) {
            assertThat(provider.resolveCredentials().accessKeyId()).isEqualTo("initial");
            Files.writeString(session, credentials("renewed", firstExpiry.plus(1, ChronoUnit.HOURS)));
            Thread.sleep(Math.max(0, firstExpiry.toEpochMilli() - System.currentTimeMillis() + 100));
            assertThat(provider.resolveCredentials().accessKeyId()).isEqualTo("renewed");
        }
    }

    private String credentials(String id, Instant expiry) {
        return """
                {"Version":1,"AccessKeyId":"%s","SecretAccessKey":"fixture","SessionToken":"fixture","Expiration":"%s"}
                """.formatted(id, expiry);
    }
}
