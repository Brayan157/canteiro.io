package com.renovar.canteiro.io.receivables.infrastructure.persistence;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

interface BillingInstallmentJpaRepository extends JpaRepository<BillingInstallmentJpaEntity, UUID> {

    Optional<BillingInstallmentJpaEntity> findByIdAndCompanyId(UUID id, UUID companyId);

    java.util.List<BillingInstallmentJpaEntity> findByContractIdAndCompanyId(UUID contractId, UUID companyId);

    @Query("""
            select count(i) > 0 from BillingInstallmentJpaEntity i
            where i.companyId = :companyId and i.contractId = :contractId
              and lower(trim(i.reference)) = lower(trim(:reference))
              and i.status <> com.renovar.canteiro.io.receivables.domain.BillingInstallmentStatus.CANCELLED
            """)
    boolean existsActiveReference(@Param("companyId") UUID companyId, @Param("contractId") UUID contractId,
                                  @Param("reference") String reference);
}
