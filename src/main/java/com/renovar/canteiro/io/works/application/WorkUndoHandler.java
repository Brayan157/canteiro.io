package com.renovar.canteiro.io.works.application;

import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.application.TenantResourceNotFoundException;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.access.domain.ChangeAuthorizationMode;
import com.renovar.canteiro.io.access.domain.ChangeOperation;
import com.renovar.canteiro.io.customers.domain.FinalCustomer;
import com.renovar.canteiro.io.customers.domain.FinalCustomerRepository;
import com.renovar.canteiro.io.governance.application.comparison.ComparableRecord;
import com.renovar.canteiro.io.governance.application.undo.UndoFields;
import com.renovar.canteiro.io.governance.application.undo.UndoHandler;
import com.renovar.canteiro.io.governance.domain.ChangeRequest;
import com.renovar.canteiro.io.works.domain.Work;
import com.renovar.canteiro.io.works.domain.WorkExecutionLocationType;
import com.renovar.canteiro.io.works.domain.WorkRepository;
import com.renovar.canteiro.io.works.domain.WorkStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Component
@RequiredArgsConstructor
class WorkUndoHandler implements UndoHandler, ComparableRecord {
    private static final Map<String, String> STATUS = Map.of("DRAFT", "Rascunho", "OPEN", "Aberta", "ACTIVE", "Ativa",
            "COMPLETED", "Concluída", "FINALIZED", "Finalizada", "SUSPENDED", "Suspensa", "CANCELLED", "Cancelada");
    private static final Map<String, String> LOCATION = Map.of("FINAL_CUSTOMER_LOCATION", "Local do cliente final",
            "PROVIDER_UNIT", "Unidade da empresa", "OTHER_ADDRESS", "Outro endereço");

    private final AccessAuthorizationService authorization;
    private final WorkRepository works;
    private final FinalCustomerRepository customers;
    private final WorkManagementService service;

    static Map<String, Object> state(Work work) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("name", work.getName());
        state.put("reference", work.getReference());
        state.put("executionLocationType", work.getExecutionLocationType().name());
        state.put("executionAddress", work.getExecutionAddress());
        state.put("status", work.getStatus().name());
        state.put("startedOn", text(work.getStartedOn()));
        state.put("expectedCompletionOn", text(work.getExpectedCompletionOn()));
        state.put("completedOn", text(work.getCompletedOn()));
        return state;
    }

    @Override
    public String entityType() {
        return "Work";
    }

    @Override
    public AccessModule readModule() {
        return AccessModule.WORKS;
    }

    @Override
    public boolean permitted() {
        return authorization.hasPermission(AccessModule.WORKS, AccessAction.READ) && authority(Map.of(), Map.of()).isPresent();
    }

    @Override
    public Optional<ChangeAuthorizationMode> authority(Map<String, Object> current, Map<String, Object> target) {
        return authorization.changeAuthorizationIfAllowed(AccessModule.WORKS, ChangeOperation.UPDATE);
    }

    @Override
    public Map<String, Object> currentState(UUID companyId, UUID entityId) {
        return works.findByIdAndCompanyId(entityId, companyId).map(WorkUndoHandler::state)
                .orElseThrow(() -> new TenantResourceNotFoundException("Work"));
    }

    @Override
    public List<Field> describe(UUID companyId, Map<String, Object> current, Map<String, Object> target) {
        return new UndoFields(current, target).text("name", "Nome").text("reference", "Referência")
                .text("finalCustomerId", "Cliente", id -> customerName(companyId, id))
                .choice("status", "Situação", STATUS).choice("executionLocationType", "Local de execução", LOCATION)
                .text("executionAddress", "Endereço").date("startedOn", "Início")
                .date("expectedCompletionOn", "Previsão de conclusão").date("completedOn", "Conclusão").list();
    }

    @Override
    public ChangeRequest restore(UUID entityId, Map<String, Object> current, Map<String, Object> target, String reason) {
        return service.restore(entityId, new UpdateWorkCommand((String) target.get("name"), (String) target.get("reference"),
                WorkExecutionLocationType.valueOf((String) target.get("executionLocationType")), (String) target.get("executionAddress"),
                WorkStatus.valueOf((String) target.get("status")), date(target.get("startedOn")),
                date(target.get("expectedCompletionOn")), date(target.get("completedOn")), reason)).changeRequest();
    }

    /** O cliente só aparece na aprovação de uma obra nova; depois ele não muda. */
    private String customerName(UUID companyId, String id) {
        if (!authorization.hasPermission(AccessModule.CUSTOMERS, AccessAction.READ)) return "Sem permissão para ver o cliente";
        return customers.findByIdAndCompanyId(UUID.fromString(id), companyId).map(FinalCustomer::getName).orElse("Cliente indisponível");
    }

    private static String text(LocalDate value) {
        return value == null ? null : value.toString();
    }

    private static LocalDate date(Object value) {
        return value == null ? null : LocalDate.parse((String) value);
    }
}
