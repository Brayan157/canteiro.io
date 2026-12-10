package com.renovar.canteiro.io.platform.subscription.application;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.UUID;

public record PaymentGatewayChargeRequest(
        UUID subscriptionId,
        String externalCustomerId,
        BigDecimal amount,
        LocalDate dueDate,
        PaymentGatewayBillingMethod billingMethod,
        String idempotencyKey
) {

    public PaymentGatewayChargeRequest {
        if (subscriptionId == null) {
            throw new IllegalArgumentException("A cobrança no gateway exige uma assinatura.");
        }
        if (externalCustomerId == null || externalCustomerId.isBlank()) {
            throw new IllegalArgumentException("A cobrança no gateway exige o ID externo do cliente.");
        }
        externalCustomerId = externalCustomerId.trim();
        if (amount == null || amount.signum() < 0) {
            throw new IllegalArgumentException("O valor da cobrança no gateway não pode ser negativo.");
        }
        try {
            amount = amount.setScale(2, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException("O valor da cobrança no gateway pode ter no máximo duas casas decimais.", exception);
        }
        if (dueDate == null || billingMethod == null) {
            throw new IllegalArgumentException("Informe o vencimento e a forma de cobrança no gateway.");
        }
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new IllegalArgumentException("A cobrança no gateway exige chave de idempotência.");
        }
        idempotencyKey = idempotencyKey.trim();
    }
}
