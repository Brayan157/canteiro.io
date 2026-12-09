package com.renovar.canteiro.io.receivables.domain;

import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import org.springframework.http.HttpStatus;

import java.util.List;

/**
 * Título gravado com valores que não fecham (por exemplo, recebimento maior que o título). A API não cria esse
 * estado, mas a leitura deve responder um erro tratado em vez de falhar com erro interno.
 */
public final class ReceivableBalanceInconsistentException extends ApiException {
    public ReceivableBalanceInconsistentException(String reference) {
        super(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION,
                "O título " + (reference == null || reference.isBlank() ? "" : "\"" + reference + "\" ")
                        + "tem valores inconsistentes (recebimentos, retenções ou créditos maiores que o valor do título)"
                        + " e precisa de conciliação antes de ser consultado.",
                List.of(), "RECEIVABLE_BALANCE_INCONSISTENT");
    }
}
