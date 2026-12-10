package com.renovar.canteiro.io.platform.subscription.infrastructure;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties("subscription.payment-synchronization")
public record PaymentSynchronizationProperties(int batchSize, Duration retryAfter) {

    public PaymentSynchronizationProperties {
        if (batchSize < 1 || batchSize > 500) {
            throw new IllegalArgumentException("O lote de sincronização precisa ter de 1 a 500 itens.");
        }
        if (retryAfter == null || retryAfter.isNegative() || retryAfter.isZero()) {
            throw new IllegalArgumentException("O intervalo de nova tentativa precisa ser positivo.");
        }
    }
}
