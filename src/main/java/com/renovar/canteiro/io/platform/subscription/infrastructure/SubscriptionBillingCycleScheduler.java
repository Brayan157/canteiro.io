package com.renovar.canteiro.io.platform.subscription.infrastructure;

import com.renovar.canteiro.io.platform.subscription.application.SubscriptionBillingCycleService;
import com.renovar.canteiro.io.platform.subscription.application.SubscriptionTrialService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Gera as mensalidades uma vez por dia, quando há gateway de pagamento configurado. */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(value = "platform.billing.cycle.enabled", havingValue = "true")
public class SubscriptionBillingCycleScheduler {
    private final SubscriptionBillingCycleService service;
    private final SubscriptionTrialService trials;

    @Scheduled(cron = "${platform.billing.cycle.schedule:0 0 6 * * *}", zone = "${platform.billing.cycle.zone:America/Sao_Paulo}")
    public void generateDaily() {
        if (!service.gatewayConfigured()) {
            trials.advanceExpiredTrials();
            log.info("Mensalidades não geradas: nenhum gateway de pagamento configurado.");
            return;
        }
        var result = service.generateDueCharges();
        log.info("Mensalidades: {} assinaturas avaliadas, {} cobranças criadas, {} falhas.", result.evaluated(), result.created(), result.failed());
    }
}
