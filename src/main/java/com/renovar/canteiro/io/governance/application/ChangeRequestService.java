package com.renovar.canteiro.io.governance.application;

import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.access.domain.ChangeAuthorizationMode;
import com.renovar.canteiro.io.access.domain.ChangeOperation;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.governance.domain.ChangeRequest;
import com.renovar.canteiro.io.governance.domain.ChangeRequestRepository;
import com.renovar.canteiro.io.governance.domain.ChangeRequestOperation;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import com.renovar.canteiro.io.tenancy.application.TenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class ChangeRequestService {

    private final TenantContextHolder tenantContextHolder;
    private final AccessAuthorizationService accessAuthorizationService;
    private final ChangeRequestRepository changeRequestRepository;
    private final AuditEventRecorder auditEventRecorder;

    /** Caller must hold the aggregate write lock; only identical pending proposals are reused. */
    @Transactional
    public ChangeRequest createIdempotent(CreateChangeRequestCommand command) {
        requireRequestAuthorization(command);
        var tenant=tenantContextHolder.requireCurrentTenant();
        return changeRequestRepository.findPendingByEntity(tenant.companyId(),command.entityType(),command.entityId()).stream()
            .filter(r->r.getModule()==command.module()
                &&r.getRequesterUserId().equals(tenant.userId())&&r.getOperation()==command.operation()
                &&r.getEntityVersion()==command.entityVersion()
                &&r.getSnapshot().proposedData().values().equals(command.snapshot().proposedData().values()))
            .findFirst().orElseGet(()->create(command));
    }

    @Transactional
    public ChangeRequest create(CreateChangeRequestCommand command) {
        requireRequestAuthorization(command);
        return persist(command);
    }

    /**
     * Decisão do usuário (08/12/2026): quem possui CONTRACTS.REQUEST_UPDATE pode solicitar criação/alteração
     * de serviço e desconto do contrato. Só cria a solicitação; aprovação continua com auditor de SERVICES/DISCOUNTS.
     * Cancelamento não é delegado.
     */
    @Transactional
    public ChangeRequest createDelegatedByContractUpdateRequest(CreateChangeRequestCommand command) {
        boolean delegable = (command.module() == AuditModule.SERVICES || command.module() == AuditModule.DISCOUNTS)
                && command.operation() != ChangeRequestOperation.CANCEL;
        if (!delegable || !accessAuthorizationService.hasPermission(AccessModule.CONTRACTS,
                com.renovar.canteiro.io.access.domain.AccessAction.REQUEST_UPDATE)) {
            throw new org.springframework.security.access.AccessDeniedException(
                    "Você não tem permissão para esta ação.");
        }
        return persist(command);
    }

    private ChangeRequest persist(CreateChangeRequestCommand command) {
        var tenant = tenantContextHolder.requireCurrentTenant();
        ChangeRequest changeRequest = changeRequestRepository.save(ChangeRequest.create(
                tenant.companyId(),
                tenant.userId(),
                command.module(),
                command.operation(),
                command.entityType(),
                command.entityId(),
                command.entityVersion(),
                command.snapshot(),
                command.justification()
        ));
        auditEventRecorder.recordDirectAction(
                changeRequest.getModule() == AuditModule.WORK_DIARY ? AuditModule.WORK_DIARY : AuditModule.AUDIT,
                AuditAction.CREATE,
                "ChangeRequest",
                changeRequest.getId(),
                null,
                auditData(changeRequest),
                changeRequest.getModule() == AuditModule.WORK_DIARY
                        ? Map.of("workId", command.snapshot().proposedData().values().get("workId"))
                        : Map.of()
        );
        return changeRequest;
    }

    private void requireRequestAuthorization(CreateChangeRequestCommand command) {
        ChangeAuthorizationMode authorizationMode = accessAuthorizationService.requireChangeAuthorization(
                toAccessModule(command.module()),
                toChangeOperation(command.operation())
        );
        if (authorizationMode == ChangeAuthorizationMode.DIRECT) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ErrorCode.BUSINESS_RULE_VIOLATION,
                    "Uma alteração com alçada direta precisa ser aplicada pelo próprio módulo."
            );
        }
    }

    private AccessModule toAccessModule(AuditModule module) {
        return switch (module) {
            case COMPANY -> AccessModule.COMPANY;
            case USERS -> AccessModule.USERS;
            case EMPLOYEES -> AccessModule.EMPLOYEES;
            case VACATIONS -> AccessModule.VACATIONS;
            case NOTICE_PERIODS -> AccessModule.NOTICE_PERIODS;
            case ROLES -> AccessModule.ROLES;
            case CUSTOMERS -> AccessModule.CUSTOMERS;
            case WORKS -> AccessModule.WORKS;
            case WORK_DIARY -> AccessModule.WORK_DIARY;
            case CONTRACTS -> AccessModule.CONTRACTS;
            case SERVICES -> AccessModule.SERVICES;
            case DISCOUNTS -> AccessModule.DISCOUNTS;
            case MEASUREMENTS -> AccessModule.MEASUREMENTS;
            case BILLING -> AccessModule.BILLING;
            case INVOICES -> AccessModule.INVOICES;
            case RECEIVABLES -> AccessModule.RECEIVABLES;
            case PAYABLES -> AccessModule.PAYABLES;
            case PPE -> AccessModule.PPE;
            case COSTS_EXPENSES -> AccessModule.COSTS_EXPENSES;
            case REPORTING -> AccessModule.REPORTING;
            case AUDIT -> AccessModule.AUDIT;
            case PLATFORM, SECURITY -> throw new IllegalArgumentException("Solicitações deste módulo não são aceitas.");
        };
    }

    private ChangeOperation toChangeOperation(ChangeRequestOperation operation) {
        return switch (operation) {
            case CREATE -> ChangeOperation.CREATE;
            case UPDATE -> ChangeOperation.UPDATE;
            case CANCEL -> ChangeOperation.CANCEL;
        };
    }

    private Map<String, Object> auditData(ChangeRequest changeRequest) {
        Map<String, Object> changeRequestData = new HashMap<>();
        changeRequestData.put("module", changeRequest.getModule().name());
        changeRequestData.put("operation", changeRequest.getOperation().name());
        changeRequestData.put("entityType", changeRequest.getEntityType());
        changeRequestData.put("entityId", changeRequest.getEntityId() == null ? null : changeRequest.getEntityId().toString());
        changeRequestData.put("status", changeRequest.getStatus().name());
        changeRequestData.put("revision", changeRequest.getRevision());
        return changeRequestData;
    }
}
