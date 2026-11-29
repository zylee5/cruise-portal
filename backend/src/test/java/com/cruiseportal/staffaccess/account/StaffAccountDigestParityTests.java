package com.cruiseportal.staffaccess.account;

import static org.assertj.core.api.Assertions.assertThat;

import com.cruiseportal.staffaccess.account.StaffAccountService.ChangeIdentityCommand;
import com.cruiseportal.staffaccess.account.StaffAccountService.ChangeStatusCommand;
import com.cruiseportal.staffaccess.account.StaffAccountService.CreateCommand;
import com.cruiseportal.staffaccess.account.StaffAccountService.IssueRecoveryCommand;
import com.cruiseportal.staffaccess.account.StaffIdentityProtection.IdentityInput;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Proves typed domain account digests match pre-ARC-11 canonical JsonNode digests byte-for-byte. */
@SpringBootTest
class StaffAccountDigestParityTests {
    @Autowired
    private StaffAccountService service;

    @Autowired
    private StaffIdentityProtection protection;

    @Autowired
    private ObjectMapper mapper;

    @Test
    void typedCommandDigestsMatchLegacyCanonicalJsonDigests() {
        UUID mutationId = UUID.randomUUID();
        UUID requestId = UUID.randomUUID();

        var nationalId = new LinkedHashMap<String, Object>();
        nationalId.put("fullName", "Fictional Parity User");
        nationalId.put("dateOfBirth", "1990-01-01");
        nationalId.put("documentType", "NATIONAL_ID");
        nationalId.put("issuingCountry", "MY");
        nationalId.put("documentNumber", "NID-001");
        nationalId.put("expirationDate", null);

        var createBody = new LinkedHashMap<String, Object>();
        createBody.put("mutationId", mutationId.toString());
        createBody.put("identity", nationalId);
        createBody.put("identityVerified", true);
        createBody.put("duplicateJustification", "Verified different person");
        var createInput = new IdentityInput("Fictional Parity User", "1990-01-01", "NATIONAL_ID",
                "MY", "NID-001", null, true);
        assertThat(service.createDigest(new CreateCommand(mutationId, createInput, true,
                "Verified different person", false, requestId)))
                .isEqualTo(legacyDigest("POST", "/accounts", createBody));

        var editBody = new LinkedHashMap<String, Object>();
        editBody.put("mutationId", mutationId.toString());
        editBody.put("expectedRevision", 2L);
        editBody.put("confirmedStaffId", "STAFF-000010");
        editBody.put("identity", nationalId);
        assertThat(service.changeIdentityDigest("/accounts/STAFF-000010/identity",
                new ChangeIdentityCommand("STAFF-000010", mutationId, 2L, createInput, null, null,
                        "STAFF-000010", requestId)))
                .isEqualTo(legacyDigest("PUT", "/accounts/STAFF-000010/identity", editBody));

        var disableBody = new LinkedHashMap<String, Object>();
        disableBody.put("mutationId", mutationId.toString());
        disableBody.put("expectedRevision", 3L);
        disableBody.put("confirmedStaffId", "STAFF-000010");
        disableBody.put("state", "DISABLED");
        disableBody.put("reason", "Fictional leave");
        assertThat(service.changeStatusDigest("/accounts/STAFF-000010/status",
                new ChangeStatusCommand("STAFF-000010", mutationId, 3L, "STAFF-000010", "DISABLED",
                        Optional.of("Fictional leave"), null, false, false, requestId)))
                .isEqualTo(legacyDigest("POST", "/accounts/STAFF-000010/status", disableBody));

        var recoveryBody = Map.of("mutationId", mutationId.toString(), "expectedRevision", 4L,
                "confirmedStaffId", "STAFF-000010");
        assertThat(service.issueRecoveryDigest("/accounts/STAFF-000010/recovery",
                new IssueRecoveryCommand("STAFF-000010", mutationId, 4L, "STAFF-000010", false, requestId)))
                .isEqualTo(legacyDigest("POST", "/accounts/STAFF-000010/recovery", recoveryBody));
    }

    private byte[] legacyDigest(String method, String path, Map<String, ?> body) {
        JsonNode node = mapper.valueToTree(body);
        return protection.digest("mutation-v1", List.of(method, path, canonical(node)));
    }

    private static Object canonical(JsonNode node) {
        if (node.isObject()) {
            var object = new TreeMap<String, Object>();
            node.properties().forEach(entry -> object.put(entry.getKey(), canonical(entry.getValue())));
            return object;
        }
        if (node.isArray()) {
            var list = new ArrayList<Object>();
            node.forEach(value -> list.add(canonical(value)));
            return list;
        }
        if (node.isNull()) {
            return null;
        }
        if (node.isBoolean()) {
            return node.asBoolean();
        }
        return node.isNumber() ? node.asDecimal() : node.asString();
    }
}
