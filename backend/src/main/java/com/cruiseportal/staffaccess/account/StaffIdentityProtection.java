package com.cruiseportal.staffaccess.account;

import com.cruiseportal.staffaccess.StaffProblem;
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

/**
 * Staff identity encryption, validation, normalization, password policy, and HMAC digests (F-06).
 * Identity values never enter SQL parameters as plaintext. Public within the staffaccess module only.
 */
@Component
public class StaffIdentityProtection {
    public record Encrypted(byte[] ciphertext, byte[] nonce) {}

    public record IdentityInput(String fullName, String dateOfBirth, String documentType,
            String issuingCountry, String documentNumber, String expirationDate, boolean expirationDatePresent) {}

    public record ProtectedIdentity(String fullName, String dateOfBirth, String documentType,
            String issuingCountry, String documentNumber, String expirationDate, String duplicateJustification) {
        public ProtectedIdentity withDuplicateJustification(String justification) {
            return new ProtectedIdentity(fullName, dateOfBirth, documentType, issuingCountry, documentNumber,
                    expirationDate, justification);
        }

        public boolean sameFieldsAs(ProtectedIdentity other) {
            return other != null
                    && java.util.Objects.equals(fullName, other.fullName)
                    && java.util.Objects.equals(dateOfBirth, other.dateOfBirth)
                    && java.util.Objects.equals(documentType, other.documentType)
                    && java.util.Objects.equals(issuingCountry, other.issuingCountry)
                    && java.util.Objects.equals(documentNumber, other.documentNumber)
                    && java.util.Objects.equals(expirationDate, other.expirationDate);
        }

        public String fieldValue(String field) {
            return switch (field) {
                case "fullName" -> fullName;
                case "dateOfBirth" -> dateOfBirth;
                case "documentType" -> documentType;
                case "issuingCountry" -> issuingCountry;
                case "documentNumber" -> documentNumber;
                case "expirationDate" -> expirationDate;
                default -> throw new IllegalArgumentException("Unknown identity field");
            };
        }
    }

    public record CountryOption(String code, String name) {}

    public static final String[] FIELDS = {"fullName", "dateOfBirth", "documentType", "issuingCountry",
            "documentNumber", "expirationDate"};
    private static final String GENERATED_CHARSET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";

    private final byte[] encryptionKey;
    private final byte[] matchingKey;
    private final ObjectMapper mapper;
    private final ZoneId zone;
    private final Set<String> blocked;
    private final Map<Integer, String> folding = new HashMap<>();
    private final Set<String> countries = Set.of(Locale.getISOCountries());
    private final SecureRandom passwordRandom = new SecureRandom();

