package com.renovar.canteiro.io.receivables.domain;

import java.time.LocalDate;
import java.util.UUID;

public record BillingInstallmentFilter(UUID contractId, String reference, BillingInstallmentStatus status,
                                      LocalDate dueFrom, LocalDate dueTo) {
    public BillingInstallmentFilter {
        reference = reference == null || reference.isBlank() ? null : reference.trim();
        if (reference != null && reference.length() > 100) throw new IllegalArgumentException("O filtro de referência pode ter no máximo 100 caracteres.");
        if (dueFrom != null && dueTo != null && dueFrom.isAfter(dueTo)) {
            throw new IllegalArgumentException("O período de vencimento é inválido.");
        }
    }
}
