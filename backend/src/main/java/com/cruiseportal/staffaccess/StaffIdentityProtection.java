package com.cruiseportal.staffaccess;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Identity values never enter SQL parameters as plaintext. */
@Component
public class StaffIdentityProtection {
    record Encrypted(byte[] ciphertext, byte[] nonce) {}
    public static final String[] FIELDS = {"fullName", "dateOfBirth", "documentType", "issuingCountry", "documentNumber", "expirationDate"};
    private final byte[] encryptionKey;
    private final byte[] matchingKey;
    private final ObjectMapper mapper;
    private final ZoneId zone;
    private final Set<String> blocked;
    private final Map<Integer, String> folding = new HashMap<>();
    private final Set<String> countries = Set.of(Locale.getISOCountries());

    StaffIdentityProtection(ObjectMapper mapper,
            @Value("${STAFF_IDENTITY_ENCRYPTION_KEY_FILE}") String encryptionFile,
            @Value("${STAFF_IDENTITY_MATCHING_KEY_FILE}") String matchingFile,
            @Value("${STAFF_IDENTITY_ZONE}") String timezone) {
        this.mapper = mapper;
        try {
            encryptionKey = key(encryptionFile);
            matchingKey = key(matchingFile);
            if (MessageDigest.isEqual(encryptionKey, matchingKey)) {
                throw new IllegalArgumentException("Distinct keys required");
            }
            zone = ZoneId.of(timezone);
            byte[] list = resource("password-blocklist.txt");
            var source = mapper.readTree(resource("password-blocklist-source.json"));
            if (!java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(list))
                    .equals(source.get("sha256").asString())) {
                throw new IllegalArgumentException("Invalid blocklist");
            }
            blocked = new String(list, StandardCharsets.UTF_8).lines().collect(Collectors.toUnmodifiableSet());
            if (blocked.size() < 90000) {
                throw new IllegalArgumentException("Incomplete blocklist");
            }
            for (String line : new String(resource("case-fold.txt"), StandardCharsets.UTF_8).lines().toList()) {
                if (!line.startsWith("#") && !line.isBlank()) {
                    String[] pair = line.split(";");
                    String value = Arrays.stream(pair[1].split(",")).map(n -> new String(Character.toChars(Integer.parseInt(n, 16))))
                            .collect(Collectors.joining());
                    folding.put(Integer.parseInt(pair[0], 16), value);
                }
            }
        } catch (Exception invalid) {
            throw new IllegalStateException("Staff identity configuration is unavailable or invalid.");
        }
    }
    private static byte[] key(String path) throws Exception {
        byte[] bytes = Base64.getDecoder().decode(Files.readString(Path.of(path)).strip());
        if (bytes.length != 32) {
            throw new IllegalArgumentException("Invalid key configuration");
        }
        return bytes;
    }
    private static byte[] resource(String name) throws Exception {
        try (var stream = StaffIdentityProtection.class.getResourceAsStream("/staff/" + name)) {
            if (stream == null) {
                throw new IllegalArgumentException("Missing resource");
            }
            return stream.readAllBytes();
        }
    }
    LocalDate today() {
        return LocalDate.now(zone);
    }
    List<String> warnings(JsonNode identity) {
        return warnings(identity, today());
    }
    static List<String> warnings(JsonNode identity, LocalDate today) {
        return identity.path("documentType").asString().equals("PASSPORT")
                && !LocalDate.parse(identity.path("expirationDate").asString()).isAfter(today.plusMonths(3))
                ? List.of("PASSPORT_EXPIRING") : List.of();
    }
    private static final String GENERATED_CHARSET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
    private final SecureRandom passwordRandom = new SecureRandom();
    /** Generates a temporary password: 20 random characters in four hyphen-separated groups of five. */
    String generateTemporaryPassword() {
        while (true) {
            var value = new StringBuilder(23);
            for (int n = 0; n < 20; n++) {
                if (n > 0 && n % 5 == 0) {
                    value.append('-');
                }
                value.append(GENERATED_CHARSET.charAt(passwordRandom.nextInt(GENERATED_CHARSET.length())));
            }
            try {
                password(value.toString());
                return value.toString();
            } catch (IllegalArgumentException rejected) {
                // Generate another value. A rejected value is never returned.
            }
        }
    }
    public void password(String value) {
        if (value == null || value.codePointCount(0, value.length()) < 15
                || value.getBytes(StandardCharsets.UTF_8).length > 256 || blocked.contains(value)
                || value.codePoints().anyMatch(n -> n >= 0xD800 && n <= 0xDFFF)) {
            throw new IllegalArgumentException("password");
        }
    }
    JsonNode identity(JsonNode input) {
        if (input == null || !input.isObject()) {
            throw new IllegalArgumentException("identity");
        }
        var clean = mapper.createObjectNode();
        for (String field : FIELDS) {
            JsonNode value = input.get(field);
            if (field.equals("expirationDate") && (value == null || value.isNull())) {
                clean.putNull(field);
            } else if (value == null || !value.isString()
                    || value.asString().codePoints().anyMatch(n -> Character.isISOControl(n) || (n >= 0xD800 && n <= 0xDFFF))) {
                throw new IllegalArgumentException(field);
            } else {
                clean.put(field, value.asString());
            }
        }
        String name = clean.get("fullName").asString();
        String number = clean.get("documentNumber").asString();
        if (name.codePointCount(0, name.length()) > 200 || normalize(name, false).isEmpty()) {
            throw new IllegalArgumentException("fullName");
        }
        if (number.codePointCount(0, number.length()) > 64 || normalize(number, true).isEmpty()) {
            throw new IllegalArgumentException("documentNumber");
        }
        if (!Set.of("PASSPORT", "NATIONAL_ID").contains(clean.get("documentType").asString())) {
            throw new IllegalArgumentException("documentType");
        }
        if (!countries.contains(clean.get("issuingCountry").asString())) {
            throw new IllegalArgumentException("issuingCountry");
        }
        try {
            if (LocalDate.parse(clean.get("dateOfBirth").asString()).isAfter(today())) {
                throw new IllegalArgumentException("dateOfBirth");
            }
        } catch (java.time.DateTimeException invalid) {
            throw new IllegalArgumentException("dateOfBirth");
        }
        if (clean.get("expirationDate").isNull()) {
            if (clean.get("documentType").asString().equals("PASSPORT")) {
                throw new IllegalArgumentException("expirationDate");
            }
        } else {
            try {
                LocalDate.parse(clean.get("expirationDate").asString());
            } catch (java.time.DateTimeException invalid) {
                throw new IllegalArgumentException("expirationDate");
            }
        }
        return clean;
    }
    String normalize(String input, boolean document) {
        var folded = new StringBuilder();
        input.codePoints().forEach(n -> folded.append(folding.getOrDefault(n, new String(Character.toChars(n)))));
        String spaced = folded.toString().replaceAll("(?U)\\s+", document ? "" : " ");
        return document ? spaced.replace("-", "") : spaced.strip();
    }
    byte[] documentDigest(JsonNode identity) {
        return digest("document-v1", List.of(identity.get("documentType").asString(), identity.get("issuingCountry").asString(),
                normalize(identity.get("documentNumber").asString(), true)));
    }
    byte[] nameDigest(JsonNode identity) {
        return digest("name-birth-v1", List.of(normalize(identity.get("fullName").asString(), false), identity.get("dateOfBirth").asString()));
    }
    byte[] digest(String purpose, Object input) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(matchingKey, "HmacSHA256"));
            return mac.doFinal(mapper.writeValueAsBytes(List.of(purpose, input)));
        } catch (Exception invalid) {
            throw new IllegalStateException("Identity protection is unavailable.");
        }
    }
    Encrypted encrypt(UUID account, UUID version, JsonNode identity) {
        byte[] nonce = new byte[12];
        new SecureRandom().nextBytes(nonce);
        return new Encrypted(crypt(Cipher.ENCRYPT_MODE, account, version, nonce, mapper.writeValueAsBytes(identity)), nonce);
    }
    JsonNode decrypt(UUID account, UUID version, byte[] nonce, byte[] ciphertext) {
        return mapper.readTree(crypt(Cipher.DECRYPT_MODE, account, version, nonce, ciphertext));
    }
    private byte[] crypt(int mode, UUID account, UUID version, byte[] nonce, byte[] input) {
        try {
            var cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, new SecretKeySpec(encryptionKey, "AES"), new GCMParameterSpec(128, nonce));
            cipher.updateAAD(mapper.writeValueAsBytes(List.of(account.toString(), version.toString(), "v1")));
            return cipher.doFinal(input);
        } catch (Exception invalid) {
            throw new IllegalStateException("Protected identity data is unavailable.");
        }
    }
    List<Map<String, String>> countries() {
        return countries.stream().sorted().map(code -> Map.of("code", code, "name", Locale.of("", code).getDisplayCountry(Locale.ENGLISH)))
                .toList();
    }
}
