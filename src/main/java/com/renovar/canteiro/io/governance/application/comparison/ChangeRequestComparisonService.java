package com.renovar.canteiro.io.governance.application.comparison;

import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.application.TenantResourceNotFoundException;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.governance.application.undo.UndoHandler;
import com.renovar.canteiro.io.governance.domain.ChangeRequest;
import com.renovar.canteiro.io.governance.domain.ChangeRequestOperation;
import org.springframework.stereotype.Service;

import java.time.DateTimeException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Compara o registro de hoje com o resultado da aprovação, sem revelar CPF ou CNPJ. */
@Service
public class ChangeRequestComparisonService {
    private static final String DOCUMENT = "document";

    private final AccessAuthorizationService authorization;
    private final Map<String, ComparableRecord> records;

    public ChangeRequestComparisonService(AccessAuthorizationService authorization, List<ComparableRecord> records) {
        this.authorization = authorization;
        this.records = records.stream().collect(Collectors.toUnmodifiableMap(ComparableRecord::entityType, Function.identity()));
    }

    /** Nulo quando o cadastro não tem comparação, o usuário não pode lê-lo ou os dados não permitem comparar. */
    public List<UndoHandler.Field> compare(ChangeRequest request) {
        ComparableRecord record = readable(request);
        if (record == null) return null;
        try {
            Map<String, Object> current = request.getOperation() == ChangeRequestOperation.CREATE ? Map.of()
                    : record.currentState(request.getCompanyId(), request.getEntityId());
            Map<String, Object> visibleCurrent = new LinkedHashMap<>(current);
            Map<String, Object> visibleTarget = new LinkedHashMap<>(record.proposedState(request, current));
            protectDocument(visibleCurrent, visibleTarget);
            return record.describe(request.getCompanyId(), visibleCurrent, visibleTarget);
        } catch (TenantResourceNotFoundException | IllegalArgumentException | DateTimeException | ClassCastException unavailable) {
            // Um registro removido ou uma proposta antiga incompleta não pode derrubar a fila inteira.
            return null;
        }
    }

    /** Nome mais completo do registro, ou nulo quando vale o nome que está na solicitação. */
    public String displayName(ChangeRequest request) {
        ComparableRecord record = readable(request);
        return record == null ? null : record.displayName(request);
    }

    private ComparableRecord readable(ChangeRequest request) {
        ComparableRecord record = records.get(request.getEntityType());
        return record != null && authorization.hasPermission(record.readModule(), AccessAction.READ) ? record : null;
    }

    private static void protectDocument(Map<String, Object> current, Map<String, Object> target) {
        Object now = digits(current.get(DOCUMENT));
        Object then = digits(target.get(DOCUMENT));
        boolean same = Objects.equals(now, then);
        if (current.containsKey(DOCUMENT)) current.put(DOCUMENT, now == null ? null : "Informado");
        if (target.containsKey(DOCUMENT)) {
            target.put(DOCUMENT, then == null ? null : same || now == null ? "Informado" : "Outro número informado");
        }
    }

    private static Object digits(Object value) {
        return value instanceof String text && !text.isBlank() ? text.replaceAll("\\D", "") : null;
    }
}
