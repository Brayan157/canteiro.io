package com.renovar.canteiro.io.ppe.domain;

/** Situação da conta da compra, sempre lida do contas a pagar e nunca gravada na compra. */
public enum PpePaymentStatus {
    AWAITING_FINANCE, AWAITING_APPROVAL, REJECTED, OPEN, PARTIALLY_PAID, PAID, CANCELLED;

    /** O financeiro pode escolher (ou refazer) o pagamento da compra. */
    public boolean acceptsPayment() {
        return this == AWAITING_FINANCE || this == REJECTED;
    }
}
