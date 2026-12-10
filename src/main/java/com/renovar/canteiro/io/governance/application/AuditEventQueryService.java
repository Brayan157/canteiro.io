package com.renovar.canteiro.io.governance.application;

import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.governance.domain.AuditEvent;
import com.renovar.canteiro.io.governance.domain.AuditEventRepository;
import com.renovar.canteiro.io.tenancy.application.TenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Provides the tenant-scoped, read-only audit history. */
@Service
@RequiredArgsConstructor
public class AuditEventQueryService {

    private final TenantContextHolder tenantContextHolder;
    private final AccessAuthorizationService accessAuthorizationService;
    private final AuditEventRepository auditEventRepository;
    private final com.renovar.canteiro.io.shared.domain.BusinessCalendar businessCalendar;

    /** Filtra por quem fez, módulo, ação, registro e período (datas inclusivas, no fuso da empresa). */
    @Transactional(readOnly = true)
    public Page<AuditEvent> findAll(java.util.UUID actorUserId, com.renovar.canteiro.io.governance.domain.AuditModule module,
                                    com.renovar.canteiro.io.governance.domain.AuditAction action, String entityType, java.util.UUID entityId,
                                    java.time.LocalDate fromDate, java.time.LocalDate toDate, Pageable pageable) {
        accessAuthorizationService.requirePermission(AccessModule.AUDIT, AccessAction.READ);
        java.util.UUID companyId = tenantContextHolder.requireCurrentTenant().companyId();
        if (fromDate != null && toDate != null && toDate.isBefore(fromDate)) {
            throw new IllegalArgumentException("A data final não pode ser anterior à data inicial.");
        }
        java.time.ZoneId zone = businessCalendar.zone(companyId);
        String type = entityType == null || entityType.isBlank() ? null : entityType.trim();
        return auditEventRepository.findByCompanyId(companyId, new com.renovar.canteiro.io.governance.domain.AuditEventFilter(
                actorUserId, module, action, type, entityId,
                fromDate == null ? null : fromDate.atStartOfDay(zone).toInstant(),
                toDate == null ? null : toDate.plusDays(1).atStartOfDay(zone).toInstant()), pageable);
    }

    @Transactional(readOnly = true)
    public Page<AuditEvent> findAll(Pageable pageable) {
        accessAuthorizationService.requirePermission(AccessModule.AUDIT, AccessAction.READ);
        return auditEventRepository.findByCompanyId(
                tenantContextHolder.requireCurrentTenant().companyId(),
                pageable
        );
    }
}
