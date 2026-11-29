package com.cruiseportal.passenger.profile;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** SQL for passenger records, booking groups, active cabins, and cruise cards. */
@Repository
class PassengerRepository {
    record SummaryRow(String givenName, String surname, String bookingReference, UUID voyageId, UUID cabinId) {}
    record PersonRow(UUID id, UUID bookingGroupId, UUID voyageId, String givenName, String surname, LocalDate birthDate,
            boolean participationActive, boolean onboard) {}

    private final JdbcTemplate jdbc;

    PassengerRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    Optional<SummaryRow> findActivePassenger(UUID passengerId) {
        return jdbc.query("""
                SELECT p.given_name, p.surname, g.booking_reference, g.voyage_id, a.cabin_id
                FROM passenger_passenger p
                JOIN passenger_booking_group g ON g.id = p.booking_group_id
                LEFT JOIN passenger_cabin_assignment a ON a.passenger_id = p.id AND a.ended_at IS NULL
                WHERE p.id = ? AND p.participation_active
                """, (rs, row) -> new SummaryRow(rs.getString("given_name"), rs.getString("surname"),
                        rs.getString("booking_reference"), rs.getObject("voyage_id", UUID.class),
                        rs.getObject("cabin_id", UUID.class)), passengerId)
                .stream().findFirst();
    }

    Optional<PersonRow> findByCard(byte[] cardHash, UUID voyageId) {
        return jdbc.query("""
                SELECT p.*, g.voyage_id FROM passenger_cruise_card c
                JOIN passenger_passenger p ON p.id = c.passenger_id
                JOIN passenger_booking_group g ON g.id = p.booking_group_id
                WHERE c.credential_hash = ? AND c.revoked_at IS NULL AND g.voyage_id = ?
                """, PassengerRepository::personRow, cardHash, voyageId).stream().findFirst();
    }

    Optional<PersonRow> findCardHolder(UUID passengerId, UUID voyageId) {
        return jdbc.query("""
                SELECT p.*, g.voyage_id FROM passenger_passenger p
                JOIN passenger_booking_group g ON g.id = p.booking_group_id
                WHERE p.id = ? AND g.voyage_id = ?
                """, PassengerRepository::personRow, passengerId, voyageId).stream().findFirst();
    }

    List<PersonRow> findByIds(List<UUID> passengerIds) {
        return passengerIds.stream().distinct().flatMap(id -> jdbc.query("""
                SELECT p.*, g.voyage_id FROM passenger_passenger p
                JOIN passenger_booking_group g ON g.id = p.booking_group_id WHERE p.id = ?
                """, PassengerRepository::personRow, id).stream()).toList();
    }

    List<PersonRow> findGroupMembers(UUID bookingGroupId) {
        return jdbc.query("""
                SELECT p.*, g.voyage_id FROM passenger_passenger p
                JOIN passenger_booking_group g ON g.id = p.booking_group_id WHERE g.id = ?
                """, PassengerRepository::personRow, bookingGroupId);
    }

    private static PersonRow personRow(ResultSet rs, int row) throws SQLException {
        return new PersonRow(
                rs.getObject("id", UUID.class),
                rs.getObject("booking_group_id", UUID.class),
                rs.getObject("voyage_id", UUID.class),
                rs.getString("given_name"),
                rs.getString("surname"),
                rs.getObject("birth_date", LocalDate.class),
                rs.getBoolean("participation_active"),
                rs.getBoolean("onboard"));
    }
}
