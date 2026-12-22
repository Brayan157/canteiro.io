package com.renovar.canteiro.io.customers.application;

import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.application.TenantResourceNotFoundException;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.access.domain.ChangeAuthorizationMode;
import com.renovar.canteiro.io.access.domain.ChangeOperation;
import com.renovar.canteiro.io.customers.domain.FinalCustomer;
import com.renovar.canteiro.io.customers.domain.FinalCustomerAddress;
import com.renovar.canteiro.io.customers.domain.FinalCustomerAddressRepository;
import com.renovar.canteiro.io.customers.domain.FinalCustomerContact;
import com.renovar.canteiro.io.customers.domain.FinalCustomerContactRepository;
import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.governance.application.ChangeRequestService;
import com.renovar.canteiro.io.governance.application.CreateChangeRequestCommand;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.governance.domain.AuditPayload;
import com.renovar.canteiro.io.governance.domain.ChangeRequest;
import com.renovar.canteiro.io.governance.domain.ChangeRequestOperation;
import com.renovar.canteiro.io.governance.domain.ChangeRequestSnapshot;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import com.renovar.canteiro.io.tenancy.application.TenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Estado completo do cliente e de seus contatos e endereços, e a volta dos contatos e endereços a um estado anterior. */
@Service
@RequiredArgsConstructor
public class FinalCustomerRecordRestoration {
    static final String PRIMARY = "primaryId";
    private static final String RESTORE = "restore";

    private final TenantContextHolder tenantContextHolder;
    private final AccessAuthorizationService authorizationService;
    private final FinalCustomerContactRepository contactRepository;
    private final FinalCustomerAddressRepository addressRepository;
    private final ChangeRequestService changeRequestService;
    private final AuditEventRecorder auditEventRecorder;

