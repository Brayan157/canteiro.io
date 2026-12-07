package com.renovar.canteiro.io.workforce.domain;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface EmploymentContractTermRepository {
    List<EmploymentContractTerm> history(UUID companyId, UUID employmentId, int offset, int limit);

    boolean advanceVersion(UUID companyId, UUID employmentId, long expectedVersion);

    Optional<EmploymentContractTerm> findVersion(UUID companyId, UUID employmentId, long version);

    Optional<EmploymentContractTerm> findOperation(UUID companyId, UUID employmentId, UUID operationId);

    void append(UUID companyId, EmployeeEmployment employment, EmploymentContractTerm term, UUID operationId);
}
