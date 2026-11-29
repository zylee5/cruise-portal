package com.cruiseportal.passenger.profile;

import com.cruiseportal.passenger.profile.PassengerAccessService.VoyageSummary;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Reads the signed-in passenger's voyage summary within the request transaction. */
@Service
class PassengerSummaryService {
    private final PassengerAccessService access;

    PassengerSummaryService(PassengerAccessService access) {
        this.access = access;
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = AccessDeniedException.class)
    VoyageSummary summary() {
        UUID passengerId = access.currentPassengerId().orElseThrow();
        return access.eligiblePassenger(passengerId).orElseThrow().summary();
    }
}
