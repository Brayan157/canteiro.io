package com.renovar.canteiro.io.contracts.infrastructure.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

@Getter
@Entity
@Table(name = "contract_authorized_tomador")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
class ContractAuthorizedTomadorJpaEntity {
    @Id
    private UUID id;
    @Column(name = "company_id", nullable = false, updatable = false)
    private UUID companyId;
    @Column(name = "contract_id", nullable = false, updatable = false)
    private UUID contractId;
    @Column(name = "final_customer_id", nullable = false, updatable = false)
    private UUID finalCustomerId;
    @Column(name = "justification", nullable = false, updatable = false, length = 500)
    private String justification;
    @Column(name = "created_by", nullable = false, updatable = false)
    private UUID createdBy;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "revoked_by")
    private UUID revokedBy;
    @Column(name = "revoked_at")
    private Instant revokedAt;

    ContractAuthorizedTomadorJpaEntity(UUID id, UUID companyId, UUID contractId, UUID finalCustomerId, String justification,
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
}
