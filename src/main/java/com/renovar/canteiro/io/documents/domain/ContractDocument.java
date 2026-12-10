package com.renovar.canteiro.io.documents.domain;

import com.renovar.canteiro.io.workforce.domain.EmploymentDates.Kind;

import java.time.Instant;
import java.util.UUID;

public record ContractDocument(UUID id, int sizeBytes, String sha256, Instant createdAt) {
    public record PeriodRevision(UUID employmentId, Kind kind, UUID periodId, long version) { }

    public record Origin(UUID companyId, UUID contractId, UUID workId, UUID employmentId, Long employmentVersion,
                         PeriodRevision period) {
        public Origin(UUID companyId, UUID contractId, UUID workId, UUID employmentId, Long employmentVersion) {
            this(companyId, contractId, workId, employmentId, employmentVersion, null);
        }

        public Origin(UUID companyId, PeriodRevision period) {
            this(companyId, null, null, period.employmentId(), null, period);
        }
        public String storageKey(UUID id) {
            if (period != null) {
                return companyId + "/private-period-documents/" + period.employmentId() + "/" + period.kind()
                        + "/" + period.periodId() + "/" + period.version() + "/" + id;
            }
            String prefix = contractId == null
                    ? "employment/" + employmentId + "/" + employmentVersion
                    : "work/" + workId + "/contract/" + contractId;
            return companyId + "/private-contract-documents/" + prefix + "/" + id;
        }
    }
}
