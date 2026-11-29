package com.cruiseportal.activity.venue;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** JDBC queries for permanent activity venues. */
@Repository
class ActivityVenueRepository {
    record ActivityVenue(UUID id, String name) {}

    private final JdbcTemplate jdbc;

    ActivityVenueRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    List<ActivityVenue> findAll() {
        return jdbc.query("SELECT id, name FROM activity_venue ORDER BY name, id",
                (rs, n) -> new ActivityVenue(rs.getObject(1, UUID.class), rs.getString(2)));
    }
}
