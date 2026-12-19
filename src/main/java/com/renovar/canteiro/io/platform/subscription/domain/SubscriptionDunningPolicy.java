package com.renovar.canteiro.io.platform.subscription.domain;

import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Component
public class SubscriptionDunningPolicy {

    private static final long DELINQUENT_AFTER_DAYS = 5;
    private static final long BLOCKED_AFTER_DAYS = 10;

    public SubscriptionDunningAssessment assess(List<PlatformCharge> charges, LocalDate currentDate) {
        return assess(charges, currentDate, Set.of());
    }

    public SubscriptionDunningAssessment assess(
            List<PlatformCharge> charges,
            LocalDate currentDate,
            Set<UUID> trustedChargeIds
    ) {
        if (currentDate == null) {
            throw new IllegalArgumentException("Informe a data de avaliação da inadimplência.");
        }
        if (charges == null) {
            throw new IllegalArgumentException("Informe as cobranças da inadimplência.");
        }
        if (trustedChargeIds == null) {
            throw new IllegalArgumentException("Informe as cobranças da plataforma.");
        }
        return charges.stream()
                .filter(charge -> charge.isOverdueOn(currentDate))
                .filter(charge -> !trustedChargeIds.contains(charge.getId()))
                .min(Comparator.comparing(PlatformCharge::getDueDate))
                .map(charge -> new SubscriptionDunningAssessment(accessLevelFor(charge, currentDate), charge.getId()))
                .orElseGet(SubscriptionDunningAssessment::fullAccess);
    }

    public Set<PlatformChargeNoticeType> noticesFor(PlatformCharge charge, LocalDate currentDate) {
        return currentNotices(charge, currentDate);
    }

    public static Set<PlatformChargeNoticeType> currentNotices(PlatformCharge charge, LocalDate currentDate) {
        if (charge == null || currentDate == null || charge.getStatus() == PlatformChargeStatus.CANCELLED) {
            return Set.of();
        }
        if (charge.getStatus() == PlatformChargeStatus.CONFIRMED) {
            return Set.of(PlatformChargeNoticeType.PAYMENT_CONFIRMED);
        }
        long days = ChronoUnit.DAYS.between(charge.getDueDate(), currentDate);
        if (days == -5) return Set.of(PlatformChargeNoticeType.FIVE_DAYS_BEFORE);
        if (days == -1) return Set.of(PlatformChargeNoticeType.TOMORROW);
        if (days < 0) return Set.of();
        if (days == 0) return Set.of(PlatformChargeNoticeType.DUE_DATE);
        if (days >= BLOCKED_AFTER_DAYS) return Set.of(PlatformChargeNoticeType.BLOCKED);
        if (days == BLOCKED_AFTER_DAYS - 1) return Set.of(PlatformChargeNoticeType.BLOCK_TOMORROW);
        if (days >= DELINQUENT_AFTER_DAYS) return Set.of(PlatformChargeNoticeType.DELINQUENT);
        return Set.of(PlatformChargeNoticeType.READ_ONLY);
    }

    private SubscriptionAccessLevel accessLevelFor(PlatformCharge charge, LocalDate currentDate) {
        long daysPastDue = daysPastDue(charge, currentDate);
        if (daysPastDue >= BLOCKED_AFTER_DAYS) {
            return SubscriptionAccessLevel.BLOCKED;
        }
        if (daysPastDue >= DELINQUENT_AFTER_DAYS) {
            return SubscriptionAccessLevel.DELINQUENT_READ_ONLY;
        }
        return SubscriptionAccessLevel.READ_ONLY;
    }

    private long daysPastDue(PlatformCharge charge, LocalDate currentDate) {
        return ChronoUnit.DAYS.between(charge.getDueDate(), currentDate);
    }
}