    public StaffIdentityProtection(ObjectMapper mapper,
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
                    String value = Arrays.stream(pair[1].split(","))
                            .map(n -> new String(Character.toChars(Integer.parseInt(n, 16))))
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

    public LocalDate today() {
        return LocalDate.now(zone);
    }

    public List<String> warnings(ProtectedIdentity identity) {
        return warnings(identity, today());
    }

    public static List<String> warnings(ProtectedIdentity identity, LocalDate today) {
        return "PASSPORT".equals(identity.documentType()) && identity.expirationDate() != null
                && !LocalDate.parse(identity.expirationDate()).isAfter(today.plusMonths(3))
                ? List.of("PASSPORT_EXPIRING") : List.of();
    }

    /** Attention reasons apply to pending and active accounts only. A null expiration date never counts. */
    public static List<String> attention(String state, boolean temporaryExpired, String expirationDate, LocalDate today) {
        var reasons = new java.util.ArrayList<String>();
        if (!"ACTIVE".equals(state) && !"PENDING_ACTIVATION".equals(state)) {
            return reasons;
        }
        if (temporaryExpired) {
            reasons.add("TEMPORARY_PASSWORD_EXPIRED");
        }
        if (expirationDate != null) {
            LocalDate expires = LocalDate.parse(expirationDate);
            if (expires.isBefore(today)) {
                reasons.add("DOCUMENT_EXPIRED");
            } else if (!expires.isAfter(today.plusMonths(3))) {
                reasons.add("DOCUMENT_EXPIRING");
            }
        }
        return reasons;
    }

    /** Generates a temporary password: 20 random characters in four hyphen-separated groups of five. */
    public String generateTemporaryPassword() {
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

    public ProtectedIdentity validateIdentity(IdentityInput input) {
        if (input == null) {
            throw StaffProblem.invalidField("identity");
        }
        checkSafeString(input.fullName(), "fullName", false);
        checkSafeString(input.dateOfBirth(), "dateOfBirth", false);
        checkSafeString(input.documentType(), "documentType", false);
        checkSafeString(input.issuingCountry(), "issuingCountry", false);
        checkSafeString(input.documentNumber(), "documentNumber", false);
        checkSafeString(input.expirationDate(), "expirationDate", true);

        if (input.fullName().codePointCount(0, input.fullName().length()) > 200
                || normalize(input.fullName(), false).isEmpty()) {
            throw StaffProblem.invalidField("identity.fullName");
        }
        if (input.documentNumber().codePointCount(0, input.documentNumber().length()) > 64
                || normalize(input.documentNumber(), true).isEmpty()) {
            throw StaffProblem.invalidField("identity.documentNumber");
        }
        if (!Set.of("PASSPORT", "NATIONAL_ID").contains(input.documentType())) {
            throw StaffProblem.invalidField("identity.documentType");
        }
        if (!countries.contains(input.issuingCountry())) {
            throw StaffProblem.invalidField("identity.issuingCountry");
        }
        try {
            if (LocalDate.parse(input.dateOfBirth()).isAfter(today())) {
                throw StaffProblem.invalidField("identity.dateOfBirth");
            }
        } catch (java.time.DateTimeException invalid) {
            throw StaffProblem.invalidField("identity.dateOfBirth");
        }
        if (input.expirationDate() == null) {
            if ("PASSPORT".equals(input.documentType())) {
                throw StaffProblem.invalidField("identity.expirationDate");
            }
        } else {
            try {
                LocalDate.parse(input.expirationDate());
            } catch (java.time.DateTimeException invalid) {
                throw StaffProblem.invalidField("identity.expirationDate");
            }
        }
        return new ProtectedIdentity(input.fullName(), input.dateOfBirth(), input.documentType(),
                input.issuingCountry(), input.documentNumber(), input.expirationDate(), null);
    }

    private static void checkSafeString(String value, String field, boolean nullable) {
        if (value == null) {
            if (!nullable) {
                throw StaffProblem.invalidField("identity." + field);
            }
            return;
        }
        if (value.codePoints().anyMatch(n -> Character.isISOControl(n) || (n >= 0xD800 && n <= 0xDFFF))) {
            throw StaffProblem.invalidField("identity." + field);
        }
    }

    public String normalize(String input, boolean document) {
        var folded = new StringBuilder();
        input.codePoints().forEach(n -> folded.append(folding.getOrDefault(n, new String(Character.toChars(n)))));
        String spaced = folded.toString().replaceAll("(?U)\\s+", document ? "" : " ");
        return document ? spaced.replace("-", "") : spaced.strip();
    }

    public byte[] documentDigest(ProtectedIdentity identity) {
        return digest("document-v1", List.of(identity.documentType(), identity.issuingCountry(),
                normalize(identity.documentNumber(), true)));
    }

    public byte[] nameDigest(ProtectedIdentity identity) {
        return digest("name-birth-v1", List.of(normalize(identity.fullName(), false), identity.dateOfBirth()));
    }

    public byte[] digest(String purpose, Object input) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(matchingKey, "HmacSHA256"));
            return mac.doFinal(mapper.writeValueAsBytes(List.of(purpose, input)));
        } catch (Exception invalid) {
            throw new IllegalStateException("Identity protection is unavailable.");
        }
    }

    public Encrypted encrypt(UUID account, UUID version, ProtectedIdentity identity) {
        var payload = mapper.createObjectNode();
        payload.put("fullName", identity.fullName());
        payload.put("dateOfBirth", identity.dateOfBirth());
        payload.put("documentType", identity.documentType());
        payload.put("issuingCountry", identity.issuingCountry());
        payload.put("documentNumber", identity.documentNumber());
        if (identity.expirationDate() == null) {
            payload.putNull("expirationDate");
        } else {
            payload.put("expirationDate", identity.expirationDate());
        }
        if (identity.duplicateJustification() != null) {
            payload.put("duplicateJustification", identity.duplicateJustification());
        }
        byte[] nonce = new byte[12];
        new SecureRandom().nextBytes(nonce);
        return new Encrypted(crypt(Cipher.ENCRYPT_MODE, account, version, nonce, mapper.writeValueAsBytes(payload)), nonce);
    }

    public ProtectedIdentity decrypt(UUID account, UUID version, byte[] nonce, byte[] ciphertext) {
        JsonNode node = mapper.readTree(crypt(Cipher.DECRYPT_MODE, account, version, nonce, ciphertext));
        return new ProtectedIdentity(
                nullableText(node, "fullName"),
                nullableText(node, "dateOfBirth"),
                nullableText(node, "documentType"),
                nullableText(node, "issuingCountry"),
                nullableText(node, "documentNumber"),
                nullableText(node, "expirationDate"),
                nullableText(node, "duplicateJustification"));
    }

    private static String nullableText(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isString() ? value.asString() : null;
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

    public List<CountryOption> countries() {
        return countries.stream().sorted()
                .map(code -> new CountryOption(code, Locale.of("", code).getDisplayCountry(Locale.ENGLISH)))
                .toList();
    }
}
