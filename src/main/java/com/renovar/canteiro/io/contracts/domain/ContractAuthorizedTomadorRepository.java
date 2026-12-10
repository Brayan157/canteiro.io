package com.renovar.canteiro.io.contracts.domain;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ContractAuthorizedTomadorRepository {

    ContractAuthorizedTomador save(ContractAuthorizedTomador tomador);

    /** Autorizações ativas e revogadas, mais recentes primeiro. */
    List<ContractAuthorizedTomador> findByContract(UUID companyId, UUID contractId);

    List<ContractAuthorizedTomador> findActiveByContract(UUID companyId, UUID contractId);

    Optional<ContractAuthorizedTomador> findById(UUID companyId, UUID contractId, UUID id);
}
