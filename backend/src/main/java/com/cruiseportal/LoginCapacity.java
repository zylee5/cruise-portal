package com.cruiseportal;

import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

/**
 * Portal-isolated concurrency budgets for Argon2id verification so bursts on one portal
 * cannot starve the other (F-05, F-09, SEC-09).
 */
@Component
public class LoginCapacity {
    private static final class Pool {
        private final Semaphore requests = new Semaphore(4);
        private final Semaphore verifications = new Semaphore(2, true);

        boolean tryAcquire() {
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

        void release() {
            verifications.release();
            requests.release();
        }
    }

    private final Pool staff = new Pool();
    private final Pool passenger = new Pool();

    public boolean tryAcquireStaff() {
        return staff.tryAcquire();
    }

    public void releaseStaff() {
        staff.release();
    }

    public boolean tryAcquirePassenger() {
        return passenger.tryAcquire();
    }

    public void releasePassenger() {
        passenger.release();
    }
}
