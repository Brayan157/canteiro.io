package com.renovar.canteiro.io.receivables.application;

public class BillingLimitExceededException extends IllegalStateException {

    public BillingLimitExceededException() {
        super("As cobranças ativas não podem passar do valor líquido do contrato.");
    }

    public BillingLimitExceededException(String message) {
        super(message);
    }
}
