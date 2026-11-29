package com.cruiseportal.activity.venue;

import com.cruiseportal.activity.venue.ActivityVenueRepository.ActivityVenue;
import com.cruiseportal.staffaccess.api.StaffAccess;
import java.util.List;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Authorized read of activity venues for staff role assignment administration (F-08). */
@Service
class ActivityVenueService {
    private final ActivityVenueRepository repository;
    private final StaffAccess access;

    ActivityVenueService(ActivityVenueRepository repository, StaffAccess access) {
        this.repository = repository;
        this.access = access;
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = AccessDeniedException.class)
    List<ActivityVenue> list() {
        access.requireAdministrativePermission(StaffAccess.ASSIGNMENT_PERMISSION);
        return repository.findAll();
    }
}
