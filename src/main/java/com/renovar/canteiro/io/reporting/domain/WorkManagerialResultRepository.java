package com.renovar.canteiro.io.reporting.domain;

import com.renovar.canteiro.io.shared.domain.CurrencyCode;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public interface WorkManagerialResultRepository {
    boolean containsTarget(UUID company, UUID work, UUID contract, UUID service);

    LocalDate periodStart(UUID company, UUID work, CurrencyCode currency, LocalDate to,
                          boolean projected, boolean cash, boolean diary);
    List<Fact> projected(UUID company, UUID work, CurrencyCode currency, LocalDate from, LocalDate to);

    List<Fact> recordedCash(UUID company, UUID work, CurrencyCode currency, LocalDate from, LocalDate to);

    List<LaborMinutes> laborMinutes(UUID company, UUID work, CurrencyCode currency, LocalDate from, LocalDate to);

    DiaryDays diaryDays(UUID company, UUID work, LocalDate from, LocalDate to);

    enum Kind {
        BILLED, WORK_EXPENSE, TAX, UNCERTAIN_EXPENSE, RECEIVED, PAID, WITHHELD_TAX, INFORMATIONAL_TAX;

        public boolean contributesToResult() {
            return this != WITHHELD_TAX && this != INFORMATIONAL_TAX;
        }
    }

    record Fact(UUID contractId, UUID serviceId, Kind kind, BigDecimal amount) { }

    record LaborMinutes(UUID contractId, UUID serviceId, long minutes) { }

    record DiaryDays(long closed, long withoutExecution) { }
}
