package com.renovar.canteiro.io.governance.infrastructure.scheduling;

import com.renovar.canteiro.io.governance.application.undo.AuditUndoService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@Profile("!test")
@RequiredArgsConstructor
public class AuditUndoExpirationScheduler {
    private final AuditUndoService service;

    @Scheduled(initialDelayString = "PT15M", fixedDelayString = "PT24H")
    public void deleteExpired() {
        int deleted = service.deleteExpired();
        if (deleted > 0) log.info("Desfazer da auditoria: {} cópias vencidas apagadas.", deleted);
    }
}
