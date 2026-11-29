package com.cruiseportal.passenger;

import static org.assertj.core.api.Assertions.assertThat;

import com.cruiseportal.passenger.login.PassengerPinLookup;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PassengerCardHashTests {
    @TempDir Path directory;

    @Test
    void cardHashIsHmacSha256OfAsciiDomainAndCredentialUsingExistingLookupKey() throws Exception {
        byte[] key = new byte[32];
        java.util.Arrays.fill(key, (byte) 42);
        var keyFile = directory.resolve("disposable.key");
        Files.writeString(keyFile, Base64.getEncoder().encodeToString(key));
        var lookup = new PassengerPinLookup(keyFile.toString());
        // A fresh fictional card value for each run. The repository holds no card-like literal.
        String credential = "CC-" + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 16).toUpperCase(java.util.Locale.ROOT);
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        assertThat(lookup.cardHash(credential)).containsExactly(mac.doFinal(("cruise-card:" + credential).getBytes(StandardCharsets.US_ASCII)));
        assertThat(lookup.cardHash(credential)).isNotEqualTo(mac.doFinal(credential.getBytes(StandardCharsets.US_ASCII)));
    }
}
