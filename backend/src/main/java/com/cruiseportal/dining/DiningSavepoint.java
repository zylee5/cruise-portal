package com.cruiseportal.dining;

import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs a write inside the request transaction and rolls it back to a savepoint when it fails.
 * The request transaction then still commits the session renewal (assessment guarantees G1 and G2).
 */
@Component
public class DiningSavepoint {
    private final TransactionTemplate nested;

    public DiningSavepoint(PlatformTransactionManager manager) {
        nested = new TransactionTemplate(manager);
        nested.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
    }

    public <T> T run(Supplier<T> write) {
        // A NESTED template without a transaction would start and commit its own transaction.
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A dining write must join the request transaction.");
        }
        return nested.execute(status -> write.get());
    }
}
