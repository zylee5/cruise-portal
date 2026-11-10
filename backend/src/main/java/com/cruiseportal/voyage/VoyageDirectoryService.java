package com.cruiseportal.voyage;

import com.cruiseportal.voyage.api.VoyageDirectory;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
class VoyageDirectoryService implements VoyageDirectory {
    private final JdbcTemplate jdbc;

    VoyageDirectoryService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<Schedule> list() {
        return jdbc.query("SELECT * FROM voyage_voyage ORDER BY start_date DESC,id", VoyageDirectoryService::schedule);
    }

    @Override
    public Optional<Schedule> find(UUID voyageId) {
        return jdbc.query("SELECT * FROM voyage_voyage WHERE id=?", VoyageDirectoryService::schedule, voyageId)
                .stream().findFirst();
    }

    private static Schedule schedule(ResultSet rs, int row) throws SQLException {
        return new Schedule(rs.getObject("id", UUID.class), rs.getString("name"), rs.getObject("start_date", LocalDate.class),
                rs.getObject("end_date", LocalDate.class), rs.getString("status"), rs.getString("ship_timezone"));
    }

    @Override
    public Optional<Voyage> find(UUID voyageId, UUID cabinId) {
        return jdbc.query("""
                SELECT s.name AS ship_name, v.name AS voyage_name, v.start_date, v.end_date,
                    v.ship_timezone, v.status, c.label AS cabin_label
                FROM voyage_voyage v
                JOIN voyage_ship s ON s.id = v.ship_id
                LEFT JOIN voyage_cabin c ON c.id = ? AND c.ship_id = s.id
                WHERE v.id = ?
                """, (rs, row) -> new Voyage(rs.getString("ship_name"), rs.getString("voyage_name"),
                    rs.getObject("start_date", LocalDate.class).toString(), rs.getObject("end_date", LocalDate.class).toString(),
                    rs.getString("ship_timezone"),
                    rs.getString("cabin_label"), "ACTIVE".equals(rs.getString("status"))), cabinId, voyageId)
                .stream().findFirst();
    }
}
