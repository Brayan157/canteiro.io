package com.renovar.canteiro.io.platform.subscription.domain;

import java.util.UUID;

public record SubscriptionDunningAssessment(
        SubscriptionAccessLevel accessLevel,
        UUID restrictionChargeId
) {

    public SubscriptionDunningAssessment {
        if (accessLevel == null) {
            throw new IllegalArgumentException("Informe o nível de acesso da inadimplência.");
        }
        if (accessLevel == SubscriptionAccessLevel.FULL && restrictionChargeId != null) {
            throw new IllegalArgumentException("Avaliação sem restrição não pode ter cobrança de restrição.");
        }
        if (accessLevel != SubscriptionAccessLevel.FULL && restrictionChargeId == null) {
            throw new IllegalArgumentException("A avaliação com restrição precisa de uma cobrança.");
        }
    }

    public static SubscriptionDunningAssessment fullAccess() {
        return new SubscriptionDunningAssessment(SubscriptionAccessLevel.FULL, null);
    }
}
