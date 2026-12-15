package com.renovar.canteiro.io.platform.subscription.application;

import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.identity.domain.CompanyUserRepository;
import com.renovar.canteiro.io.platform.subscription.domain.Subscription;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionRepository;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class SubscriptionTrialService {

    private final CompanyUserRepository companyUserRepository;
    private final SubscriptionRepository subscriptionRepository;
    private final Clock clock;
    private final AuditEventRecorder audit;

    @Transactional
    public void startTrialForCompanyUser(UUID userId) {
        companyUserRepository.findByUserId(userId).ifPresent(companyUser -> subscriptionRepository
                .findByCompanyId(companyUser.getCompanyId()).stream()
                .filter(subscription -> subscription.getStatus() == SubscriptionStatus.PENDING_ACTIVATION)
                .findFirst()
                .ifPresent(subscription -> {
                    subscription.startTrial(LocalDate.now(clock));
                    subscriptionRepository.save(subscription);
                }));
    }

    @Transactional
    public int advanceExpiredTrials() {
        LocalDate currentDate = LocalDate.now(clock);
        int advanced = 0;
        for (var subscription : subscriptionRepository.lockExpiredTrials(currentDate)) {
            if (!subscription.advanceTrial(currentDate)) continue;
            subscriptionRepository.save(subscription);
            audit.recordSystemAction(subscription.getCompanyId(), AuditModule.PLATFORM, AuditAction.UPDATE,
                    "Subscription", subscription.getId(), Map.of("status", SubscriptionStatus.TRIAL.name()),
                    Map.of("status", subscription.getStatus().name()), Map.of("origin", "trial-expiration"));
            advanced++;
        }
        return advanced;
    }
}
