package com.cruiseportal.staffaccess;

import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs a staff write inside the request transaction and rolls it back to a savepoint when it fails.
 * The request transaction then still commits session renewal and required denial audits (guarantees G1, G2a).
 * Public within the staffaccess module only.
 */
@Component
public class StaffSavepoint {
    private final TransactionTemplate nested;

    StaffSavepoint(PlatformTransactionManager manager) {
        nested = new TransactionTemplate(manager);
        nested.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
    }

    public <T> T run(Supplier<T> write) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A staff write must join the request transaction.");
        }
        return nested.execute(status -> write.get());
    }
}
