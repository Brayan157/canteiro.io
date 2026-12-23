package com.renovar.canteiro.io.payables.application;

import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.application.TenantResourceNotFoundException;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.access.domain.ChangeAuthorizationMode;
import com.renovar.canteiro.io.access.domain.ChangeOperation;
import com.renovar.canteiro.io.governance.application.comparison.ComparableRecord;
import com.renovar.canteiro.io.governance.application.undo.UndoFields;
import com.renovar.canteiro.io.governance.application.undo.UndoHandler;
import com.renovar.canteiro.io.governance.domain.ChangeRequest;
import com.renovar.canteiro.io.payables.domain.Supplier;
import com.renovar.canteiro.io.payables.domain.SupplierRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Component
@RequiredArgsConstructor
class SupplierUndoHandler implements UndoHandler, ComparableRecord {
    private final AccessAuthorizationService authorization;
    private final SupplierRepository suppliers;
    private final PayableCatalogService service;

    static Map<String, Object> state(Supplier supplier) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("name", supplier.name());
        state.put("document", supplier.document());
        state.put("contactName", supplier.contactName());
        state.put("contactPhone", supplier.contactPhone());
        state.put("contactEmail", supplier.contactEmail());
        state.put("active", supplier.active());
        return state;
    }

    static ChangeOperation operation(boolean before, boolean after) {
        return before && !after ? ChangeOperation.CANCEL : ChangeOperation.UPDATE;
    }

    @Override
    public String entityType() {
        return "Supplier";
    }

    @Override
    public AccessModule readModule() {
        return AccessModule.PAYABLES;
    }

    @Override
    public Map<String, Object> proposedState(ChangeRequest request, Map<String, Object> current) {
        Map<String, Object> target = ComparableRecord.overlay(current, request.getSnapshot().proposedData().values());
        // Todo fornecedor novo nasce ativo; isso não é um dado informado por quem pediu.
        if (current.isEmpty()) target.remove("active");
        return target;
    }

    @Override
    public boolean permitted() {
        return authorization.hasPermission(AccessModule.PAYABLES, AccessAction.READ)
                && (authorization.changeAuthorizationIfAllowed(AccessModule.PAYABLES, ChangeOperation.UPDATE).isPresent()
                || authorization.changeAuthorizationIfAllowed(AccessModule.PAYABLES, ChangeOperation.CANCEL).isPresent());
    }

    @Override
    public Optional<ChangeAuthorizationMode> authority(Map<String, Object> current, Map<String, Object> target) {
        return authorization.changeAuthorizationIfAllowed(AccessModule.PAYABLES,
                operation(Boolean.TRUE.equals(current.get("active")), Boolean.TRUE.equals(target.get("active"))));
    }

    @Override
    public Map<String, Object> currentState(UUID companyId, UUID entityId) {
        return suppliers.find(companyId, entityId).map(SupplierUndoHandler::state)
                .orElseThrow(() -> new TenantResourceNotFoundException("Supplier"));
    }

    @Override
    public List<Field> describe(UUID companyId, Map<String, Object> current, Map<String, Object> target) {
        return new UndoFields(current, target).text("name", "Nome").text("document", "CPF/CNPJ").text("contactName", "Contato")
                .text("contactPhone", "Telefone").text("contactEmail", "E-mail").active("active").list();
    }

    @Override
    public ChangeRequest restore(UUID entityId, Map<String, Object> current, Map<String, Object> target, String reason) {
        return service.restoreSupplier(entityId, target, reason).changeRequest();
    }
}
