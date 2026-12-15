package com.renovar.canteiro.io.platform.subscription.domain;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.LocalDate;

/**
 * Prazo em que a empresa encerrada ainda consulta e exporta seus dados.
 * No dia {@link #deletionOn} o acesso é bloqueado e os dados operacionais ficam aptos à exclusão.
 */
@Component
public class SubscriptionDataRetentionPolicy {

    private final int retentionDays;

    public SubscriptionDataRetentionPolicy(@Value("${platform.subscription.data-retention-days:90}") int retentionDays) {
        if (retentionDays < 30) {
            throw new IllegalStateException("platform.subscription.data-retention-days precisa ser de pelo menos 30 dias.");
        }
        this.retentionDays = retentionDays;
    }

    /** Primeiro dia sem acesso: a assinatura terminou em {@code endedOn} (exclusivo) e o prazo de consulta acabou. */
    public LocalDate deletionOn(LocalDate endedOn) {
        return endedOn.plusDays(retentionDays);
    }

    public boolean isWithinRetention(LocalDate endedOn, LocalDate today) {
        return today.isBefore(deletionOn(endedOn));
    }

    public int retentionDays() {
        return retentionDays;
    }
}
