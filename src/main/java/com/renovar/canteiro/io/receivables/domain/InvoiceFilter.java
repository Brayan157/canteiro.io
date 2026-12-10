package com.renovar.canteiro.io.receivables.domain;

import java.time.LocalDate;
import java.util.UUID;

public record InvoiceFilter(UUID contractId, String number, String series, String contractSearch,
                            String installmentReference, InvoiceStatus status, LocalDate issuedFrom, LocalDate issuedTo) {
    public InvoiceFilter {
        number = text(number, 100);
        series = text(series, 50);
        contractSearch = text(contractSearch, 200);
        installmentReference = text(installmentReference, 100);
        if (issuedFrom != null && issuedTo != null && issuedFrom.isAfter(issuedTo)) {
            throw new IllegalArgumentException("O período de emissão é inválido.");
        }
    }

    private static String text(String value, int limit) {
        String normalized = value == null || value.isBlank() ? null : value.trim();
        if (normalized != null && normalized.length() > limit) {
            throw new IllegalArgumentException("O filtro de NF passou do tamanho máximo de " + limit);
        }
        return normalized;
    }
}
