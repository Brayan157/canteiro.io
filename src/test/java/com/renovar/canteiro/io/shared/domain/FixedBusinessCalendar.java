package com.renovar.canteiro.io.shared.domain;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;

/** Calendário de negócio de teste: mesmo fuso para todas as empresas. */
public record FixedBusinessCalendar(Clock clock, ZoneId zoneId) implements BusinessCalendar {
    public static FixedBusinessCalendar utc(Clock clock) { return new FixedBusinessCalendar(clock, ZoneOffset.UTC); }
    public static FixedBusinessCalendar utc() { return utc(Clock.systemUTC()); }
    @Override public ZoneId zone(UUID companyId) { return zoneId; }
    @Override public LocalDate today(UUID companyId) { return LocalDate.ofInstant(clock.instant(), zoneId); }
    @Override public LocalDate dateOf(UUID companyId, Instant instant) { return LocalDate.ofInstant(instant, zoneId); }
}
