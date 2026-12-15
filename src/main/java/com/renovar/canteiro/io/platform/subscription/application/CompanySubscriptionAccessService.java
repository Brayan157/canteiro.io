package com.renovar.canteiro.io.platform.subscription.application;

import com.renovar.canteiro.io.platform.subscription.domain.PlatformChargeRepository;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionAccessLevel;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionBillingRepository;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionDataRetentionPolicy;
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
    private final SubscriptionDataRetentionPolicy retention;

    /** Nível de acesso e, para a assinatura encerrada, o primeiro dia sem acesso aos dados. */
    public record CompanyAccess(SubscriptionAccessLevel level, LocalDate dataDeletionOn) { }

    @Transactional(readOnly = true)
    public SubscriptionAccessLevel resolveAccessLevel(UUID companyId) {
        return resolveAccess(companyId).level();
    }

    @Transactional(readOnly = true)
    public CompanyAccess resolveAccess(UUID companyId) {
        if (companyId == null) {
            throw new IllegalArgumentException("O acesso da assinatura precisa de uma empresa.");
        }
        LocalDate currentDate = LocalDate.now(clock);
        // The immutable cancellation controls access even before the job runs or after a late payment:
        // read-only while the company can still retrieve its data, blocked once the retention ends.
        var endedOn = billing.endedOn(companyId, currentDate);
        if (endedOn.isPresent()) {
            LocalDate deletionOn = retention.deletionOn(endedOn.get());
            return new CompanyAccess(retention.isWithinRetention(endedOn.get(), currentDate)
                    ? SubscriptionAccessLevel.ENDED_READ_ONLY : SubscriptionAccessLevel.BLOCKED, deletionOn);
        }
        Set<UUID> trustedChargeIds = trustUnlockRepository.findActiveChargeIdsByCompanyId(companyId, clock.instant());
        return new CompanyAccess(subscriptionDunningPolicy.assess(
                platformChargeRepository.findOutstandingByCompanyId(companyId), currentDate, trustedChargeIds
        ).accessLevel(), null);
    }
}
