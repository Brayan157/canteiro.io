package com.renovar.canteiro.io.governance.application;

import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.governance.application.undo.AuditUndoService;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.governance.domain.ChangeRequest;
import com.renovar.canteiro.io.governance.domain.ChangeRequestRepository;
import com.renovar.canteiro.io.governance.domain.ChangeRequestStatus;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import com.renovar.canteiro.io.tenancy.application.TenantContextHolder;
import com.renovar.canteiro.io.workforce.domain.WorkOperation;
import com.renovar.canteiro.io.workforce.domain.WorkforceRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class ChangeRequestDecisionService {

    private final TenantContextHolder tenantContextHolder;
    private final AccessAuthorizationService accessAuthorizationService;
    private final ChangeRequestRepository changeRequestRepository;
    private final AuditEventRecorder auditEventRecorder;
    private final Clock clock;
    private final List<ChangeRequestApprovalHandler> changeRequestApprovalHandlers;
    private final WorkforceRepository workforce;
    private final AuditUndoService undo;

    @Transactional
    public ChangeRequest approve(ApproveChangeRequestCommand command) {
        return approveWithAppliedEntity(command).changeRequest();
    }

    @Transactional
    public ChangeRequestDecisionResult approveWithAppliedEntity(ApproveChangeRequestCommand command) {
        ChangeRequest changeRequest = requirePendingRequest(command.changeRequestId(), WorkOperation.APPROVE);
        requireApprovalPermission(changeRequest.getModule(), AccessAction.APPROVE);
        var tenant = tenantContextHolder.requireCurrentTenant();
        preventSelfApproval(changeRequest, tenant.userId());
        Map<String, Object> beforeData = decisionAuditData(changeRequest);
        undo.requireUnchangedSinceRequest(changeRequest);
        changeRequest.approve(tenant.userId(), clock.instant(), command.decisionReason());
        AppliedChangeRequestEntity appliedEntity = applyApprovedChange(changeRequest);
        ChangeRequest decidedChangeRequest = changeRequestRepository.save(changeRequest);
        recordDecision(AuditAction.APPROVE, decidedChangeRequest, beforeData);
        return new ChangeRequestDecisionResult(decidedChangeRequest, appliedEntity);
    }

    @Transactional
    public ChangeRequest reject(RejectChangeRequestCommand command) {
        requireRejectionReason(command.decisionReason());
        ChangeRequest changeRequest = requirePendingRequest(command.changeRequestId(), WorkOperation.REJECT);
        requireApprovalPermission(changeRequest.getModule(), AccessAction.REJECT);
        var tenant = tenantContextHolder.requireCurrentTenant();
        preventSelfApproval(changeRequest, tenant.userId());
        Map<String, Object> beforeData = decisionAuditData(changeRequest);
        changeRequest.reject(tenant.userId(), clock.instant(), command.decisionReason());
        ChangeRequest decidedChangeRequest = changeRequestRepository.save(changeRequest);
        recordDecision(AuditAction.REJECT, decidedChangeRequest, beforeData);
        return decidedChangeRequest;
    }

    private ChangeRequest requirePendingRequest(UUID changeRequestId, WorkOperation operation) {
        var tenant = tenantContextHolder.requireCurrentTenant();
        ChangeRequest changeRequest = changeRequestRepository.findWithLockByIdAndCompanyId(changeRequestId, tenant.companyId())
                .orElseThrow(ChangeRequestNotFoundException::new);
        if (changeRequest.getModule() == AuditModule.WORK_DIARY) {
            UUID workId = UUID.fromString((String) changeRequest.getSnapshot().proposedData().values().get("workId"));
            if (!workforce.lockWork(tenant.companyId(), workId)
                    || !workforce.hasGrant(tenant.companyId(), workId, tenant.userId(), operation, clock.instant())) {
                throw new ChangeRequestNotFoundException();
            }
        }
        if (changeRequest.getStatus() != ChangeRequestStatus.PENDING) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ErrorCode.BUSINESS_RULE_VIOLATION,
                    "Esta solicitação já foi decidida."
            );
        }
        return changeRequest;
    }

    private void requireApprovalPermission(AuditModule module, AccessAction action) {
        if (module == AuditModule.VACATIONS || module == AuditModule.NOTICE_PERIODS) {
            accessAuthorizationService.requirePermission(toAccessModule(module), AccessAction.READ);
        }
        accessAuthorizationService.requirePermission(toAccessModule(module), action);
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
            case PLATFORM, SECURITY -> throw new AccessDeniedException("Usuário de empresa não pode decidir solicitações deste módulo.");
        };
    }

    private void preventSelfApproval(ChangeRequest changeRequest, UUID approverUserId) {
        if (changeRequest.getRequesterUserId().equals(approverUserId)) {
            throw new AccessDeniedException("Quem fez a solicitação não pode aprová-la nem recusá-la.");
        }
    }

    private void requireRejectionReason(String decisionReason) {
        if (decisionReason == null || decisionReason.isBlank()) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    ErrorCode.BUSINESS_RULE_VIOLATION,
                    "Informe o motivo para rejeitar a solicitação"
            );
        }
    }

    private void recordDecision(AuditAction action, ChangeRequest changeRequest, Map<String, Object> beforeData) {
        auditEventRecorder.recordDirectAction(
                changeRequest.getModule() == AuditModule.WORK_DIARY ? AuditModule.WORK_DIARY : AuditModule.AUDIT,
                action,
                "ChangeRequest",
                changeRequest.getId(),
                beforeData,
                decisionAuditData(changeRequest),
                changeRequest.getModule() == AuditModule.WORK_DIARY
                        ? Map.of("workId", changeRequest.getSnapshot().proposedData().values().get("workId"))
                        : Map.of("changeRequestModule", changeRequest.getModule().name())
        );
    }

    private AppliedChangeRequestEntity applyApprovedChange(ChangeRequest changeRequest) {
        return changeRequestApprovalHandlers.stream()
                .filter(handler -> handler.supports(changeRequest))
                .findFirst()
                .map(handler -> handler.applyAndDescribe(changeRequest))
                .orElse(null);
    }

    private Map<String, Object> decisionAuditData(ChangeRequest changeRequest) {
        Map<String, Object> data = new HashMap<>();
        data.put("status", changeRequest.getStatus().name());
        data.put("decidedByUserId", changeRequest.getDecidedByUserId() == null
                ? null
                : changeRequest.getDecidedByUserId().toString());
        data.put("decisionReason", changeRequest.getDecisionReason());
        data.put("decidedAt", changeRequest.getDecidedAt() == null ? null : changeRequest.getDecidedAt().toString());
        return data;
    }
}
