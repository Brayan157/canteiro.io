package com.renovar.canteiro.io.platform.subscription.application;

import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionBillingRepository.SubscriptionOverview;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionCycleKey;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.UUID;

import static com.renovar.canteiro.io.platform.subscription.application.SubscriptionBillingCycleService.dueDateIn;

@Component
@RequiredArgsConstructor
class SubscriptionCoverage {
    private final JdbcTemplate jdbc;

    /**
     * Período de acesso já coberto. annual indica que o ciclo em curso é anual; renewalKey é a chave da
     * renovação pendente, mensal ou anual, quando ela já foi emitida.
     */
    record Period(LocalDate start, LocalDate end, boolean trial, boolean prepaid, UUID renewal, boolean annual,
                  String renewalKey) {
        boolean acceptsUpgrade() {
            return !prepaid && renewal == null && !annual;
        }

        BigDecimal proportional(BigDecimal difference, LocalDate today) {
            if (trial) return BigDecimal.ZERO.setScale(2);
            return difference.multiply(BigDecimal.valueOf(ChronoUnit.DAYS.between(today, end)))
                    .divide(BigDecimal.valueOf(ChronoUnit.DAYS.between(start, end)), 2, RoundingMode.HALF_UP);
        }
    }

    private record Cycle(UUID id, String key, SubscriptionCycleKey cycle, String status) {}

    // The due date can move by three days. Only the persisted billing key identifies the service month.
    // A monthly key covers one month and an annual key covers twelve months from the key month.
    Period resolve(SubscriptionOverview subscription, LocalDate today) {
        LocalDate anchor = subscription.trialEndsOn();
        if (anchor == null || subscription.trialStartedOn() == null
                || today.isBefore(subscription.trialStartedOn())) return null;
        boolean trial = today.isBefore(anchor);
        if (trial && subscription.status() != SubscriptionStatus.TRIAL) return null;
        YearMonth month = YearMonth.from(today);
        if (today.isBefore(dueDateIn(anchor, month))) month = month.minusMonths(1);
        if (trial) month = YearMonth.from(anchor).minusMonths(1);
        String monthly = SubscriptionCycleKey.MONTHLY_PREFIX + subscription.id() + "-";
        String annual = SubscriptionCycleKey.ANNUAL_PREFIX + subscription.id() + "-";
        // An annual cycle that started up to eleven months ago can still cover today.
        YearMonth earliest = month.minusMonths(SubscriptionCycleKey.ANNUAL_MONTHS - 1L);
        var charges = jdbc.query("""
                select id,idempotency_key,status from platform_charge
                where company_id=? and subscription_id=? and status<>'CANCELLED'
                  and ((idempotency_key like ? and idempotency_key>=?) or (idempotency_key like ? and idempotency_key>=?))
                """, (rs,n) -> new Cycle(rs.getObject(1, UUID.class), rs.getString(2), null, rs.getString(3)),
                subscription.companyId(), subscription.id(), monthly + "%", monthly + earliest, annual + "%", annual + earliest);
        var cycles = new HashMap<YearMonth, Cycle>();
        for (var charge : charges) {
            var key = SubscriptionCycleKey.parse(subscription.id(), charge.key()).orElse(null);
            if (key == null) return null;
            if (cycles.put(key.start(), new Cycle(charge.id(), charge.key(), key, charge.status())) != null) return null;
        }
        YearMonth start;
        YearMonth end;
        boolean currentAnnual = false;
        if (trial) {
            start = month;
            end = YearMonth.from(anchor);
        } else {
            final YearMonth current = month;
            var active = cycles.values().stream()
                    .filter(c -> !c.cycle().start().isAfter(current) && c.cycle().endExclusive().isAfter(current))
                    .toList();
            if (active.size() != 1 || !"CONFIRMED".equals(active.getFirst().status())) return null;
            var cycle = active.getFirst().cycle();
            start = cycle.start();
            end = cycle.endExclusive();
            currentAnnual = cycle.annual();
        }
        // Earlier cycles that ended before the active one are history and do not affect the period.
        final YearMonth activeStart = start;
        cycles.values().removeIf(c -> !c.cycle().endExclusive().isAfter(activeStart) || c.cycle().start().equals(activeStart));
        boolean prepaid = false;
        UUID renewal = null;
        String renewalKey = null;
        while (!cycles.isEmpty()) {
            var next = cycles.remove(end);
            if (next == null) return null;
            if ("CONFIRMED".equals(next.status())) {
                end = next.cycle().endExclusive();
                prepaid = true;
            } else if (cycles.isEmpty() && "PENDING".equals(next.status())) {
                renewal = next.id();
                renewalKey = next.key();
            } else {
                return null;
            }
        }
        LocalDate periodStart = trial ? subscription.trialStartedOn() : dueDateIn(anchor, start);
        return new Period(periodStart, dueDateIn(anchor, end), trial, prepaid, renewal, currentAnnual, renewalKey);
    }
}
