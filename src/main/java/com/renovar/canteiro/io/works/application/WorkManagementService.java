package com.renovar.canteiro.io.works.application;

import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.application.TenantResourceNotFoundException;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.access.domain.ChangeAuthorizationMode;
import com.renovar.canteiro.io.access.domain.ChangeOperation;
import com.renovar.canteiro.io.customers.domain.FinalCustomerRepository;
import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.governance.application.ChangeRequestService;
import com.renovar.canteiro.io.governance.application.CreateChangeRequestCommand;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.governance.domain.AuditPayload;
import com.renovar.canteiro.io.governance.domain.ChangeRequest;
import com.renovar.canteiro.io.governance.domain.ChangeRequestOperation;
import com.renovar.canteiro.io.governance.domain.ChangeRequestSnapshot;
import com.renovar.canteiro.io.tenancy.application.TenantContextHolder;
import com.renovar.canteiro.io.works.domain.Work;
import com.renovar.canteiro.io.works.domain.WorkExecutionLocationType;
import com.renovar.canteiro.io.works.domain.WorkRepository;
import com.renovar.canteiro.io.works.domain.WorkStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class WorkManagementService {

    private final TenantContextHolder tenantContextHolder;
    private final AccessAuthorizationService accessAuthorizationService;
    private final FinalCustomerRepository finalCustomerRepository;
    private final WorkRepository workRepository;
    private final ChangeRequestService changeRequestService;
    private final AuditEventRecorder auditEventRecorder;
    private final java.time.Clock clock;

    @Transactional
    public WorkChangeResult create(CreateWorkCommand command) {
        UUID companyId = tenantContextHolder.requireCurrentTenant().companyId();
        requireCurrentTenantCustomer(command.finalCustomerId(), companyId);
        ChangeAuthorizationMode mode = accessAuthorizationService.requireChangeAuthorization(
                AccessModule.WORKS, ChangeOperation.CREATE
        );
        validateCreation(companyId, command);
        if (mode == ChangeAuthorizationMode.REQUEST_APPROVAL) {
            ChangeRequest changeRequest = changeRequestService.create(new CreateChangeRequestCommand(
                    AuditModule.WORKS,
                    ChangeRequestOperation.CREATE,
                    "Work",
                    null,
                    0,
                    new ChangeRequestSnapshot(null, new AuditPayload(proposal(command))),
                    command.justification()
            ));
            return new WorkChangeResult(null, changeRequest, mode);
        }
        Work work = persist(companyId, command);
        auditEventRecorder.recordDirectAction(
                AuditModule.WORKS, AuditAction.CREATE, "Work", work.getId(), null, auditData(work), Map.of("origin", "direct")
        );
        return new WorkChangeResult(work, null, mode);
    }

    @Transactional(readOnly = true)
    public Work find(UUID workId) {
        accessAuthorizationService.requirePermission(AccessModule.WORKS, AccessAction.READ);
        UUID companyId = tenantContextHolder.requireCurrentTenant().companyId();
        return workRepository.findByIdAndCompanyId(workId, companyId)
                .orElseThrow(() -> new TenantResourceNotFoundException("Work"));
    }

    @Transactional(readOnly = true)
    public Page<Work> findAll(WorkFilter filter, Pageable pageable) {
        accessAuthorizationService.requirePermission(AccessModule.WORKS, AccessAction.READ);
        return workRepository.findByCompanyId(tenantContextHolder.requireCurrentTenant().companyId(), filter, pageable);
    }

    @Transactional
    public WorkChangeResult update(UUID workId, UpdateWorkCommand command) {
        return change(workId, command, false);
    }

    /** Desfazer da auditoria: única exceção à ordem das situações, para reverter um cancelamento ou encerramento errado. */
    @Transactional
    public WorkChangeResult restore(UUID workId, UpdateWorkCommand command) {
        return change(workId, command, true);
    }

    private WorkChangeResult change(UUID workId, UpdateWorkCommand command, boolean restoring) {
        UUID companyId = tenantContextHolder.requireCurrentTenant().companyId();
        Work current = workRepository.findByIdAndCompanyId(workId, companyId)
                .orElseThrow(() -> new TenantResourceNotFoundException("Work"));
        ChangeAuthorizationMode mode = accessAuthorizationService.requireChangeAuthorization(AccessModule.WORKS, ChangeOperation.UPDATE);
        Work proposed = current.updateProfile(command.name(), command.reference(), command.executionLocationType(),
                command.executionAddress(), command.status(), command.startedOn(), command.expectedCompletionOn(), command.completedOn());
        validateUpdate(current, proposed, restoring);
        if (mode == ChangeAuthorizationMode.REQUEST_APPROVAL) {
            ChangeRequest request = changeRequestService.create(new CreateChangeRequestCommand(AuditModule.WORKS,
                    ChangeRequestOperation.UPDATE, "Work", current.getId(), 0,
                    new ChangeRequestSnapshot(new AuditPayload(auditData(current)), new AuditPayload(proposal(command, restoring))),
                    command.justification()));
            return new WorkChangeResult(null, request, mode);
        }
        Work saved = workRepository.save(proposed);
        auditEventRecorder.recordUndoableAction(AuditModule.WORKS, AuditAction.UPDATE, "Work", saved.getId(),
                auditData(current), auditData(saved), Map.of("origin", "direct"), WorkUndoHandler.state(current), WorkUndoHandler.state(saved));
        return new WorkChangeResult(saved, null, mode);
    }

    @Transactional
    public void applyApprovedCreation(ChangeRequest changeRequest) {
        CreateWorkCommand command = fromProposal(changeRequest.getSnapshot().proposedData().values());
        requireCurrentTenantCustomer(command.finalCustomerId(), changeRequest.getCompanyId());
        validateCreation(changeRequest.getCompanyId(), command);
        Work work = persist(changeRequest.getCompanyId(), command);
        auditEventRecorder.recordDirectAction(
                AuditModule.WORKS, AuditAction.CREATE, "Work", work.getId(), null, auditData(work),
                Map.of("origin", "approved-change-request", "changeRequestId", changeRequest.getId().toString())
        );
    }

    @Transactional
    public void applyApprovedUpdate(ChangeRequest changeRequest) {
        Work current = workRepository.findByIdAndCompanyId(changeRequest.getEntityId(), changeRequest.getCompanyId())
                .orElseThrow(() -> new TenantResourceNotFoundException("Work"));
        UpdateWorkCommand command = updateFromProposal(changeRequest.getSnapshot().proposedData().values());
        Work proposed = current.updateProfile(command.name(), command.reference(), command.executionLocationType(),
                command.executionAddress(), command.status(), command.startedOn(), command.expectedCompletionOn(), command.completedOn());
        validateUpdate(current, proposed, Boolean.TRUE.equals(changeRequest.getSnapshot().proposedData().values().get("restore")));
        Work saved = workRepository.save(proposed);
        auditEventRecorder.recordUndoableAction(AuditModule.WORKS, AuditAction.UPDATE, "Work", saved.getId(),
                auditData(current), auditData(saved), Map.of("origin", "approved-change-request", "changeRequestId", changeRequest.getId().toString()),
                WorkUndoHandler.state(current), WorkUndoHandler.state(saved));
    }

    private void validateCreation(UUID companyId, CreateWorkCommand command) {
        WorkLifecycleRules.requireCoherent(command.status(), command.completedOn(), today());
        if (command.status() == WorkStatus.CANCELLED) {
            throw new com.renovar.canteiro.io.shared.api.error.ApiException(org.springframework.http.HttpStatus.CONFLICT,
                    com.renovar.canteiro.io.shared.api.error.ErrorCode.BUSINESS_RULE_VIOLATION,
                    "Não é possível cadastrar uma obra já cancelada.", java.util.List.of(), "WORK_STATUS_TRANSITION_NOT_ALLOWED");
        }
        requireAvailableReference(companyId, null, null, command.reference());
    }

    private void validateUpdate(Work current, Work proposed, boolean restoring) {
        if (!restoring) WorkLifecycleRules.requireTransition(current.getStatus(), proposed.getStatus());
        WorkLifecycleRules.requireCoherent(proposed.getStatus(), proposed.getCompletedOn(), today());
        requireAvailableReference(current.getCompanyId(), current.getId(), current.getReference(), proposed.getReference());
    }

    private void requireAvailableReference(UUID companyId, UUID workId, String previousReference, String reference) {
        String normalized = reference == null || reference.isBlank() ? null : reference.trim();
        // Mantém editáveis obras legadas que já compartilhavam a referência antes desta regra.
        if (normalized == null || (previousReference != null && previousReference.trim().equalsIgnoreCase(normalized))) return;
        if (workRepository.hasConflictingReferenceUnderCompanyLock(companyId, workId, normalized)) {
            String message = "Já existe uma obra com essa referência nesta empresa.";
            throw new com.renovar.canteiro.io.shared.api.error.ApiException(org.springframework.http.HttpStatus.CONFLICT,
                    com.renovar.canteiro.io.shared.api.error.ErrorCode.BUSINESS_RULE_VIOLATION, message,
                    java.util.List.of(new com.renovar.canteiro.io.shared.api.error.FieldViolation("reference", message)),
                    "WORK_REFERENCE_ALREADY_EXISTS");
        }
    }

    private LocalDate today() {
        return LocalDate.now(clock.withZone(WorkLifecycleRules.BUSINESS_ZONE));
    }

    private void requireCurrentTenantCustomer(UUID customerId, UUID companyId) {
        var customer = customerId == null ? null : finalCustomerRepository.findByIdAndCompanyId(customerId, companyId).orElse(null);
        if (customer == null) throw new TenantResourceNotFoundException("Final customer");
        if (!customer.isActive()) {
            throw new com.renovar.canteiro.io.shared.api.error.ApiException(org.springframework.http.HttpStatus.CONFLICT,
                    com.renovar.canteiro.io.shared.api.error.ErrorCode.BUSINESS_RULE_VIOLATION,
                    "O cliente está inativo. Reative o cliente antes de cadastrar uma obra para ele.", java.util.List.of(),
                    "CUSTOMER_INACTIVE");
        }
    }

    private Work persist(UUID companyId, CreateWorkCommand command) {
        return workRepository.save(Work.create(
                companyId, command.finalCustomerId(), command.name(), command.reference(), command.executionLocationType(),
                command.executionAddress(), command.status(), command.startedOn(), command.expectedCompletionOn(), command.completedOn()
        ));
    }

    private Map<String, Object> proposal(CreateWorkCommand command) {
        Map<String, Object> proposal = new HashMap<>();
        proposal.put("finalCustomerId", command.finalCustomerId().toString());
        proposal.put("name", command.name());
        proposal.put("reference", command.reference());
        proposal.put("executionLocationType", command.executionLocationType().name());
        proposal.put("executionAddress", command.executionAddress());
        proposal.put("status", command.status().name());
        proposal.put("startedOn", dateValue(command.startedOn()));
        proposal.put("expectedCompletionOn", dateValue(command.expectedCompletionOn()));
        proposal.put("completedOn", dateValue(command.completedOn()));
        return proposal;
    }

    private Map<String, Object> proposal(UpdateWorkCommand command, boolean restoring) {
        Map<String, Object> proposal = new HashMap<>();
        if (restoring) proposal.put("restore", true);
        proposal.put("name", command.name()); proposal.put("reference", command.reference());
        proposal.put("executionLocationType", command.executionLocationType().name());
        proposal.put("executionAddress", command.executionAddress()); proposal.put("status", command.status().name());
        proposal.put("startedOn", dateValue(command.startedOn()));
        proposal.put("expectedCompletionOn", dateValue(command.expectedCompletionOn()));
        proposal.put("completedOn", dateValue(command.completedOn()));
        return proposal;
    }

    private CreateWorkCommand fromProposal(Map<String, Object> proposal) {
        return new CreateWorkCommand(
                UUID.fromString((String) proposal.get("finalCustomerId")),
                (String) proposal.get("name"),
                (String) proposal.get("reference"),
                WorkExecutionLocationType.valueOf((String) proposal.get("executionLocationType")),
                (String) proposal.get("executionAddress"),
                WorkStatus.valueOf((String) proposal.get("status")),
                date((String) proposal.get("startedOn")),
                date((String) proposal.get("expectedCompletionOn")),
                date((String) proposal.get("completedOn")),
                null
        );
    }
    private UpdateWorkCommand updateFromProposal(Map<String, Object> proposal) {
        return new UpdateWorkCommand((String) proposal.get("name"), (String) proposal.get("reference"),
                WorkExecutionLocationType.valueOf((String) proposal.get("executionLocationType")),
                (String) proposal.get("executionAddress"), WorkStatus.valueOf((String) proposal.get("status")),
                date((String) proposal.get("startedOn")), date((String) proposal.get("expectedCompletionOn")),
                date((String) proposal.get("completedOn")), null);
    }

    private Map<String, Object> auditData(Work work) {
        return Map.of("finalCustomerId", work.getFinalCustomerId().toString(), "name", work.getName(),
                "status", work.getStatus().name(), "executionLocationType", work.getExecutionLocationType().name());
    }

    private String dateValue(LocalDate value) { return value == null ? null : value.toString(); }
    private LocalDate date(String value) { return value == null ? null : LocalDate.parse(value); }
}
