package com.renovar.canteiro.io.documents.domain;

import java.time.Instant;
import java.util.UUID;

public record ContractDocument(UUID id, int sizeBytes, String sha256, Instant createdAt) {
    public record Origin(UUID companyId, UUID contractId, UUID workId, UUID employmentId, Long employmentVersion) {
        public String storageKey(UUID id) {
            String prefix = contractId == null
                    ? "employment/" + employmentId + "/" + employmentVersion
                    : "work/" + workId + "/contract/" + contractId;
            return companyId + "/private-contract-documents/" + prefix + "/" + id;
        }
    }
}
