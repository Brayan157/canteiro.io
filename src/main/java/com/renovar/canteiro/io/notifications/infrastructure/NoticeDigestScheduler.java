package com.renovar.canteiro.io.notifications.infrastructure;

import com.renovar.canteiro.io.notifications.application.NoticeDigestService;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(value = "notifications.delivery.enabled", havingValue = "true", matchIfMissing = true)
public class NoticeDigestScheduler {
    private final NoticeDigestService digest;

    @Scheduled(cron = "${notifications.user-notices.schedule:0 */10 7-11 * * MON-FRI}",
            zone = "${notifications.delivery.zone:America/Sao_Paulo}")
    public void run() {
        digest.run();
    }
}
