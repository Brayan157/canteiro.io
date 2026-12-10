package com.renovar.canteiro.io.contracts.infrastructure.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

interface ContractAuthorizedTomadorJpaRepository extends JpaRepository<ContractAuthorizedTomadorJpaEntity, UUID> {
    List<ContractAuthorizedTomadorJpaEntity> findByCompanyIdAndContractIdOrderByCreatedAtDesc(UUID companyId, UUID contractId);

    List<ContractAuthorizedTomadorJpaEntity> findByCompanyIdAndContractIdAndRevokedAtIsNull(UUID companyId, UUID contractId);

    Optional<ContractAuthorizedTomadorJpaEntity> findByIdAndCompanyIdAndContractId(UUID id, UUID companyId, UUID contractId);
}
