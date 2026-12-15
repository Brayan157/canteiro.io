package com.renovar.canteiro.io.platform.subscription.domain;

import java.time.YearMonth;
import java.util.Optional;
import java.util.UUID;

/**
 * Chave idempotente de um ciclo da assinatura. O mês da chave é o mês em que o ciclo começa, ancorado no fim do teste.
 * A mensalidade usa "subscription-cycle-{assinatura}-AAAA-MM" e cobre um mês; o anual usa
 * "subscription-annual-{assinatura}-AAAA-MM" e cobre doze meses a partir do mês da chave.
 */
public record SubscriptionCycleKey(YearMonth start, int months) {
    public static final String MONTHLY_PREFIX = "subscription-cycle-";
    public static final String ANNUAL_PREFIX = "subscription-annual-";
    public static final int ANNUAL_MONTHS = 12;

    public static String monthly(UUID subscriptionId, YearMonth start) {
        return MONTHLY_PREFIX + subscriptionId + "-" + start;
    }

    public static String annual(UUID subscriptionId, YearMonth start) {
        return ANNUAL_PREFIX + subscriptionId + "-" + start;
    }

    public static String of(UUID subscriptionId, YearMonth start, boolean annual) {
        return annual ? annual(subscriptionId, start) : monthly(subscriptionId, start);
    }

    /** Lê uma chave de ciclo da assinatura; devolve vazio para chaves de outra origem ou fora do formato. */
    public static Optional<SubscriptionCycleKey> parse(UUID subscriptionId, String key) {
        if (key == null) return Optional.empty();
        String monthly = MONTHLY_PREFIX + subscriptionId + "-";
        String annual = ANNUAL_PREFIX + subscriptionId + "-";
        String value;
        int months;
        if (key.startsWith(monthly)) {
            value = key.substring(monthly.length());
            months = 1;
        } else if (key.startsWith(annual)) {
            value = key.substring(annual.length());
            months = ANNUAL_MONTHS;
        } else {
            return Optional.empty();
        }
        if (!value.matches("[0-9]{4}-(0[1-9]|1[0-2])")) return Optional.empty();
        return Optional.of(new SubscriptionCycleKey(YearMonth.parse(value), months));
    }

    public YearMonth endExclusive() {
        return start.plusMonths(months);
    }

    public boolean annual() {
        return months == ANNUAL_MONTHS;
    }
}
