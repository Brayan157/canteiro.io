package com.renovar.canteiro.io.governance.application.comparison;

import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.governance.application.undo.UndoHandler;
import com.renovar.canteiro.io.governance.domain.ChangeRequest;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Cadastro que mostra, na aprovação, como está agora e como vai ficar. */
public interface ComparableRecord {

    String entityType();

    /** Módulo cuja leitura é exigida para ver os valores. */
    AccessModule readModule();

    Map<String, Object> currentState(UUID companyId, UUID entityId);

    /** Só os campos em que os dois estados diferem, com nomes e valores para leitura. */
    List<UndoHandler.Field> describe(UUID companyId, Map<String, Object> current, Map<String, Object> target);

    /** Estado depois de aprovar. Em um cadastro novo, o estado atual vem vazio. */
    default Map<String, Object> proposedState(ChangeRequest request, Map<String, Object> current) {
        return overlay(current, request.getSnapshot().proposedData().values());
    }

    /** Nome do registro quando a própria solicitação não basta para identificá-lo, ou nulo. */
    default String displayName(ChangeRequest request) {
        return null;
    }

    /** Aplica a proposta sobre o estado atual, com a mesma limpeza de texto usada ao gravar. */
    static Map<String, Object> overlay(Map<String, Object> current, Map<String, Object> proposal) {
        Map<String, Object> target = new LinkedHashMap<>(current);
        proposal.forEach((key, value) -> {
            if (current.isEmpty() || current.containsKey(key)) target.put(key, clean(value));
        });
        return target;
    }

    private static Object clean(Object value) {
        return value instanceof String text ? text.isBlank() ? null : text.trim() : value;
    }
}
