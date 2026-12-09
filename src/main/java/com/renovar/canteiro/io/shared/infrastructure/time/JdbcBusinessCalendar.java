package com.renovar.canteiro.io.shared.infrastructure.time;

import com.renovar.canteiro.io.shared.domain.BusinessCalendar;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;

@Component
public class JdbcBusinessCalendar implements BusinessCalendar {
    private final JdbcTemplate jdbc;
    private final Clock clock;

    public JdbcBusinessCalendar(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    public ZoneId zone(UUID companyId) {
        if (companyId == null) return DEFAULT_ZONE;
        String value = jdbc.query("select time_zone from company where id=?",
                rs -> rs.next() ? rs.getString(1) : null, companyId);
        if (value == null || value.isBlank()) return DEFAULT_ZONE;
        try {
            return ZoneId.of(value.trim());
        } catch (DateTimeException invalid) {
            return DEFAULT_ZONE;
        }
    }

    @Override
    public LocalDate today(UUID companyId) {
        return LocalDate.ofInstant(clock.instant(), zone(companyId));
    }

    @Override
    public LocalDate dateOf(UUID companyId, Instant instant) {
        return LocalDate.ofInstant(instant, zone(companyId));
    }
}
