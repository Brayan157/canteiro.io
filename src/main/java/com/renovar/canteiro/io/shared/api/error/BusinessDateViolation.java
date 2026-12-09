package com.renovar.canteiro.io.shared.api.error;

import org.springframework.http.HttpStatus;

import java.time.LocalDate;
import java.util.List;

/** Recusa datas de negócio futuras, comparadas com "hoje" no fuso da empresa. */
public final class BusinessDateViolation {
    public static final String REASON = "FUTURE_BUSINESS_DATE";

    private BusinessDateViolation() { }

    /**
     * @param label nome do campo em português, no feminino singular (ex.: "A data de emissão da NF")
     */
    public static void requireNotFuture(LocalDate today, LocalDate value, String field, String label) {
        if (value != null && value.isAfter(today)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED,
                    label + " não pode ser futura.",
                    List.of(new FieldViolation(field, "Não pode ser posterior a " + today + " (data de hoje no fuso da empresa).")),
                    REASON);
        }
    }
}
