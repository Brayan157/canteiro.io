package com.renovar.canteiro.io.platform.subscription.application;

public enum PaymentGatewayBillingMethod {
    CREDIT_CARD,
    PIX,
    BANK_SLIP,
    /** O pagador escolhe entre Pix, boleto e cartão na página do gateway. */
    CUSTOMER_CHOICE
}
