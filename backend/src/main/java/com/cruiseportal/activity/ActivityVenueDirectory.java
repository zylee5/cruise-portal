package com.cruiseportal.activity;

import com.cruiseportal.staffaccess.api.StaffAccess;
import com.cruiseportal.staffaccess.api.StaffVenueDirectory;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
class ActivityVenueDirectory implements StaffVenueDirectory {
    private final JdbcTemplate jdbc;
    private final StaffAccess access;

    ActivityVenueDirectory(JdbcTemplate jdbc, StaffAccess access) {
        this.jdbc = jdbc;
        this.access = access;
    }

    @Override
    public String path() {
        return "/activity/venues";
    }

    @Override
    public List<Venue> list() {
        access.requireAdministrativePermission(ASSIGNMENT_PERMISSION);
        return jdbc.query("SELECT id,name FROM activity_venue ORDER BY name,id",
                (rs, n) -> new Venue(rs.getObject(1, UUID.class), rs.getString(2)));
    }
}
