package com.renovar.canteiro.io.contracts.application;

import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.application.TenantResourceNotFoundException;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.access.domain.ChangeAuthorizationMode;
import com.renovar.canteiro.io.access.domain.ChangeOperation;
import com.renovar.canteiro.io.contracts.domain.ContractDiscount;
import com.renovar.canteiro.io.contracts.domain.ContractDiscountRepository;
import com.renovar.canteiro.io.contracts.domain.ContractNetAmount;
import com.renovar.canteiro.io.contracts.domain.ContractNetAmountCalculator;
import com.renovar.canteiro.io.contracts.domain.ContractRepository;
import com.renovar.canteiro.io.contracts.domain.ContractService;
import com.renovar.canteiro.io.contracts.domain.ContractServiceRepository;
import com.renovar.canteiro.io.contracts.domain.ContractServiceStatus;
import com.renovar.canteiro.io.contracts.domain.DiscountType;
import com.renovar.canteiro.io.contracts.domain.ServiceTemplateRepository;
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
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class ContractServiceManagementService {
    private final TenantContextHolder tenantContextHolder;
    private final AccessAuthorizationService accessAuthorizationService;
    private final ContractRepository contractRepository;
    private final ContractServiceRepository contractServiceRepository;
    private final ContractDiscountRepository contractDiscountRepository;
    private final ServiceTemplateRepository serviceTemplateRepository;
    private final ContractMeasurementAdjustmentAmountProvider measurementAdjustmentAmountProvider;
    private final ApprovedContractBillingAmountProvider approvedContractBillingAmountProvider;
    private final CalculateContractNetAmountUseCase calculateContractNetAmountUseCase;
    private final ChangeRequestService changeRequestService;
    private final AuditEventRecorder auditEventRecorder;
    private final ContractLifecycleService lifecycle;
    private final ContractDiscountRestrictionProvider discountRestrictions;

    @Transactional
    public ContractServiceChangeResult create(UUID contractId, ContractServiceCommand command) {
        UUID companyId = tenantContextHolder.requireCurrentTenant().companyId();
        var contract = lockLifecycleContract(companyId, contractId);
        ContractService proposed = newService(companyId, contractId, command);
        ChangeAuthorizationMode mode = contractChildAuthorization(AccessModule.SERVICES, ChangeOperation.CREATE);
        requireCreatableService(companyId, contractId, proposed);
        lifecycle.requireServiceStatus(contract, null, proposed);
        guardServiceChange(companyId, contractId, proposed, null, proposed.getDiscountType() != null);
        if (mode == ChangeAuthorizationMode.REQUEST_APPROVAL) {
            return requested(AuditModule.SERVICES, ChangeRequestOperation.CREATE, "ContractService", null, null,
                    proposal(contractId, command), command.justification(), mode);
        }
        ensureBillingLimit(companyId, contractId, proposed, null);
        ContractService saved = contractServiceRepository.save(proposed);
        ContractNetAmount totals = calculateContractNetAmountUseCase.calculate(companyId, contractId);
        auditEventRecorder.recordDirectAction(AuditModule.SERVICES, AuditAction.CREATE, "ContractService", saved.getId(),
                null, auditData(saved), Map.of("origin", "direct", "contractId", contractId.toString()));
        return new ContractServiceChangeResult(saved, totals, null, mode);
    }

    @Transactional
    public ContractServiceChangeResult update(UUID contractId, UUID serviceId, ContractServiceCommand command) {
        return update(contractId, serviceId, command, false);
    }

    @Transactional
    public ContractServiceChangeResult updateStatus(UUID contractId, UUID serviceId, ContractServiceStatus status, String justification) {
        UUID company = tenantContextHolder.requireCurrentTenant().companyId();
        lockLifecycleContract(company, contractId);
        var current = requireService(contractId, serviceId, company);
        return update(contractId, serviceId, statusCommand(current, status, justification), true);
    }

    private ContractServiceCommand statusCommand(ContractService current, ContractServiceStatus status, String justification) {
        return new ContractServiceCommand(current.getSourceServiceTemplateId(), current.getName(), current.getDescription(), status,
                current.getQuantity(), current.getUnitPrice(), null, null, justification);
    }

    private ContractServiceChangeResult update(UUID contractId, UUID serviceId, ContractServiceCommand command, boolean statusOnly) {
        UUID companyId = tenantContextHolder.requireCurrentTenant().companyId();
        var contract = lockLifecycleContract(companyId, contractId);
        ContractService current = requireService(contractId, serviceId, companyId);
        boolean cancelling = command.status() == ContractServiceStatus.CANCELLED && current.getStatus() != ContractServiceStatus.CANCELLED;
        ChangeAuthorizationMode mode = cancelling
                ? accessAuthorizationService.requireChangeAuthorization(AccessModule.SERVICES, ChangeOperation.CANCEL)
                : contractChildAuthorization(AccessModule.SERVICES, ChangeOperation.UPDATE);
        requireUnchangedSourceTemplate(current, command.sourceServiceTemplateId(), companyId);
        ContractService proposed = updateProfilePreservingDiscount(current, command);
        requireUniqueServiceName(companyId, contractId, current, proposed);
        lifecycle.requireServiceStatus(contract, current, proposed);
        guardServiceChange(companyId, contractId, proposed, current.getId(), proposed.getStatus() != ContractServiceStatus.CANCELLED && proposed.getNetAmount().compareTo(current.getNetAmount()) < 0);
        if (mode == ChangeAuthorizationMode.REQUEST_APPROVAL) {
            return requested(AuditModule.SERVICES, cancelling ? ChangeRequestOperation.CANCEL : ChangeRequestOperation.UPDATE, "ContractService", current.getId(), auditData(current),
                    statusOnly ? Map.of("contractId", contractId.toString(), "statusOnly", true, "status", command.status().name())
                            : proposal(contractId, command), command.justification(), mode);
        }
        ensureBillingLimit(companyId, contractId, proposed, current.getId());
        ContractService saved = contractServiceRepository.save(proposed);
        ContractNetAmount totals = calculateContractNetAmountUseCase.calculate(companyId, contractId);
        auditEventRecorder.recordDirectAction(AuditModule.SERVICES, cancelling ? AuditAction.CANCEL : AuditAction.UPDATE, "ContractService", saved.getId(),
                auditData(current), auditData(saved), Map.of("origin", "direct", "contractId", contractId.toString()));
        return new ContractServiceChangeResult(saved, totals, null, mode);
    }

    @Transactional
    public ContractServiceChangeResult setServiceDiscount(UUID contractId, UUID serviceId, DiscountType type, BigDecimal value,
                                                          String justification) {
        UUID companyId = tenantContextHolder.requireCurrentTenant().companyId();
        ChangeAuthorizationMode mode = contractChildAuthorization(AccessModule.DISCOUNTS, ChangeOperation.UPDATE);
        lockLifecycleContract(companyId, contractId);
        ContractService current = requireService(contractId, serviceId, companyId);
        ContractService proposed = current.withDiscount(type, value);
        guardServiceChange(companyId, contractId, proposed, current.getId(), true);
        Map<String, Object> proposal = discountProposal(type, value);
        proposal.put("contractId", contractId.toString());
        if (mode == ChangeAuthorizationMode.REQUEST_APPROVAL) {
            return requested(AuditModule.DISCOUNTS, ChangeRequestOperation.UPDATE, "ContractServiceDiscount", current.getId(),
                    auditData(current), proposal, justification, mode);
        }
        ensureBillingLimit(companyId, contractId, proposed, current.getId());
        ContractService saved = contractServiceRepository.save(proposed);
        ContractNetAmount totals = calculateContractNetAmountUseCase.calculate(companyId, contractId);
        auditEventRecorder.recordDirectAction(AuditModule.DISCOUNTS, AuditAction.UPDATE, "ContractServiceDiscount", saved.getId(),
                auditData(current), auditData(saved), Map.of("origin", "direct", "contractId", contractId.toString()));
        return new ContractServiceChangeResult(saved, totals, null, mode);
    }

    @Transactional
    public ContractServiceChangeResult setContractDiscount(UUID contractId, DiscountType type, BigDecimal value, String justification) {
        UUID companyId = tenantContextHolder.requireCurrentTenant().companyId();
        requireContract(contractId, companyId);
        ChangeAuthorizationMode mode = contractChildAuthorization(AccessModule.DISCOUNTS, ChangeOperation.UPDATE);
        lockLifecycleContract(companyId, contractId);
        ContractDiscount current = contractDiscountRepository.findActiveByContractIdAndCompanyId(contractId, companyId).orElse(null);
        if (mode == ChangeAuthorizationMode.REQUEST_APPROVAL) {
            guardContractDiscount(companyId, contractId, type, value);
            return requested(AuditModule.DISCOUNTS, ChangeRequestOperation.UPDATE, "ContractDiscount", contractId,
                    current == null ? null : discountAuditData(current), discountProposal(type, value), justification, mode);
        }
        ContractDiscount saved = setContractDiscountDirect(companyId, contractId, type, value);
        ContractNetAmount totals = calculateContractNetAmountUseCase.calculate(companyId, contractId);
        auditEventRecorder.recordDirectAction(AuditModule.DISCOUNTS, AuditAction.UPDATE, "ContractDiscount", contractId,
                current == null ? null : discountAuditData(current), discountAuditData(saved), Map.of("origin", "direct"));
        return new ContractServiceChangeResult(null, totals, null, mode);
    }

    @Transactional
    public ContractServiceChangeResult reverseServiceDiscount(UUID contractId, UUID serviceId, String justification) {
        UUID companyId = tenantContextHolder.requireCurrentTenant().companyId();
        ChangeAuthorizationMode mode = accessAuthorizationService.requireChangeAuthorization(AccessModule.DISCOUNTS, ChangeOperation.CANCEL);
        lockDirectChange(companyId, contractId, mode);
        ContractService current = requireService(contractId, serviceId, companyId);
        requireActiveServiceDiscount(current);
        Map<String, Object> proposal = new HashMap<>();
        proposal.put("contractId", contractId.toString());
        proposal.put("reversal", true);
        if (mode == ChangeAuthorizationMode.REQUEST_APPROVAL) {
            return requested(AuditModule.DISCOUNTS, ChangeRequestOperation.CANCEL, "ContractServiceDiscount", current.getId(),
                    auditData(current), proposal, justification, mode);
        }
        ContractService proposed = current.withDiscount(null, null);
        ensureBillingLimit(companyId, contractId, proposed, current.getId());
        ContractService saved = contractServiceRepository.save(proposed);
        ContractNetAmount totals = calculateContractNetAmountUseCase.calculate(companyId, contractId);
        auditEventRecorder.recordDirectAction(AuditModule.DISCOUNTS, AuditAction.CANCEL, "ContractServiceDiscount", saved.getId(),
                auditData(current), auditData(saved), Map.of("origin", "direct", "contractId", contractId.toString(), "reversal", true));
        return new ContractServiceChangeResult(saved, totals, null, mode);
    }

    @Transactional
    public ContractServiceChangeResult reverseContractDiscount(UUID contractId, String justification) {
        UUID companyId = tenantContextHolder.requireCurrentTenant().companyId();
        requireContract(contractId, companyId);
        ChangeAuthorizationMode mode = accessAuthorizationService.requireChangeAuthorization(AccessModule.DISCOUNTS, ChangeOperation.CANCEL);
        lockDirectChange(companyId, contractId, mode);
        ContractDiscount current = contractDiscountRepository.findActiveByContractIdAndCompanyId(contractId, companyId)
                .orElseThrow(() -> new IllegalStateException("Contract has no active discount to reverse"));
        if (mode == ChangeAuthorizationMode.REQUEST_APPROVAL) {
            Map<String, Object> proposal = new HashMap<>();
            proposal.put("reversal", true);
            return requested(AuditModule.DISCOUNTS, ChangeRequestOperation.CANCEL, "ContractDiscount", contractId,
                    discountAuditData(current), proposal, justification, mode);
        }
        ContractDiscount reversed = reverseContractDiscountDirect(companyId, contractId, current);
        ContractNetAmount totals = calculateContractNetAmountUseCase.calculate(companyId, contractId);
        auditEventRecorder.recordDirectAction(AuditModule.DISCOUNTS, AuditAction.CANCEL, "ContractDiscount", contractId,
                discountAuditData(current), discountAuditData(reversed), Map.of("origin", "direct", "reversal", true));
        return new ContractServiceChangeResult(null, totals, null, mode);
    }

    @Transactional
    public void applyApprovedServiceCreation(ChangeRequest request) {
        ContractServiceCommand command = commandFromProposal(request.getSnapshot().proposedData().values());
        UUID contractId = UUID.fromString((String) request.getSnapshot().proposedData().values().get("contractId"));
        ContractService proposed = newService(request.getCompanyId(), contractId, command);
        var contract = lockLifecycleContract(request.getCompanyId(), contractId);
        requireCreatableService(request.getCompanyId(), contractId, proposed);
        lifecycle.requireServiceStatus(contract, null, proposed);
        guardServiceChange(request.getCompanyId(), contractId, proposed, null, proposed.getDiscountType() != null);
        ensureBillingLimit(request.getCompanyId(), contractId, proposed, null);
        ContractService saved = contractServiceRepository.save(proposed);
        auditEventRecorder.recordDirectAction(AuditModule.SERVICES, AuditAction.CREATE, "ContractService", saved.getId(), null,
                auditData(saved), Map.of("origin", "approved-change-request", "changeRequestId", request.getId().toString()));
    }

    @Transactional
    public void applyApprovedServiceUpdate(ChangeRequest request) {
        UUID contractId = UUID.fromString((String) request.getSnapshot().proposedData().values().get("contractId"));
        var contract = lockLifecycleContract(request.getCompanyId(), contractId);
        ContractService current = requireService(contractId, request.getEntityId(), request.getCompanyId());
        var values = request.getSnapshot().proposedData().values();
        ContractServiceCommand command = Boolean.TRUE.equals(values.get("statusOnly"))
                ? statusCommand(current, ContractServiceStatus.valueOf((String) values.get("status")), null) : commandFromProposal(values);
        requireUnchangedSourceTemplate(current, command.sourceServiceTemplateId(), request.getCompanyId());
        ContractService proposed = updateProfilePreservingDiscount(current, command);
        requireUniqueServiceName(request.getCompanyId(), contractId, current, proposed);
        if (current.getStatus() != ContractServiceStatus.CANCELLED && proposed.getStatus() == ContractServiceStatus.CANCELLED
                && request.getOperation() != ChangeRequestOperation.CANCEL) ContractLifecycleService.reject("CANCELLATION_REQUIRES_CANCEL_AUTHORIZATION");
        lifecycle.requireServiceStatus(contract, current, proposed);
        guardServiceChange(request.getCompanyId(), contractId, proposed, current.getId(), proposed.getStatus() != ContractServiceStatus.CANCELLED && proposed.getNetAmount().compareTo(current.getNetAmount()) < 0);
        ensureBillingLimit(request.getCompanyId(), contractId, proposed, current.getId());
        ContractService saved = contractServiceRepository.save(proposed);
        auditEventRecorder.recordDirectAction(AuditModule.SERVICES, request.getOperation() == ChangeRequestOperation.CANCEL ? AuditAction.CANCEL : AuditAction.UPDATE, "ContractService", saved.getId(), auditData(current),
                auditData(saved), Map.of("origin", "approved-change-request", "changeRequestId", request.getId().toString()));
    }

    @Transactional
    public void applyApprovedServiceDiscount(ChangeRequest request) {
        UUID contractId = UUID.fromString((String) request.getSnapshot().proposedData().values().get("contractId"));
        lockContract(request.getCompanyId(), contractId);
        ContractService current = requireService(contractId, request.getEntityId(), request.getCompanyId());
        ContractService proposed = current.withDiscount(DiscountType.valueOf((String) request.getSnapshot().proposedData().values().get("discountType")),
                new BigDecimal((String) request.getSnapshot().proposedData().values().get("discountValue")));
        guardServiceChange(request.getCompanyId(), contractId, proposed, current.getId(), true);
        ensureBillingLimit(request.getCompanyId(), contractId, proposed, current.getId());
        ContractService saved = contractServiceRepository.save(proposed);
        auditEventRecorder.recordDirectAction(AuditModule.DISCOUNTS, AuditAction.UPDATE, "ContractServiceDiscount", saved.getId(), auditData(current),
                auditData(saved), Map.of("origin", "approved-change-request", "changeRequestId", request.getId().toString()));
    }

    @Transactional
    public void applyApprovedContractDiscount(ChangeRequest request) {
        UUID contractId = request.getEntityId();
        lockContract(request.getCompanyId(), contractId);
        ContractDiscount current = contractDiscountRepository.findActiveByContractIdAndCompanyId(contractId, request.getCompanyId()).orElse(null);
        ContractDiscount saved = setContractDiscountDirect(request.getCompanyId(), contractId,
                DiscountType.valueOf((String) request.getSnapshot().proposedData().values().get("discountType")),
                new BigDecimal((String) request.getSnapshot().proposedData().values().get("discountValue")));
        auditEventRecorder.recordDirectAction(AuditModule.DISCOUNTS, AuditAction.UPDATE, "ContractDiscount", contractId,
                current == null ? null : discountAuditData(current), discountAuditData(saved),
                Map.of("origin", "approved-change-request", "changeRequestId", request.getId().toString()));
    }

    @Transactional
    public void applyApprovedServiceDiscountReversal(ChangeRequest request) {
        UUID contractId = UUID.fromString((String) request.getSnapshot().proposedData().values().get("contractId"));
        lockContract(request.getCompanyId(), contractId);
        ContractService current = requireService(contractId, request.getEntityId(), request.getCompanyId());
        requireActiveServiceDiscount(current);
        ContractService proposed = current.withDiscount(null, null);
        ensureBillingLimit(request.getCompanyId(), contractId, proposed, current.getId());
        ContractService saved = contractServiceRepository.save(proposed);
        auditEventRecorder.recordDirectAction(AuditModule.DISCOUNTS, AuditAction.CANCEL, "ContractServiceDiscount", saved.getId(),
                auditData(current), auditData(saved), Map.of("origin", "approved-change-request", "changeRequestId", request.getId().toString(), "reversal", true));
    }

    @Transactional
    public void applyApprovedContractDiscountReversal(ChangeRequest request) {
        UUID contractId = request.getEntityId();
        lockContract(request.getCompanyId(), contractId);
        ContractDiscount current = contractDiscountRepository.findActiveByContractIdAndCompanyId(contractId, request.getCompanyId())
                .orElseThrow(() -> new IllegalStateException("Contract has no active discount to reverse"));
        ContractDiscount reversed = reverseContractDiscountDirect(request.getCompanyId(), contractId, current);
        auditEventRecorder.recordDirectAction(AuditModule.DISCOUNTS, AuditAction.CANCEL, "ContractDiscount", contractId,
                discountAuditData(current), discountAuditData(reversed),
                Map.of("origin", "approved-change-request", "changeRequestId", request.getId().toString(), "reversal", true));
    }

    private com.renovar.canteiro.io.contracts.domain.Contract lockLifecycleContract(UUID company, UUID contract) {
        return contractRepository.findByIdAndCompanyIdWithCancellationCheckLock(contract, company)
                .orElseThrow(() -> new TenantResourceNotFoundException("Contract"));
    }

    private ContractService updateProfilePreservingDiscount(ContractService current, ContractServiceCommand command) {
        if ((command.discountType() == null) != (command.discountValue() == null)) {
            throw new IllegalArgumentException("Contract service discount type and value must be provided together");
        }
        if (command.discountType() != null && (command.discountType() != current.getDiscountType()
                || current.getDiscountValue() == null || command.discountValue().compareTo(current.getDiscountValue()) != 0)) {
            throw new com.renovar.canteiro.io.shared.api.error.ApiException(org.springframework.http.HttpStatus.CONFLICT,
                    com.renovar.canteiro.io.shared.api.error.ErrorCode.BUSINESS_RULE_VIOLATION,
                    "Use the dedicated service discount operation to change the current discount", List.of(),
                    "SERVICE_DISCOUNT_CHANGE_REQUIRES_DEDICATED_OPERATION");
        }
        // Missing/null fields are not a reversal. Approval preserves the current discount, not the proposal snapshot.
        return current.updateProfile(command.name(), command.description(), command.status(), command.quantity(), command.unitPrice());
    }

    private ContractDiscount setContractDiscountDirect(UUID companyId, UUID contractId, DiscountType type, BigDecimal value) {
        contractRepository.findByIdAndCompanyIdWithBillingLock(contractId, companyId).orElseThrow(() -> new TenantResourceNotFoundException("Contract"));
        ContractDiscount discount = ContractDiscount.create(companyId, contractId, type, value);
        ContractNetAmount proposed = ContractNetAmountCalculator.calculate(contractServiceRepository.findByContractIdAndCompanyId(contractId, companyId),
                discount, measurementAdjustmentAmountProvider.approvedAmount(companyId, contractId));
        requireDiscountRestriction(companyId, contractId, proposed.netAmount(), true);
        if (proposed.netAmount().compareTo(approvedContractBillingAmountProvider.approvedNetAmount(companyId, contractId)) < 0) {
            throw new IllegalStateException("Contract net amount must not be lower than its approved billing amount");
        }
        requireDiscountBacking(companyId, contractId, proposed.contractDiscountAmount());
        return contractDiscountRepository.save(discount);
    }

    private void lockDirectChange(UUID companyId, UUID contractId, ChangeAuthorizationMode mode) {
        if (mode == ChangeAuthorizationMode.DIRECT) lockContract(companyId, contractId);
    }

    private void lockContract(UUID companyId, UUID contractId) {
        contractRepository.findByIdAndCompanyIdWithBillingLock(contractId, companyId)
                .orElseThrow(() -> new TenantResourceNotFoundException("Contract"));
    }

    private ContractDiscount reverseContractDiscountDirect(UUID companyId, UUID contractId, ContractDiscount current) {
        contractRepository.findByIdAndCompanyIdWithBillingLock(contractId, companyId)
                .orElseThrow(() -> new TenantResourceNotFoundException("Contract"));
        requireDiscountBacking(companyId, contractId, BigDecimal.ZERO);
        return contractDiscountRepository.save(current.reverse());
    }

    private ContractServiceChangeResult requested(AuditModule module, ChangeRequestOperation operation, String entityType, UUID entityId,
                                                   Map<String, Object> before, Map<String, Object> proposed, String justification,
                                                   ChangeAuthorizationMode mode) {
        CreateChangeRequestCommand command = new CreateChangeRequestCommand(module, operation, entityType, entityId, 0,
                new ChangeRequestSnapshot(before == null ? null : new AuditPayload(before), new AuditPayload(proposed)), justification);
        ChangeOperation accessOperation = switch (operation) {
            case CREATE -> ChangeOperation.CREATE;
            case UPDATE -> ChangeOperation.UPDATE;
            case CANCEL -> ChangeOperation.CANCEL;
        };
        boolean ownModuleAuthority = accessAuthorizationService
                .changeAuthorizationIfAllowed(AccessModule.valueOf(module.name()), accessOperation).isPresent();
        ChangeRequest request = ownModuleAuthority
                ? changeRequestService.create(command)
                : changeRequestService.createDelegatedByContractUpdateRequest(command);
        return new ContractServiceChangeResult(null, null, request, mode);
    }

    /**
     * Decisão do usuário (08/12/2026): quem pode solicitar alteração do contrato (CONTRACTS.REQUEST_UPDATE)
     * também pode solicitar serviço e desconto. Isso só cria solicitação (202); a aplicação continua exigindo
     * um aprovador do módulo de serviços/descontos e nunca concede alçada direta.
     */
    private ChangeAuthorizationMode contractChildAuthorization(AccessModule module, ChangeOperation operation) {
        return accessAuthorizationService.changeAuthorizationIfAllowed(module, operation)
                .or(() -> accessAuthorizationService.hasPermission(AccessModule.CONTRACTS,
                        com.renovar.canteiro.io.access.domain.AccessAction.REQUEST_UPDATE)
                        ? java.util.Optional.of(ChangeAuthorizationMode.REQUEST_APPROVAL) : java.util.Optional.empty())
                .orElseThrow(() -> new org.springframework.security.access.AccessDeniedException(
                        "The authenticated user does not have the required permission"));
    }

    private void requireCreatableService(UUID companyId, UUID contractId, ContractService proposed) {
        if (proposed.getStatus() == ContractServiceStatus.CANCELLED) {
            serviceRule("SERVICE_CREATION_STATUS_NOT_ALLOWED", "status", "Um serviço novo não pode ser criado já cancelado.");
        }
        requireUniqueServiceName(companyId, contractId, null, proposed);
    }

    /** Nome do serviço é único entre os serviços não cancelados do contrato (sem diferenciar maiúsculas e espaços nas pontas). */
    private void requireUniqueServiceName(UUID companyId, UUID contractId, ContractService current, ContractService proposed) {
        if (proposed.getStatus() == ContractServiceStatus.CANCELLED) return;
        String name = proposed.getName().trim();
        boolean unchanged = current != null && current.getName().trim().equalsIgnoreCase(name)
                && current.getStatus() != ContractServiceStatus.CANCELLED;
        if (unchanged) return;
        boolean duplicated = contractServiceRepository.findByContractIdAndCompanyId(contractId, companyId).stream()
                .filter(other -> current == null || !other.getId().equals(current.getId()))
                .filter(other -> other.getStatus() != ContractServiceStatus.CANCELLED)
                .anyMatch(other -> other.getName().trim().equalsIgnoreCase(name));
        if (duplicated) {
            serviceRule("SERVICE_NAME_ALREADY_EXISTS", "name", "Já existe um serviço com esse nome neste contrato.");
        }
    }

    private static void serviceRule(String reason, String field, String message) {
        throw new com.renovar.canteiro.io.shared.api.error.ApiException(org.springframework.http.HttpStatus.CONFLICT,
                com.renovar.canteiro.io.shared.api.error.ErrorCode.BUSINESS_RULE_VIOLATION, message,
                List.of(new com.renovar.canteiro.io.shared.api.error.FieldViolation(field, message)), reason);
    }

    private ContractService newService(UUID companyId, UUID contractId, ContractServiceCommand command) {
        requireSourceTemplate(command.sourceServiceTemplateId(), companyId);
        return ContractService.create(companyId, contractId, command.sourceServiceTemplateId(), command.name(), command.description(), command.status(), command.quantity(),
                command.unitPrice(), command.discountType(), command.discountValue());
    }

    private ContractService requireService(UUID contractId, UUID serviceId, UUID companyId) {
        requireContract(contractId, companyId);
        ContractService service = contractServiceRepository.findByIdAndCompanyId(serviceId, companyId)
                .orElseThrow(() -> new TenantResourceNotFoundException("Contract service"));
        if (!service.getContractId().equals(contractId)) throw new TenantResourceNotFoundException("Contract service");
        return service;
    }

    private void requireContract(UUID contractId, UUID companyId) {
        if (contractRepository.findByIdAndCompanyId(contractId, companyId).isEmpty()) throw new TenantResourceNotFoundException("Contract");
    }

    private void requireSourceTemplate(UUID sourceServiceTemplateId, UUID companyId) {
        if (sourceServiceTemplateId != null && serviceTemplateRepository.findByIdAndCompanyId(sourceServiceTemplateId, companyId).isEmpty()) {
            throw new TenantResourceNotFoundException("Service template");
        }
    }

    private void requireUnchangedSourceTemplate(ContractService current, UUID sourceServiceTemplateId, UUID companyId) {
        if (sourceServiceTemplateId != null && !sourceServiceTemplateId.equals(current.getSourceServiceTemplateId())) {
            requireSourceTemplate(sourceServiceTemplateId, companyId);
            throw new IllegalArgumentException("Contract service source template cannot be changed");
        }
    }

    private void requireDiscountRestriction(UUID company, UUID contract, BigDecimal proposedNet, boolean grantingDiscount) {
        discountRestrictions.lockInputs(company, contract);
        String reason = discountRestrictions.restriction(company, contract, proposedNet, grantingDiscount);
        if (reason != null) ContractLifecycleService.reject(reason);
    }

    private void guardContractDiscount(UUID company, UUID contract, DiscountType type, BigDecimal value) {
        var amount = ContractNetAmountCalculator.calculate(contractServiceRepository.findByContractIdAndCompanyId(contract, company),
                ContractDiscount.create(company, contract, type, value), measurementAdjustmentAmountProvider.approvedAmount(company, contract));
        requireDiscountRestriction(company, contract, amount.netAmount(), true);
    }

    private void guardServiceChange(UUID company, UUID contract, ContractService proposed, UUID replacing, boolean grantingDiscount) {
        var projected = new ArrayList<>(contractServiceRepository.findByContractIdAndCompanyId(contract, company));
        if (replacing == null) projected.add(proposed); else projected.replaceAll(s -> s.getId().equals(replacing) ? proposed : s);
        var amount = calculateContractNetAmountUseCase.calculateWithServices(company, contract, projected);
        requireDiscountRestriction(company, contract, amount.netAmount(), grantingDiscount);
    }

    private void ensureBillingLimit(UUID companyId, UUID contractId, ContractService proposed, UUID replacingId) {
        // All commercial writers serialize against billing/composition on the same versioned aggregate.
        contractRepository.findByIdAndCompanyIdWithBillingLock(contractId, companyId)
                .orElseThrow(() -> new TenantResourceNotFoundException("Contract"));
        if (proposed.getStatus() == ContractServiceStatus.CANCELLED && proposed.getMeasurementCompositionAmount().signum() != 0) {
            throw new IllegalStateException("Reverse accepted measurement compositions before cancelling their contract service");
        }
        if (proposed.getStatus() == ContractServiceStatus.DRAFT && proposed.getMeasurementCompositionAmount().signum() != 0) {
            throw new IllegalStateException("Serviço com medição aceita composta não pode voltar para rascunho.");
        }
        BigDecimal available = proposed.getStatus().countsCommercially() ? proposed.getEffectiveNetAmount() : BigDecimal.ZERO;
        BigDecimal committed = replacingId == null ? BigDecimal.ZERO : approvedContractBillingAmountProvider.approvedServiceAmounts(companyId, contractId)
                .getOrDefault(proposed.getId(), BigDecimal.ZERO);
        if (available.compareTo(committed) < 0) {
            throw new IllegalStateException("Service net amount must not be lower than its approved service billing amount");
        }
        BigDecimal baseCommitted = replacingId == null ? BigDecimal.ZERO : approvedContractBillingAmountProvider.approvedBaseServiceAmounts(companyId, contractId)
                .getOrDefault(proposed.getId(), BigDecimal.ZERO);
        if (proposed.getNetAmount().compareTo(baseCommitted) < 0) {
            throw new IllegalStateException("Negotiated service base must cover active billing allocations without measurement origin");
        }
        List<ContractService> services = new ArrayList<>(contractServiceRepository.findByContractIdAndCompanyId(contractId, companyId));
        if (replacingId == null) services.add(proposed); else services.replaceAll(service -> service.getId().equals(replacingId) ? proposed : service);
        ContractNetAmount amount = ContractNetAmountCalculator.calculate(services,
                contractDiscountRepository.findActiveByContractIdAndCompanyId(contractId, companyId).orElse(null),
                measurementAdjustmentAmountProvider.approvedAmount(companyId, contractId));
        requireDiscountRestriction(companyId, contractId, amount.netAmount(), false);
        if (amount.netAmount().compareTo(approvedContractBillingAmountProvider.approvedNetAmount(companyId, contractId)) < 0) {
            throw new IllegalStateException("Contract net amount must not be lower than its approved billing amount");
        }
        requireDiscountBacking(companyId, contractId, amount.contractDiscountAmount());
    }

    private void requireDiscountBacking(UUID companyId, UUID contractId, BigDecimal discount) {
        if (discount.compareTo(approvedContractBillingAmountProvider.approvedDiscountAmount(companyId, contractId)) < 0) {
            throw new IllegalStateException("Reverse active contract discount allocations before reducing or reversing their backing discount");
        }
    }

    private Map<String, Object> proposal(UUID contractId, ContractServiceCommand command) {
        Map<String, Object> values = new HashMap<>();
        values.put("contractId", contractId.toString());
        values.put("sourceServiceTemplateId", command.sourceServiceTemplateId() == null ? null : command.sourceServiceTemplateId().toString());
        values.put("name", command.name()); values.put("description", command.description()); values.put("status", command.status().name());
        values.put("quantity", command.quantity().toPlainString()); values.put("unitPrice", command.unitPrice().toPlainString());
        values.put("discountType", command.discountType() == null ? null : command.discountType().name());
        values.put("discountValue", command.discountValue() == null ? null : command.discountValue().toPlainString());
        return values;
    }

    private Map<String, Object> discountProposal(DiscountType type, BigDecimal value) {
        return new HashMap<>(Map.of("discountType", type.name(), "discountValue", value.toPlainString()));
    }

    private ContractServiceCommand commandFromProposal(Map<String, Object> values) {
        String type = (String) values.get("discountType");
        String value = (String) values.get("discountValue");
        String sourceTemplateId = (String) values.get("sourceServiceTemplateId");
        return new ContractServiceCommand(sourceTemplateId == null ? null : UUID.fromString(sourceTemplateId), (String) values.get("name"), (String) values.get("description"),
                com.renovar.canteiro.io.contracts.domain.ContractServiceStatus.valueOf((String) values.get("status")),
                new BigDecimal((String) values.get("quantity")), new BigDecimal((String) values.get("unitPrice")),
                type == null ? null : DiscountType.valueOf(type), value == null ? null : new BigDecimal(value), null);
    }

    private Map<String, Object> auditData(ContractService service) {
        return Map.of("contractId", service.getContractId().toString(), "name", service.getName(), "status", service.getStatus().name(),
                "quantity", service.getQuantity().toPlainString(), "unitPrice", service.getUnitPrice().toPlainString(),
                "discountType", service.getDiscountType() == null ? "NONE" : service.getDiscountType().name(),
                "netAmount", service.getNetAmount().toPlainString());
    }

    private Map<String, Object> discountAuditData(ContractDiscount discount) {
        return Map.of("discountType", discount.getDiscountType().name(), "discountValue", discount.getDiscountValue().toPlainString(),
                "active", discount.isActive());
    }

    private void requireActiveServiceDiscount(ContractService service) {
        if (service.getDiscountType() == null) {
            throw new IllegalStateException("Contract service has no active discount to reverse");
        }
    }
}
