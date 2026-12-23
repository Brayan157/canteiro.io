package com.renovar.canteiro.io.contracts.application;

import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.application.TenantResourceNotFoundException;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.contracts.domain.Contract;
import com.renovar.canteiro.io.contracts.domain.ContractRepository;
import com.renovar.canteiro.io.governance.application.comparison.ComparableRecord;
import com.renovar.canteiro.io.governance.application.undo.UndoFields;
import com.renovar.canteiro.io.governance.application.undo.UndoHandler;
import com.renovar.canteiro.io.governance.domain.ChangeRequest;
import com.renovar.canteiro.io.works.domain.Work;
import com.renovar.canteiro.io.works.domain.WorkRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Comparação do contrato na aprovação. Contratos ainda não têm Desfazer. */
@Component
@RequiredArgsConstructor
class ContractComparison implements ComparableRecord {
    private static final Map<String, String> STATUS = Map.of("DRAFT", "Rascunho", "OPEN", "Aberto", "ACTIVE", "Ativo",
            "COMPLETED", "Concluído", "FINALIZED", "Finalizado", "SUSPENDED", "Suspenso", "CANCELLED", "Cancelado");
    private static final Map<String, String> PRICING = Map.of("FIXED", "Preço negociado previamente",
            "MEASUREMENT_BASED", "Valor formado pelas medições aceitas");
    private static final Map<String, String> CURRENCY = Map.of("BRL", "Real brasileiro (BRL)", "USD", "Dólar americano (USD)", "EUR", "Euro (EUR)");

    private final AccessAuthorizationService authorization;
    private final ContractRepository contracts;
    private final WorkRepository works;

    @Override
    public String entityType() {
        return "Contract";
    }

    @Override
    public AccessModule readModule() {
        return AccessModule.CONTRACTS;
    }

    @Override
    public Map<String, Object> currentState(UUID companyId, UUID entityId) {
        return contracts.findByIdAndCompanyId(entityId, companyId).map(ContractComparison::state)
                .orElseThrow(() -> new TenantResourceNotFoundException("Contract"));
    }

    @Override
    public Map<String, Object> proposedState(ChangeRequest request, Map<String, Object> current) {
        Map<String, Object> proposal = new LinkedHashMap<>(request.getSnapshot().proposedData().values());
        if (Boolean.TRUE.equals(proposal.get("statusOnly"))) {
            // Sem data informada, a mudança de situação mantém a conclusão que já estava no contrato.
            if (proposal.get("completedOn") == null) proposal.remove("completedOn");
        } else {
            // Os dois campos são o mesmo número; o contrato usa um quando o outro falta.
            String reference = Contract.normalizeReference((String) proposal.get("reference"));
            proposal.put("reference", reference != null ? reference : proposal.get("contractIdentifier"));
        }
        return ComparableRecord.overlay(current, proposal);
    }

    @Override
    public List<UndoHandler.Field> describe(UUID companyId, Map<String, Object> current, Map<String, Object> target) {
        return new UndoFields(current, target).text("name", "Nome").text("reference", "Número do contrato")
                .text("workId", "Obra", id -> workName(companyId, id)).choice("status", "Situação", STATUS)
                .choice("pricingMode", "Formação do valor", PRICING).choice("currency", "Moeda", CURRENCY)
                .date("startedOn", "Início").date("expectedCompletionOn", "Conclusão prevista")
                .date("completedOn", "Conclusão efetiva").list();
    }

    private String workName(UUID companyId, String id) {
        if (!authorization.hasPermission(AccessModule.WORKS, AccessAction.READ)) return "Sem permissão para ver a obra";
        return works.findByIdAndCompanyId(UUID.fromString(id), companyId).map(Work::getName).orElse("Obra indisponível");
    }

    private static Map<String, Object> state(Contract contract) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("name", contract.getName());
        state.put("reference", contract.getReference());
        state.put("status", contract.getStatus().name());
        state.put("startedOn", text(contract.getStartedOn()));
        state.put("expectedCompletionOn", text(contract.getExpectedCompletionOn()));
        state.put("completedOn", text(contract.getCompletedOn()));
        return state;
    }

    private static String text(LocalDate value) {
        return value == null ? null : value.toString();
    }
}
