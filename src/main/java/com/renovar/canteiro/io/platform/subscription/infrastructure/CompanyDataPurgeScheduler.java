package com.renovar.canteiro.io.platform.subscription.infrastructure;

import com.renovar.canteiro.io.platform.subscription.application.CompanyDataPurgeService;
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
@ConditionalOnProperty(value = "platform.subscription.data-purge.enabled", havingValue = "true", matchIfMissing = true)
public class CompanyDataPurgeScheduler {
    private final CompanyDataPurgeService service;

    @Scheduled(initialDelayString = "${platform.subscription.data-purge.initial-delay:PT10M}",
            fixedDelayString = "${platform.subscription.data-purge.delay:PT6H}")
    public void processDue() {
        var result = service.processDue();
        if (result.purged() + result.filesCleaned() + result.failed() > 0) {
            log.info("Exclusão de dados de empresas encerradas: {} empresas, {} pastas de arquivos e {} falhas.",
                    result.purged(), result.filesCleaned(), result.failed());
        }
    }
}
