package com.cruiseportal.staffaccess.venue;

import static org.assertj.core.api.Assertions.assertThat;

import com.cruiseportal.staffaccess.account.StaffIdentityProtection;
import com.cruiseportal.staffaccess.venue.AssignmentService.AssignmentEntryInput;
import com.cruiseportal.staffaccess.venue.AssignmentService.ReplaceCommand;
import com.cruiseportal.staffaccess.venue.AssignmentService.SingleCommand;
import com.cruiseportal.staffaccess.venue.VenueRoleService.ChangeCommand;
import com.cruiseportal.staffaccess.venue.VenueRoleService.CreateCommand;
import com.cruiseportal.staffaccess.venue.VenueRoleService.DeleteCommand;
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

/** Proves typed domain role and assignment digests match pre-ARC-12 canonical JsonNode digests byte-for-byte. */
@SpringBootTest
class VenueDigestParityTests {
    @Autowired
    private VenueRoleService roles;

    @Autowired
    private AssignmentService assignments;

    @Autowired
    private StaffIdentityProtection protection;

    @Autowired
    private ObjectMapper mapper;

    @Test
    void typedRoleAndAssignmentDigestsMatchLegacyCanonicalJsonDigests() {
        UUID mutationId = UUID.randomUUID();
        UUID roleId = UUID.randomUUID();
        UUID venueId = UUID.randomUUID();
        UUID requestId = UUID.randomUUID();

        var createRoleBody = Map.of("mutationId", mutationId.toString(), "venueType", "RESTAURANT",
                "name", "Parity Host", "permissions", List.of("dining.sessions.manage", "dining.menus.manage"));
        assertThat(roles.createDigest(new CreateCommand(mutationId, "RESTAURANT", "Parity Host",
                List.of("dining.sessions.manage", "dining.menus.manage"), requestId)))
                .isEqualTo(legacyDigest("POST", "/roles", createRoleBody));

        var changeRoleBody = Map.of("mutationId", mutationId.toString(), "expectedRevision", 1L, "confirmed", true,
                "name", "Parity Host 2", "permissions", List.of("dining.menus.manage"), "impactToken", "abc123");
        assertThat(roles.changeDigest("/roles/" + roleId, new ChangeCommand(roleId, mutationId, 1L, true,
                "Parity Host 2", List.of("dining.menus.manage"), "abc123", requestId)))
                .isEqualTo(legacyDigest("PUT", "/roles/" + roleId, changeRoleBody));

        var deleteRoleBody = Map.of("mutationId", mutationId.toString(), "expectedRevision", 2L, "confirmed", true);
        assertThat(roles.deleteDigest("/roles/" + roleId + "/delete",
                new DeleteCommand(roleId, mutationId, 2L, true, requestId)))
                .isEqualTo(legacyDigest("POST", "/roles/" + roleId + "/delete", deleteRoleBody));

        var replaceBody = Map.of("mutationId", mutationId.toString(), "expectedAssignmentRevision", 3L,
                "assignments", List.of(Map.of("venueType", "RESTAURANT", "venueId", venueId.toString(),
                        "roleId", roleId.toString())));
        assertThat(assignments.replaceDigest("/accounts/STAFF-000010/assignments",
                new ReplaceCommand("STAFF-000010", mutationId, 3L,
                        List.of(new AssignmentEntryInput("RESTAURANT", venueId, roleId)), requestId)))
                .isEqualTo(legacyDigest("PUT", "/accounts/STAFF-000010/assignments", replaceBody));

        var singleNullRole = new LinkedHashMap<String, Object>();
        singleNullRole.put("mutationId", mutationId.toString());
        singleNullRole.put("expectedAssignmentRevision", 4L);
        singleNullRole.put("roleId", null);
        String singlePath = "/accounts/STAFF-000010/assignments/RESTAURANT/" + venueId;
        assertThat(assignments.singleDigest(singlePath,
                new SingleCommand("STAFF-000010", "RESTAURANT", venueId, mutationId, 4L, Optional.empty(), requestId)))
                .isEqualTo(legacyDigest("PUT", singlePath, singleNullRole));
    }

    private byte[] legacyDigest(String method, String path, Map<String, ?> body) {
        JsonNode node = mapper.valueToTree(body);
        return protection.digest("venue-mutation-v1", List.of(method, path, canonical(node)));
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
