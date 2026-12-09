package com.renovar.canteiro.io.receivables.domain;

import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import org.springframework.http.HttpStatus;

import java.util.List;

/** Referência de cobrança repetida no mesmo contrato (cobranças canceladas não contam). */
public final class BillingReferenceAlreadyUsedException extends ApiException {
    public BillingReferenceAlreadyUsedException(String reference) {
        super(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION,
                "Já existe uma cobrança com a referência \"" + reference.trim() + "\" neste contrato.",
                List.of(), "BILLING_REFERENCE_ALREADY_USED");
    }
}
