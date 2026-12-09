package com.renovar.canteiro.io.works.domain;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import com.renovar.canteiro.io.works.application.WorkFilter;

import java.util.Optional;
import java.util.UUID;

public interface WorkRepository {
    Work save(Work work);
    Optional<Work> findByIdAndCompanyId(UUID id, UUID companyId);
    Page<Work> findByCompanyId(UUID companyId, WorkFilter filter, Pageable pageable);
    /** Serializa a checagem por empresa (advisory lock da transação) e informa se outra obra já usa a referência. */
    boolean hasConflictingReferenceUnderCompanyLock(UUID companyId, UUID workId, String reference);
    default Page<Work> findByCompanyId(UUID companyId, Pageable pageable) {
        return findByCompanyId(companyId, new WorkFilter(null, null, null, null, null, null, null, null, null, null, null), pageable);
    }
}
