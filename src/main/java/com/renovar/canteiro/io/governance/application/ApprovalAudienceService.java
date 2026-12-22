package com.renovar.canteiro.io.governance.application;

import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.workforce.domain.WorkOperation;
import com.renovar.canteiro.io.workforce.domain.WorkforceRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.Set;
import java.util.UUID;

/** Sem sessão: a pessoa veria o pedido na lista e poderia aprová-lo. A decisão em si continua conferida ao decidir. */
@Service
@RequiredArgsConstructor
public class ApprovalAudienceService {
    private static final Set<AuditModule> REQUIRES_READ = Set.of(AuditModule.VACATIONS, AuditModule.NOTICE_PERIODS,
            AuditModule.WORK_DIARY);

    private final AccessAuthorizationService authorization;
    private final WorkforceRepository workforce;
    private final Clock clock;

    @Transactional(readOnly = true)
    public boolean canApprove(UUID companyId, UUID userId, AuditModule module, UUID workId) {
        if (module == AuditModule.PLATFORM || module == AuditModule.SECURITY) {
            return false;
        }
        AccessModule area = AccessModule.valueOf(module.name());
        return authorization.userHasPermission(companyId, userId, AccessModule.AUDIT, AccessAction.READ)
                && authorization.userHasPermission(companyId, userId, area, AccessAction.APPROVE)
                && (!REQUIRES_READ.contains(module)
                        || authorization.userHasPermission(companyId, userId, area, AccessAction.READ))
                && (module != AuditModule.WORK_DIARY || hasWorkGrants(companyId, userId, workId));
    }

    private boolean hasWorkGrants(UUID companyId, UUID userId, UUID workId) {
        return workId != null && workforce.hasGrant(companyId, workId, userId, WorkOperation.READ, clock.instant())
                && workforce.hasGrant(companyId, workId, userId, WorkOperation.APPROVE, clock.instant());
    }
}
