package com.renovar.canteiro.io.notifications.infrastructure;

import com.renovar.canteiro.io.platform.subscription.application.SubscriptionCourtesyNoticeService;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(value = "notifications.delivery.enabled", havingValue = "true", matchIfMissing = true)
public class SubscriptionCourtesyNoticeScheduler {

    private final SubscriptionCourtesyNoticeService notices;

    @Scheduled(
            cron = "${notifications.delivery.schedule:0 */5 * * * *}",
            zone = "${notifications.delivery.zone:America/Sao_Paulo}"
    )
    public void deliverPendingNotices() {
        notices.deliverPending();
    }
}
