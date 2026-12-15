package com.renovar.canteiro.io.platform.subscription.application;

import com.renovar.canteiro.io.platform.subscription.domain.PlatformChargeRepository;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionAccessLevel;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionBillingRepository;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionDunningPolicy;
import com.renovar.canteiro.io.platform.subscription.domain.TrustUnlockRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class CompanySubscriptionAccessService {

    private final PlatformChargeRepository platformChargeRepository;
    private final TrustUnlockRepository trustUnlockRepository;
    private final SubscriptionDunningPolicy subscriptionDunningPolicy;
    private final Clock clock;
    private final SubscriptionBillingRepository billing;

    @Transactional(readOnly = true)
    public SubscriptionAccessLevel resolveAccessLevel(UUID companyId) {
        if (companyId == null) {
            throw new IllegalArgumentException("O acesso da assinatura precisa de uma empresa.");
        }
        LocalDate currentDate = LocalDate.now(clock);
        // The immutable cancellation controls access even before the job runs or after a late payment.
        if (billing.hasEnded(companyId, currentDate)) return SubscriptionAccessLevel.BLOCKED;
        Set<UUID> trustedChargeIds = trustUnlockRepository.findActiveChargeIdsByCompanyId(companyId, clock.instant());
        return subscriptionDunningPolicy.assess(
                platformChargeRepository.findOutstandingByCompanyId(companyId), currentDate, trustedChargeIds
        ).accessLevel();
    }
}
