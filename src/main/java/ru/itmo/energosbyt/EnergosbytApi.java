package ru.itmo.energosbyt;

import java.math.BigInteger;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
final class EnergosbytApi {
    private static final BigInteger UINT64_MAX = BigInteger.ONE.shiftLeft(64).subtract(BigInteger.ONE);
    private static final LocalDate FIRST_DATE = LocalDate.of(1970, 1, 1);
    private static final LocalDate LAST_READING_DATE = FIRST_DATE.plusDays(65_535);
    private static final LocalDate LAST_TARIFF_DATE = LocalDate.of(2106, 2, 7);
    private final JdbcTemplate db;

    EnergosbytApi(JdbcTemplate db) {
        this.db = db;
    }

    @GetMapping("/ping")
    ResponseEntity<Void> ping() {
        return ResponseEntity.ok().build();
    }

    @GetMapping("/users/{id}")
    Map<String, Object> user(@PathVariable String id) {
        return one("SELECT id, fio, phone, phone_prev FROM dim_users_dist FINAL WHERE id = toUInt64(?)",
                objectId(id));
    }

    @GetMapping("/realty/{id}")
    Map<String, Object> realty(@PathVariable String id) {
        return one("""
                SELECT id, address, square, type, number, rooms, floor, porch
                FROM dim_realty_dist WHERE id = toUInt64(?)
                """, objectId(id));
    }

    @GetMapping("/realty/{id}/readings")
    Map<String, Object> readings(@PathVariable String id,
                                 @RequestParam(name = "date_from", required = false) String from,
                                 @RequestParam(name = "date_to", required = false) String to) {
        id = objectId(id);
        LocalDate start = date(from, "date_from", "parameter");
        LocalDate end = date(to, "date_to", "parameter");
        if (start.isBefore(FIRST_DATE) || start.isAfter(end) || start.isAfter(LAST_READING_DATE)) {
            throw invalid("date_from", "parameter");
        }
        if (end.isAfter(LAST_READING_DATE)) {
            throw invalid("date_to", "parameter");
        }
        requireRealty(id);
        var rows = db.queryForList("""
                SELECT toString(reading_date) AS reading_date, user_id, tariff_id, gauge_id, day_kw, night_kw
                FROM fact_meter_readings_dist FINAL
                WHERE realty_id = toUInt64(?)
                  AND fact_meter_readings_dist.reading_date BETWEEN toDate(?) AND toDate(?)
                ORDER BY reading_date
                """, id, start.toString(), end.toString());
        return Map.of("readings", rows, "count", rows.size());
    }

    @GetMapping("/realty/{id}/invoices")
    Map<String, Object> invoices(@PathVariable String id,
                                 @RequestParam(defaultValue = "10") String limit,
                                 @RequestParam(defaultValue = "0") String offset) {
        id = objectId(id);
        long pageSize = pageParameter(limit, "limit");
        long skip = pageParameter(offset, "offset");
        requireRealty(id);
        Long count = db.queryForObject("SELECT count() FROM fact_invoice_dist WHERE realty_id = toUInt64(?)",
                Long.class, id);
        List<Map<String, Object>> rows = pageSize == 0 || skip >= count ? List.of() : db.queryForList("""
                SELECT tariff_id, gauge_id, day_kw, night_kw, price, toString(deadline) AS deadline,
                       toString(created_at) AS created_at
                FROM fact_invoice_dist WHERE realty_id = toUInt64(?)
                ORDER BY fact_invoice_dist.created_at DESC LIMIT ? OFFSET ?
                """, id, Math.min(pageSize, count - skip), skip);
        return Map.of("invoices", rows, "count", count);
    }

    @GetMapping("/realty/{id}/payments")
    Map<String, Object> payments(@PathVariable String id,
                                 @RequestParam(defaultValue = "10") String limit,
                                 @RequestParam(defaultValue = "0") String offset) {
        id = objectId(id);
        long pageSize = pageParameter(limit, "limit");
        long skip = pageParameter(offset, "offset");
        requireRealty(id);
        Long count = db.queryForObject("SELECT count() FROM fact_payments_dist WHERE realty_id = toUInt64(?)",
                Long.class, id);
        List<Map<String, Object>> rows = pageSize == 0 || skip >= count ? List.of() : db.queryForList("""
                SELECT price, toString(invoice_deadline) AS invoice_deadline,
                       toString(created_at) AS created_at
                FROM fact_payments_dist WHERE realty_id = toUInt64(?)
                ORDER BY fact_payments_dist.created_at DESC LIMIT ? OFFSET ?
                """, id, Math.min(pageSize, count - skip), skip);
        return Map.of("payments", rows, "count", count);
    }

    @GetMapping("/tariffs")
    Map<String, Object> tariff(@RequestParam(name = "date", required = false) String value) {
        LocalDate requested = date(value, "date", "parameter");
        if (requested.isBefore(FIRST_DATE) || requested.isAfter(LAST_TARIFF_DATE)) {
            throw new ApiError(HttpStatus.NOT_FOUND, "Not found");
        }
        String day = requested + " 00:00:00";
        return one("""
                SELECT id, name, price_day_kwph, price_night_kwph, toString(valid_from) AS valid_from,
                       toString(valid_to) AS valid_to
                FROM dim_tariffs_dist FINAL
                WHERE dim_tariffs_dist.valid_from <= toDateTime(?) AND dim_tariffs_dist.valid_to > toDateTime(?)
                ORDER BY dim_tariffs_dist.valid_from DESC, id LIMIT 1
                """, day, day);
    }

    @ExceptionHandler(ApiError.class)
    ResponseEntity<Map<String, String>> apiError(ApiError error) {
        return ResponseEntity.status(error.status).body(Map.of("message", error.getMessage()));
    }

    private void requireRealty(String id) {
        one("SELECT id FROM dim_realty_dist WHERE id = toUInt64(?)", id);
    }

    private Map<String, Object> one(String query, Object... args) {
        var rows = db.queryForList(query, args);
        if (rows.isEmpty()) {
            throw new ApiError(HttpStatus.NOT_FOUND, "Not found");
        }
        return rows.getFirst();
    }

    private static String objectId(String value) {
        if (value.matches("[0-9]{1,20}") && new BigInteger(value).compareTo(UINT64_MAX) <= 0) {
            return value;
        }
        throw new ApiError(HttpStatus.NOT_FOUND, "Not found");
    }

    private static LocalDate date(Object value, String name, String location) {
        if (value instanceof String text && text.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
            try {
                return LocalDate.parse(text);
            } catch (DateTimeParseException ignored) {
                throw invalid(name, location);
            }
        }
        throw invalid(name, location);
    }

    private static long pageParameter(String value, String name) {
        try {
            if (value.matches("[0-9]+")) {
                return Long.parseLong(value);
            }
        } catch (NumberFormatException ignored) {
            throw invalid(name, "parameter");
        }
        throw invalid(name, "parameter");
    }

    private static ApiError invalid(String name, String location) {
        return new ApiError(HttpStatus.BAD_REQUEST, "invalid \"%s\" %s".formatted(name, location));
    }

    private static final class ApiError extends RuntimeException {
        private final HttpStatus status;

        private ApiError(HttpStatus status, String message) {
            super(message);
            this.status = status;
        }
    }
}
