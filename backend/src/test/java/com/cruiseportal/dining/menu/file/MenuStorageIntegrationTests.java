package com.cruiseportal.dining.menu.file;

import static org.assertj.core.api.Assertions.assertThat;

import com.cruiseportal.dining.MenuSampleWriter;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(named = "MENU_STORAGE_ENDPOINT", matches = ".+")
class MenuStorageIntegrationTests {
    @Test
    void pinnedS3ServiceCreatesPrivateBucketIdempotentlyAndStoresBytes() throws Exception {
        String endpoint = System.getenv("MENU_STORAGE_ENDPOINT");
        String access = System.getenv("MENU_STORAGE_ACCESS_KEY");
        String secret = System.getenv("MENU_STORAGE_SECRET_KEY");
        try (var storage = new S3MenuStorage(endpoint, "us-east-1", access, secret, "cruise-menu-files");
                var second = new S3MenuStorage(endpoint, "us-east-1", access, secret, "cruise-menu-files");
                var http = HttpClient.newHttpClient()) {
            for (byte[] bytes : java.util.List.of("Fictional private object".getBytes(StandardCharsets.UTF_8), new byte[] {1, 2, 3}, new byte[] {0, (byte) 255, 127, 0})) {
                String key = UUID.randomUUID().toString();
                storage.put(key, bytes);
                assertThat(second.get(key)).isEqualTo(bytes);
                var anonymous = http.send(HttpRequest.newBuilder(URI.create(endpoint + "/cruise-menu-files/" + key)).GET().build(), HttpResponse.BodyHandlers.discarding());
                assertThat(anonymous.statusCode()).isEqualTo(403);
                storage.delete(key);
            }
        }
    }

    @Test
    void pinnedClamavServiceScansCleanAndEicarStreams() throws Exception {
        var scanner = new ClamdMenuScanner(System.getenv("MENU_SCANNER_HOST"), 3310);
        String result = "SCAN_UNAVAILABLE";
        for (int i = 0; i < 60 && result != null; i++) {
            result = scanner.scan("Fictional clean menu".getBytes(StandardCharsets.US_ASCII));
            if (result != null) {
                Thread.sleep(1000);
            }
        }
        assertThat(result).isNull();
        String eicar = "X5O!P%@AP[4" + "\\PZX54(P^)7CC)7}$" + "EICAR-STANDARD-ANTIVIRUS-TEST-FILE!$H+H*";
        assertThat(scanner.scan(eicar.getBytes(StandardCharsets.US_ASCII))).isEqualTo("MALWARE_FOUND");
        // The manual sample: ClamAV runs before PDF parsing and catches EICAR; without ClamAV, /EmbeddedFiles fails Layer 1 checks.
        var samples = java.nio.file.Files.createTempDirectory("menu-samples");
        MenuSampleWriter.main(new String[] {samples.toString()});
        byte[] attachment = java.nio.file.Files.readAllBytes(samples.resolve("menu-malware.pdf"));
        assertThat(MenuFileChecks.check(attachment, bytes -> null).failure()).isEqualTo("UNREADABLE");
        assertThat(MenuFileChecks.check(attachment, scanner).failure()).isEqualTo("MALWARE_FOUND");
    }
}
