package com.cruiseportal.passenger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class PassengerPinLookup {
    private final SecretKeySpec key;

    PassengerPinLookup(@Value("${passenger.pin-lookup-key-file:${PASSENGER_PIN_LOOKUP_KEY_FILE:}}") String keyFile) {
        if (keyFile.isBlank()) {
            key = null;
            return;
        }
        try {
            byte[] bytes = Base64.getDecoder().decode(Files.readString(Path.of(keyFile)).strip());
            try {
                if (bytes.length != 32) {
                    throw new IllegalArgumentException("Invalid key length");
                }
                key = new SecretKeySpec(bytes, "HmacSHA256");
            } finally {
                Arrays.fill(bytes, (byte) 0);
            }
        } catch (IOException | IllegalArgumentException failure) {
            throw new IllegalStateException("Cannot load the passenger PIN lookup key");
        }
    }

    void requireKey() {
        if (key == null) {
            throw new IllegalStateException("Passenger PIN lookup key is not configured");
        }
    }

    byte[] cardHash(String credential) {
        return HexFormat.of().parseHex(lookup("cruise-card:" + credential));
    }

    String lookup(String pin) {
        requireKey();
        try {
            Mac mac = Mac.getInstance(key.getAlgorithm());
            mac.init(key);
            return HexFormat.of().formatHex(mac.doFinal(pin.getBytes(StandardCharsets.US_ASCII)));
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("Passenger PIN lookup is unavailable");
        }
    }
}
