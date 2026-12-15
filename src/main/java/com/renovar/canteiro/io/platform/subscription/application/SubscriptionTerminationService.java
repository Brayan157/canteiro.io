package com.renovar.canteiro.io.platform.subscription.application;

import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionBillingRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDate;
import java.util.Map;

@Slf4j
@Service
@RequiredArgsConstructor
public class SubscriptionTerminationService {
    private final SubscriptionBillingRepository billing;
    private final AuditEventRecorder audit;
    private final TransactionTemplate transactions;
    private final Clock clock;

    public record Result(int recorded, int failed) {}

    public Result processDue() {
        int recorded = 0;
        int failed = 0;
        for (var cancellation : billing.pendingTerminations(LocalDate.now(clock))) {
            try {
                Boolean created = transactions.execute(status -> {
                    if (!billing.recordTermination(cancellation, clock.instant())) return false;
                    audit.recordSystemAction(cancellation.companyId(), AuditModule.PLATFORM, AuditAction.CREATE,
                            "SubscriptionTermination", cancellation.requestId(), null,
                            Map.of("subscriptionId", cancellation.subscriptionId().toString(),
                                    "effectiveOn", cancellation.effectiveOn().toString()),
                            Map.of("origin", "subscription-termination"));
                    return true;
                });
                if (Boolean.TRUE.equals(created)) recorded++;
            } catch (RuntimeException failure) {
                failed++;
                log.warn("Falha no encerramento da solicitação {}. Nova tentativa no próximo ciclo.",
                        cancellation.requestId(), failure);
            }
        }
        return new Result(recorded, failed);
    }
}
