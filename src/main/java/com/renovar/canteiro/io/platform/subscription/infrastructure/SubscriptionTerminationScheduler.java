package com.renovar.canteiro.io.platform.subscription.infrastructure;

import com.renovar.canteiro.io.platform.subscription.application.SubscriptionTerminationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@Profile("!test")
@RequiredArgsConstructor
@ConditionalOnProperty(value = "platform.subscription.termination.enabled", havingValue = "true", matchIfMissing = true)
public class SubscriptionTerminationScheduler {
    private final SubscriptionTerminationService service;

    @Scheduled(fixedDelayString = "${platform.subscription.termination.delay:PT15M}")
    public void processDue() {
        var result = service.processDue();
        if (result.recorded() + result.failed() > 0) {
            log.info("Encerramentos de assinatura: {} registrados e {} falhas.", result.recorded(), result.failed());
        }
    }
}
