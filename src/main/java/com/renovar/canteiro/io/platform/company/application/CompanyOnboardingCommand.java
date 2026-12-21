package com.renovar.canteiro.io.platform.company.application;

import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionBillingRepository.BillingPeriod;

import java.util.List;
import java.util.UUID;

public record CompanyOnboardingCommand(
        String corporateName,
        String tradeName,
        String document,
        String email,
        String phone,
        String address,
        String logo,
        String ownerEmail,
        List<UUID> planIds,
        java.math.BigDecimal expectedAmount,
        BillingPeriod billingPeriod
) {
    public CompanyOnboardingCommand {
        if (billingPeriod == null) billingPeriod = BillingPeriod.MONTHLY;
    }
}
