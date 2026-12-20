package com.renovar.canteiro.io.platform.subscription.application;

import com.renovar.canteiro.io.platform.subscription.domain.PaymentGatewayProviderCode;

/**
 * Application port for external payment providers. Implementations authenticate
 * and translate provider-specific webhook payloads before they enter the domain.
 */
public interface PaymentGateway {

    PaymentGatewayProviderCode providerCode();

    PaymentGatewayCustomerResult createCustomer(PaymentGatewayCustomerRequest request);

    PaymentGatewayChargeResult createCharge(PaymentGatewayChargeRequest request);

    /** Só confirma a baixa da renovação pendente identificada pela referência esperada. */
    default boolean cancelPendingRenewal(String externalChargeId, String expectedReference) {
        return false;
    }

    /** Cancela no gateway uma cobrança ainda não paga, em aberto ou vencida, conferindo a referência esperada. */
    default boolean cancelUnpaidCharge(String externalChargeId, String expectedReference) {
        return false;
    }

    PaymentGatewayChargeStatus findChargeStatus(String externalChargeId);

    PaymentGatewayWebhook verifyAndParseWebhook(PaymentGatewayWebhookRequest request);

    /** Informa ao gateway que a cobrança foi paga por fora (Pix direto, transferência, dinheiro), para ele parar de cobrar. */
    default void confirmReceivedOutside(String externalChargeId, java.time.LocalDate paidOn, java.math.BigDecimal amount) {
        throw new UnsupportedOperationException("Este gateway não aceita baixa manual.");
    }
}