    static Map<String, Object> state(FinalCustomer customer) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("customerType", customer.getCustomerType().name());
        state.put("name", customer.getName());
        state.put("document", customer.getDocument());
        state.put("active", customer.isActive());
        return state;
    }

    static boolean isRestoration(ChangeRequest request) {
        return Boolean.TRUE.equals(request.getSnapshot().proposedData().values().get(RESTORE));
    }

    /** Desativar pede a alçada de cancelar; todo o resto, a de alterar. */
    static ChangeOperation operation(boolean currentlyActive, Map<String, Object> target) {
        return currentlyActive && !Boolean.TRUE.equals(target.get("active")) ? ChangeOperation.CANCEL : ChangeOperation.UPDATE;
    }

    @Transactional
    public void applyApproved(ChangeRequest request) {
        Map<String, Object> target = request.getSnapshot().proposedData().values();
        Map<String, Object> metadata = Map.of("customerId", target.get("customerId"), "origin", "approved-change-request",
                "changeRequestId", request.getId().toString());
        if ("FinalCustomerContact".equals(request.getEntityType())) {
            applyContact(contact(request.getCompanyId(), request.getEntityId()), target, metadata);
        } else {
            applyAddress(address(request.getCompanyId(), request.getEntityId()), target, metadata);
        }
    }

    /** O principal entra como o registro que ocupa o lugar, para o Desfazer devolver a posição a quem a tinha. */
    @Transactional(readOnly = true)
    public Map<String, Object> state(FinalCustomerContact contact) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("name", contact.getName());
        state.put("email", contact.getEmail());
        state.put("phone", contact.getPhone());
        state.put("active", contact.isActive());
        state.put(PRIMARY, contactRepository.findByFinalCustomerIdAndCompanyId(contact.getFinalCustomerId(), contact.getCompanyId()).stream()
                .filter(other -> other.isActive() && other.isPrimaryContact()).findFirst()
                .map(other -> other.getId().toString()).orElse(null));
        return state;
    }

    void recordContact(AuditAction action, FinalCustomerContact current, FinalCustomerContact saved, Map<String, Object> before,
                       Map<String, Object> metadata) {
        auditEventRecorder.recordUndoableAction(AuditModule.CUSTOMERS, action, "FinalCustomerContact", saved.getId(),
                contactAuditData(current), contactAuditData(saved), metadata, before, state(saved));
    }

    @Transactional
    public ChangeRequest restoreContact(UUID contactId, Map<String, Object> target, String reason) {
        FinalCustomerContact current = contact(tenantContextHolder.requireCurrentTenant().companyId(), contactId);
        ChangeOperation operation = operation(current.isActive(), target);
        if (authorizationService.requireChangeAuthorization(AccessModule.CUSTOMERS, operation) == ChangeAuthorizationMode.REQUEST_APPROVAL) {
            return request(operation, "FinalCustomerContact", contactId, current.getFinalCustomerId(), contactAuditData(current), target, reason);
        }
        applyContact(current, target, Map.of("customerId", current.getFinalCustomerId().toString(), "origin", "direct"));
        return null;
    }

    private void applyContact(FinalCustomerContact current, Map<String, Object> target, Map<String, Object> metadata) {
        UUID companyId = current.getCompanyId();
        Map<String, Object> before = state(current);
        boolean active = Boolean.TRUE.equals(target.get("active"));
        String primaryId = text(target, PRIMARY);
        boolean primary = active && current.getId().toString().equals(primaryId);
        contactRepository.findByFinalCustomerIdAndCompanyId(current.getFinalCustomerId(), companyId).stream()
                .filter(other -> other.isPrimaryContact() && !other.getId().toString().equals(primaryId) && !other.getId().equals(current.getId()))
                .forEach(other -> contactRepository.save(other.withPrimaryContact(false)));
        FinalCustomerContact saved = contactRepository.save(FinalCustomerContact.rehydrate(current.getId(), companyId, current.getFinalCustomerId(),
                text(target, "name"), text(target, "email"), text(target, "phone"),
                primary, active, current.getCreatedAt(), current.getUpdatedAt()));
        if (primaryId != null && !primary) {
            FinalCustomerContact holder = contact(companyId, UUID.fromString(primaryId));
            if (!holder.isActive()) throw primaryUnavailable();
            if (!holder.isPrimaryContact()) contactRepository.save(holder.withPrimaryContact(true));
        }
        recordContact(action(current.isActive(), active), current, saved, before, metadata);
    }

    private FinalCustomerContact contact(UUID companyId, UUID id) {
        return contactRepository.findByIdAndCompanyId(id, companyId)
                .orElseThrow(() -> new TenantResourceNotFoundException("Final customer contact"));
    }

    static Map<String, Object> contactAuditData(FinalCustomerContact contact) {
        return Map.of("active", contact.isActive(), "primaryContact", contact.isPrimaryContact());
    }

    /** O principal entra como o registro que ocupa o lugar, para o Desfazer devolver a posição a quem a tinha. */
    @Transactional(readOnly = true)
    public Map<String, Object> state(FinalCustomerAddress address) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("label", address.getLabel());
        state.put("postalCode", address.getPostalCode());
        state.put("street", address.getStreet());
        state.put("number", address.getNumber());
        state.put("complement", address.getComplement());
        state.put("district", address.getDistrict());
        state.put("city", address.getCity());
        state.put("state", address.getState());
        state.put("country", address.getCountry());
        state.put("active", address.isActive());
        state.put(PRIMARY, addressRepository.findByFinalCustomerIdAndCompanyId(address.getFinalCustomerId(), address.getCompanyId()).stream()
                .filter(other -> other.isActive() && other.isPrimaryAddress()).findFirst()
                .map(other -> other.getId().toString()).orElse(null));
        return state;
    }

    void recordAddress(AuditAction action, FinalCustomerAddress current, FinalCustomerAddress saved, Map<String, Object> before,
                       Map<String, Object> metadata) {
        auditEventRecorder.recordUndoableAction(AuditModule.CUSTOMERS, action, "FinalCustomerAddress", saved.getId(),
                addressAuditData(current), addressAuditData(saved), metadata, before, state(saved));
    }

    @Transactional
    public ChangeRequest restoreAddress(UUID addressId, Map<String, Object> target, String reason) {
        FinalCustomerAddress current = address(tenantContextHolder.requireCurrentTenant().companyId(), addressId);
        ChangeOperation operation = operation(current.isActive(), target);
        if (authorizationService.requireChangeAuthorization(AccessModule.CUSTOMERS, operation) == ChangeAuthorizationMode.REQUEST_APPROVAL) {
            return request(operation, "FinalCustomerAddress", addressId, current.getFinalCustomerId(), addressAuditData(current), target, reason);
        }
        applyAddress(current, target, Map.of("customerId", current.getFinalCustomerId().toString(), "origin", "direct"));
        return null;
    }

    private void applyAddress(FinalCustomerAddress current, Map<String, Object> target, Map<String, Object> metadata) {
        UUID companyId = current.getCompanyId();
        Map<String, Object> before = state(current);
        boolean active = Boolean.TRUE.equals(target.get("active"));
        String primaryId = text(target, PRIMARY);
        boolean primary = active && current.getId().toString().equals(primaryId);
        addressRepository.findByFinalCustomerIdAndCompanyId(current.getFinalCustomerId(), companyId).stream()
                .filter(other -> other.isPrimaryAddress() && !other.getId().toString().equals(primaryId) && !other.getId().equals(current.getId()))
                .forEach(other -> addressRepository.save(other.withPrimaryAddress(false)));
        FinalCustomerAddress saved = addressRepository.save(FinalCustomerAddress.rehydrate(current.getId(), companyId, current.getFinalCustomerId(),
                text(target, "label"), text(target, "postalCode"), text(target, "street"), text(target, "number"), text(target, "complement"), text(target, "district"), text(target, "city"), text(target, "state"), text(target, "country"),
                primary, active, current.getCreatedAt(), current.getUpdatedAt()));
        if (primaryId != null && !primary) {
            FinalCustomerAddress holder = address(companyId, UUID.fromString(primaryId));
            if (!holder.isActive()) throw primaryUnavailable();
            if (!holder.isPrimaryAddress()) addressRepository.save(holder.withPrimaryAddress(true));
        }
        recordAddress(action(current.isActive(), active), current, saved, before, metadata);
    }

    private FinalCustomerAddress address(UUID companyId, UUID id) {
        return addressRepository.findByIdAndCompanyId(id, companyId)
                .orElseThrow(() -> new TenantResourceNotFoundException("Final customer address"));
    }

    static Map<String, Object> addressAuditData(FinalCustomerAddress address) {
        return Map.of("active", address.isActive(), "primaryAddress", address.isPrimaryAddress());
    }

    private ChangeRequest request(ChangeOperation operation, String entityType, UUID entityId, UUID customerId,
                                  Map<String, Object> before, Map<String, Object> target, String reason) {
        Map<String, Object> proposal = new LinkedHashMap<>(target);
        proposal.put(RESTORE, true);
        proposal.put("customerId", customerId.toString());
        return changeRequestService.create(new CreateChangeRequestCommand(AuditModule.CUSTOMERS,
                ChangeRequestOperation.valueOf(operation.name()), entityType, entityId, 0,
                new ChangeRequestSnapshot(new AuditPayload(before), new AuditPayload(proposal)), reason));
    }

    private static AuditAction action(boolean before, boolean after) {
        return before == after ? AuditAction.UPDATE : after ? AuditAction.REACTIVATE : AuditAction.DEACTIVATE;
    }

    private static String text(Map<String, Object> values, String key) {
        return (String) values.get(key);
    }

    private static ApiException primaryUnavailable() {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION,
                "O principal anterior está inativo. Reative-o ou escolha outro principal no cadastro do cliente.", List.of(),
                "UNDO_PRIMARY_UNAVAILABLE");
    }
}
