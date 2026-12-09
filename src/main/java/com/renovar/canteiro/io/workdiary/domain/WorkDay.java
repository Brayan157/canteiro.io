package com.renovar.canteiro.io.workdiary.domain;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

public record WorkDay(LocalDate date, ZoneId zone, Instant startsAt, Instant endsAt) {

    public WorkDay {
        Objects.requireNonNull(date);
        Objects.requireNonNull(zone);
        if (!Objects.requireNonNull(startsAt).isBefore(Objects.requireNonNull(endsAt))) {
            throw new IllegalArgumentException("A data de trabalho precisa ter um período de tempo válido");
        }
    }

    public static WorkDay of(LocalDate date, ZoneId zone) {
        return new WorkDay(date, zone, date.atStartOfDay(zone).toInstant(),
                date.plusDays(1).atStartOfDay(zone).toInstant());
    }

    public long capacityMinutes() {
        return Duration.between(startsAt, endsAt).toMinutes();
    }

    public WorkMinutes duration(int minutes) {
        if (minutes <= 0 || minutes > capacityMinutes()) {
            throw new IllegalArgumentException("Os minutos informados devem ser positivos e caber na data de trabalho");
        }
        return new WorkMinutes(minutes, null, null);
    }

    public WorkMinutes interval(OffsetDateTime start, OffsetDateTime end, Instant now) {
        Instant startInstant = checkedInstant(start);
        Instant endInstant = checkedInstant(end);
        if (startInstant.isBefore(startsAt) || endInstant.isAfter(endsAt)
                || !startInstant.isBefore(endInstant) || endInstant.isAfter(now)) {
            throw new IllegalArgumentException("O intervalo informado deve já ter terminado, ter duração positiva e estar dentro da data de trabalho");
        }
        Duration elapsed = Duration.between(startInstant, endInstant);
        if (elapsed.toSecondsPart() != 0) {
            throw new IllegalArgumentException("O tempo informado deve ser um número inteiro de minutos");
        }
        return new WorkMinutes(Math.toIntExact(elapsed.toMinutes()),
                startInstant, endInstant);
    }

    public Instant observedStart(OffsetDateTime start, Instant now) {
        if (start == null) {
            throw new IllegalArgumentException("Informe o início da observação");
        }
        Instant instant = checkedInstant(start);
        if (instant.isBefore(startsAt) || !instant.isBefore(endsAt) || instant.isAfter(now)) {
            throw new IllegalArgumentException("O início da observação deve já ter ocorrido e estar dentro da data de trabalho");
        }
        return instant;
    }

    private Instant checkedInstant(OffsetDateTime dateTime) {
        if (!dateTime.equals(dateTime.truncatedTo(ChronoUnit.MINUTES))
                || !zone.getRules().isValidOffset(dateTime.toLocalDateTime(), dateTime.getOffset())) {
            throw new IllegalArgumentException("O horário informado deve ter precisão de minutos e fuso horário válido da obra");
        }
        return dateTime.toInstant();
    }

    public record WorkMinutes(int minutes, Instant startsAt, Instant endsAt) {
        public WorkMinutes {
            if (minutes <= 0 || (startsAt == null) != (endsAt == null)
                    || startsAt != null && !Duration.between(startsAt, endsAt).equals(Duration.ofMinutes(minutes))) {
                throw new IllegalArgumentException("Minutos ou intervalo inválidos");
            }
        }

        public boolean overlaps(WorkMinutes other) {
            return startsAt != null && other.startsAt != null
                    && startsAt.isBefore(other.endsAt) && other.startsAt.isBefore(endsAt);
        }
    }
}
