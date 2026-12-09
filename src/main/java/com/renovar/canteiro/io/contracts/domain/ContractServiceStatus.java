package com.renovar.canteiro.io.contracts.domain;

public enum ContractServiceStatus {
    DRAFT,
    ACTIVE,
    COMPLETED,
    CANCELLED;

    /**
     * Somente serviços ativos ou concluídos formam o valor comercial do contrato e podem ser cobrados.
     * Rascunho ainda não foi contratado (decisão do usuário de 08/12/2026) e cancelado já saiu do contrato.
     */
    public boolean countsCommercially() {
        return this == ACTIVE || this == COMPLETED;
    }
}
