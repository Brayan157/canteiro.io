package com.renovar.canteiro.io.payables.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

public interface PayableSupplierInvoiceRepository {
    boolean lockGroup(UUID companyId, UUID groupId);

    Optional<Source> find(UUID companyId, UUID groupId);

    boolean insert(UUID companyId, UUID uploadedBy, Source source);

    record Source(UUID groupId, String accessKey, String invoiceNumber, LocalDate issuedOn, String storageKey,
                  String sha256, long sizeBytes, Instant uploadedAt) {
        public String filename() {
            return "NF-e-" + accessKey + ".xml";
        }
    }
}
