package com.renovar.canteiro.io.contracts.domain;

import lombok.Getter;

import java.time.Instant;
import java.util.UUID;

/**
 * Empresa cadastrada que pode receber a NF de serviço do contrato além do cliente final da obra.
 * A inclusão exige justificativa; a revogação não apaga o registro.
 */
@Getter
public class ContractAuthorizedTomador {

    public static final int MIN_JUSTIFICATION = 10;
    public static final int MAX_JUSTIFICATION = 500;

    private final UUID id;
    private final UUID companyId;
    private final UUID contractId;
    private final UUID finalCustomerId;
    private final String justification;
    private final UUID createdBy;
    private final Instant createdAt;
    private UUID revokedBy;
    private Instant revokedAt;

    private ContractAuthorizedTomador(UUID id, UUID companyId, UUID contractId, UUID finalCustomerId, String justification,
                                      UUID createdBy, Instant createdAt, UUID revokedBy, Instant revokedAt) {
        this.id = id;
        this.companyId = companyId;
        this.contractId = contractId;
        this.finalCustomerId = finalCustomerId;
        this.justification = justification;
        this.createdBy = createdBy;
        this.createdAt = createdAt;
        this.revokedBy = revokedBy;
        this.revokedAt = revokedAt;
    }

    public static ContractAuthorizedTomador authorize(UUID companyId, UUID contractId, UUID finalCustomerId, String justification,
                                                      UUID createdBy, Instant now) {
        String text = justification == null ? "" : justification.strip();
        if (text.length() < MIN_JUSTIFICATION || text.length() > MAX_JUSTIFICATION) {
            throw new IllegalArgumentException("Explique por que esta empresa pode receber a NF (de 10 a 500 caracteres).");
        }
        return new ContractAuthorizedTomador(UUID.randomUUID(), companyId, contractId, finalCustomerId, text, createdBy, now, null, null);
    }

    public static ContractAuthorizedTomador rehydrate(UUID id, UUID companyId, UUID contractId, UUID finalCustomerId, String justification,
                                                      UUID createdBy, Instant createdAt, UUID revokedBy, Instant revokedAt) {
        return new ContractAuthorizedTomador(id, companyId, contractId, finalCustomerId, justification, createdBy, createdAt, revokedBy, revokedAt);
    }

    public boolean isActive() {
        return revokedAt == null;
    }

    public void revoke(UUID userId, Instant now) {
        if (!isActive()) {
            throw new IllegalStateException("Esta autorização já foi revogada.");
        }
        this.revokedBy = userId;
        this.revokedAt = now;
    }
}
