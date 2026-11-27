package com.cruiseportal;

import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

/** Admit short bursts before either portal opens a database transaction. */
@Component
public class LoginCapacity {
    private final Semaphore requests = new Semaphore(4);
    private final Semaphore verifications = new Semaphore(2, true);

    public boolean tryAcquire() {
        if (!requests.tryAcquire()) {
            return false;
        }
        try {
            if (verifications.tryAcquire(2, TimeUnit.SECONDS)) {
                return true;
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        requests.release();
        return false;
    }

    public void release() {
        verifications.release();
        requests.release();
    }
}
