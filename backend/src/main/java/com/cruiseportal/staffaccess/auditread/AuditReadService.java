package com.cruiseportal.staffaccess.auditread;

import com.cruiseportal.audit.api.AuditEventDetails;
import com.cruiseportal.audit.api.AuditPage;
import com.cruiseportal.audit.api.AuditQuery;
import com.cruiseportal.audit.api.AuditTrail;
import com.cruiseportal.staffaccess.api.StaffActor;
import com.cruiseportal.staffaccess.authorization.StaffAuthorization;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Authorized administrative audit-trail reads (F-05). Exception X2: delegates storage reads to {@link AuditTrail}.
 * Public within the staffaccess module until ARC-12 adds AuditReadController.
 */
@Service
public class AuditReadService {
    public sealed interface Outcome {
        record Page(AuditPage page) implements Outcome {}

        record Denied() implements Outcome {}

        record InvalidQuery() implements Outcome {}
    }

    private final StaffAuthorization authorization;
    private final AuditTrail audit;

    AuditReadService(StaffAuthorization authorization, AuditTrail audit) {
        this.authorization = authorization;
        this.audit = audit;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Outcome read(StaffActor actor, String beforeParam, String limitParam, UUID requestId) {
        if (!authorization.hasAdministrativePermission(actor, "audit.read")) {
            audit.append(new AuditEventDetails(Instant.now(), actor.accountId(), actor.staffId(), "AUDIT_READ",
                    "AUDIT_EVENTS", null, "DENIED", requestId, "ACCESS_DENIED"));
            return new Outcome.Denied();
        }
        UUID before;
        int limit;
        try {
            before = beforeParam == null ? null : UUID.fromString(beforeParam);
            limit = limitParam == null ? 20 : Integer.parseInt(limitParam);
        } catch (IllegalArgumentException invalid) {
            return new Outcome.InvalidQuery();
        }
        if (limit < 1 || limit > 100) {
            return new Outcome.InvalidQuery();
        }
        AuditPage page = audit.read(new AuditQuery(before, limit));
        audit.append(new AuditEventDetails(Instant.now(), actor.accountId(), actor.staffId(), "AUDIT_READ",
                "AUDIT_EVENTS", null, "SUCCESS", requestId, null));
        return new Outcome.Page(page);
    }
}
