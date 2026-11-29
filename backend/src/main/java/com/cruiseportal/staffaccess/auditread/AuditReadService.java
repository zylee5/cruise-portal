package com.cruiseportal.staffaccess.auditread;

import com.cruiseportal.audit.api.AuditEventDetails;
import com.cruiseportal.audit.api.AuditPage;
import com.cruiseportal.audit.api.AuditQuery;
import com.cruiseportal.audit.api.AuditTrail;
import com.cruiseportal.staffaccess.StaffProblem;
import com.cruiseportal.staffaccess.api.StaffActor;
import com.cruiseportal.staffaccess.authorization.StaffAuthorization;
import java.time.Instant;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Authorized administrative audit-trail reads (F-05).
 * Exception X2: delegates storage reads to {@link AuditTrail} without owning audit tables.
 */
@Service
class AuditReadService {
    private final StaffAuthorization authorization;
    private final AuditTrail audit;

    AuditReadService(StaffAuthorization authorization, AuditTrail audit) {
        this.authorization = authorization;
        this.audit = audit;
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {StaffProblem.class, AccessDeniedException.class})
    AuditPage read(String beforeParam, String limitParam, UUID requestId) {
        StaffActor actor = authorization.currentActor();
        if (!authorization.hasAdministrativePermission(actor, "audit.read")) {
            audit.append(new AuditEventDetails(Instant.now(), actor.accountId(), actor.staffId(), "AUDIT_READ",
                    "AUDIT_EVENTS", null, "DENIED", requestId, "ACCESS_DENIED"));
            throw StaffProblem.of(403, "ACCESS_DENIED");
        }
        UUID before;
        int limit;
        try {
            before = beforeParam == null ? null : UUID.fromString(beforeParam);
            limit = limitParam == null ? 20 : Integer.parseInt(limitParam);
        } catch (IllegalArgumentException invalid) {
            throw StaffProblem.invalidRequest();
        }
        if (limit < 1 || limit > 100) {
            throw StaffProblem.invalidRequest();
        }
        AuditPage page = audit.read(new AuditQuery(before, limit));
        audit.append(new AuditEventDetails(Instant.now(), actor.accountId(), actor.staffId(), "AUDIT_READ",
                "AUDIT_EVENTS", null, "SUCCESS", requestId, null));
        return page;
    }
}
