package com.renovar.canteiro.io.platform.subscription.application;

public record PaymentGatewayCustomerResult(String externalCustomerId) {

    public PaymentGatewayCustomerResult {
        if (externalCustomerId == null || externalCustomerId.isBlank()) {
            throw new IllegalArgumentException("O retorno do cliente no gateway precisa ter ID externo.");
        }
        externalCustomerId = externalCustomerId.trim();
    }
}
