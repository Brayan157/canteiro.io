package com.renovar.canteiro.io.platform.subscription.domain;

public enum SubscriptionAccessLevel {
    FULL,
    READ_ONLY,
    DELINQUENT_READ_ONLY,
    /** Assinatura encerrada: consulta e exportação até o fim do prazo de retenção. */
    ENDED_READ_ONLY,
    BLOCKED
}
