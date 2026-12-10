package com.renovar.canteiro.io.contracts.infrastructure.persistence;

import com.renovar.canteiro.io.contracts.domain.ContractAuthorizedTomador;
import com.renovar.canteiro.io.contracts.domain.ContractAuthorizedTomadorRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
class JpaContractAuthorizedTomadorRepository implements ContractAuthorizedTomadorRepository {

    private final ContractAuthorizedTomadorJpaRepository jpa;

    @Override
    public ContractAuthorizedTomador save(ContractAuthorizedTomador t) {
        return toDomain(jpa.saveAndFlush(new ContractAuthorizedTomadorJpaEntity(t.getId(), t.getCompanyId(), t.getContractId(),
                t.getFinalCustomerId(), t.getJustification(), t.getCreatedBy(), t.getCreatedAt(), t.getRevokedBy(), t.getRevokedAt())));
    }

    @Override
    public List<ContractAuthorizedTomador> findByContract(UUID companyId, UUID contractId) {
        return jpa.findByCompanyIdAndContractIdOrderByCreatedAtDesc(companyId, contractId).stream().map(this::toDomain).toList();
    }

    @Override
    public List<ContractAuthorizedTomador> findActiveByContract(UUID companyId, UUID contractId) {
        return jpa.findByCompanyIdAndContractIdAndRevokedAtIsNull(companyId, contractId).stream().map(this::toDomain).toList();
    }

    @Override
    public Optional<ContractAuthorizedTomador> findById(UUID companyId, UUID contractId, UUID id) {
        return jpa.findByIdAndCompanyIdAndContractId(id, companyId, contractId).map(this::toDomain);
    }

    private ContractAuthorizedTomador toDomain(ContractAuthorizedTomadorJpaEntity e) {
        return ContractAuthorizedTomador.rehydrate(e.getId(), e.getCompanyId(), e.getContractId(), e.getFinalCustomerId(),
                e.getJustification(), e.getCreatedBy(), e.getCreatedAt(), e.getRevokedBy(), e.getRevokedAt());
    }
}
