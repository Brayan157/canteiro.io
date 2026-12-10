package com.renovar.canteiro.io.platform.subscription.application;

/** Retorno da cobrança no gateway. paymentUrl é a página de pagamento (Pix, boleto ou cartão), quando o gateway informa. */
public record PaymentGatewayChargeResult(
        String externalChargeId,
        PaymentGatewayChargeStatus status,
        String paymentUrl
) {
    public PaymentGatewayChargeResult {
        if (externalChargeId == null || externalChargeId.isBlank() || status == null) {
            throw new IllegalArgumentException("O retorno da cobrança no gateway precisa ter ID externo e situação.");
        }
        externalChargeId = externalChargeId.trim();
        paymentUrl = paymentUrl == null || paymentUrl.isBlank() || !paymentUrl.trim().startsWith("https://") ? null : paymentUrl.trim();
    }

    public PaymentGatewayChargeResult(String externalChargeId, PaymentGatewayChargeStatus status) {
        this(externalChargeId, status, null);
    }
}
