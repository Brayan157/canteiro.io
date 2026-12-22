package com.renovar.canteiro.io.governance.application.undo;

import com.renovar.canteiro.io.access.domain.ChangeAuthorizationMode;
import com.renovar.canteiro.io.governance.domain.ChangeRequest;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Adaptador de um cadastro para o Desfazer. O estado usa só texto, booleano, nulo e lista de textos,
 * com os mesmos valores gravados na captura.
 */
public interface UndoHandler {

    /** permissionCode só vem na troca de permissões de um papel, para a tela usar o nome que já mostra. */
    record Field(String label, String currentValue, String restoredValue, String permissionCode) { }

    String entityType();

    /** O usuário atual pode ler este cadastro e alterá-lo, direto ou por solicitação. */
    boolean permitted();

    /** Alçada para voltar de um estado ao outro. Vazio quando o usuário não pode. */
    Optional<ChangeAuthorizationMode> authority(Map<String, Object> current, Map<String, Object> target);

    Map<String, Object> currentState(UUID companyId, UUID entityId);

    /** Só os campos em que os dois estados diferem, com nomes e valores para leitura. */
    List<Field> describe(UUID companyId, Map<String, Object> current, Map<String, Object> target);

    /** Campos que ficam como estão hoje, em vez de impedir o Desfazer, quando mudaram depois. */
    default Set<String> keepIfChangedLater() {
        return Set.of();
    }

    /** Aplica pelo caso de uso do cadastro. Devolve a solicitação quando depende de aprovação, ou nulo. */
    ChangeRequest restore(UUID entityId, Map<String, Object> current, Map<String, Object> target, String reason);
}
