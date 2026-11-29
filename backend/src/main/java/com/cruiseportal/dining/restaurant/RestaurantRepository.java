package com.cruiseportal.dining.restaurant;

import com.cruiseportal.dining.DiningProblem;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** SQL for dining restaurants, versions, and restaurant mutation receipts. Public within the dining module only. */
@Repository
public class RestaurantRepository {
    public record Restaurant(UUID id, String name, String priceType, String defaultAdmissionType, int defaultSeats,
            long revision) {}

    record RestaurantSettings(String name, String priceType, String defaultAdmissionType, int defaultSeats) {}

    record Receipt(String operation, byte[] digest, UUID restaurantId, int status, String body) {}

    private final JdbcTemplate jdbc;

    public RestaurantRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    Instant now() {
        return jdbc.queryForObject("SELECT clock_timestamp()", Timestamp.class).toInstant();
    }

    List<Restaurant> findAll() {
        return jdbc.query("SELECT * FROM restaurant ORDER BY name,id", RestaurantRepository::restaurant);
    }

    public Optional<Restaurant> findById(UUID id, boolean lock) {
        return jdbc.query("SELECT * FROM restaurant WHERE id=?" + (lock ? " FOR UPDATE" : ""),
                RestaurantRepository::restaurant, id).stream().findFirst();
    }

    Restaurant save(UUID id, RestaurantSettings settings) {
        return translate("23505", "RESTAURANT_NAME_TAKEN", "Choose a unique restaurant name.", () -> id == null
                ? jdbc.queryForObject("""
                        INSERT INTO restaurant(name,price_type,default_admission_type,default_seats)
                        VALUES (?,?,?,?) RETURNING *
                        """, RestaurantRepository::restaurant, settings.name(), settings.priceType(),
                        settings.defaultAdmissionType(), settings.defaultSeats())
                : jdbc.queryForObject("""
                        UPDATE restaurant SET name=?,price_type=?,default_admission_type=?,default_seats=?,revision=revision+1
                        WHERE id=? RETURNING *
                        """, RestaurantRepository::restaurant, settings.name(), settings.priceType(),
                        settings.defaultAdmissionType(), settings.defaultSeats(), id));
    }

    void saveVersion(UUID id, UUID actorAccountId) {
        jdbc.update("""
                INSERT INTO dining_restaurant_version(restaurant_id,revision,snapshot,changed_by)
                SELECT id,revision,to_jsonb(r),? FROM restaurant r WHERE id=?
                """, actorAccountId, id);
    }

    byte[] createDigest(UUID mutationId, String name, String priceType, String defaultAdmissionType,
            Integer defaultSeats) {
        return jdbc.queryForObject("""
                SELECT sha256(convert_to(
                    jsonb_build_object(
                        'mutationId', ?::text,
                        'name', ?::text,
                        'priceType', ?::text,
                        'defaultAdmissionType', ?::text,
                        'defaultSeats', ?::int
                    )::text,
                    'UTF8'))
                """, byte[].class, mutationId.toString(), name, priceType, defaultAdmissionType, defaultSeats);
    }

    byte[] changeDigest(UUID mutationId, Long expectedRevision, String name, String priceType,
            String defaultAdmissionType, Integer defaultSeats) {
        return jdbc.queryForObject("""
                SELECT sha256(convert_to(
                    jsonb_build_object(
                        'mutationId', ?::text,
                        'expectedRevision', ?::bigint,
                        'name', ?::text,
                        'priceType', ?::text,
                        'defaultAdmissionType', ?::text,
                        'defaultSeats', ?::int
                    )::text,
                    'UTF8'))
                """, byte[].class, mutationId.toString(), expectedRevision, name, priceType,
                defaultAdmissionType, defaultSeats);
    }

    Optional<Receipt> findReceipt(UUID actorAccountId, UUID mutationId) {
        return jdbc.query("""
                SELECT operation,payload_digest,restaurant_id,result_status,result_body FROM dining_mutation_receipt
                WHERE actor_account_id=? AND client_request_id=?
                """, (rs, n) -> new Receipt(rs.getString(1), rs.getBytes(2), rs.getObject(3, UUID.class),
                rs.getInt(4), rs.getString(5)), actorAccountId, mutationId).stream().findFirst();
    }

    void saveReceipt(UUID actorAccountId, UUID mutationId, String operation, byte[] digest, int status, String body) {
        jdbc.update("""
                INSERT INTO dining_mutation_receipt(actor_account_id,client_request_id,operation,payload_digest,
                    restaurant_id,result_status,result_body)
                VALUES (?,?,?,?,NULL,?,?::jsonb)
                """, actorAccountId, mutationId, operation, digest, status, body);
    }

    private static Restaurant restaurant(ResultSet rs, int row) throws SQLException {
        return new Restaurant(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("price_type"),
                rs.getString("default_admission_type"), rs.getInt("default_seats"), rs.getLong("revision"));
    }

    private static <T> T translate(String sqlState, String code, String message, Supplier<T> write) {
        try {
            return write.get();
        } catch (DataAccessException failure) {
            if (failure.getMostSpecificCause() instanceof SQLException sql && sqlState.equals(sql.getSQLState())) {
                throw new DiningProblem(409, code, message);
            }
            throw failure;
        }
    }
}
