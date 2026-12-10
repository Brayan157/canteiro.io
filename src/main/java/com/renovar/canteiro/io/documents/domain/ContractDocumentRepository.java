package com.renovar.canteiro.io.documents.domain;

import com.renovar.canteiro.io.documents.domain.ContractDocument.Origin;
import com.renovar.canteiro.io.documents.domain.ContractDocument.PeriodRevision;

import java.util.Optional;
import java.util.UUID;

public interface ContractDocumentRepository {
    Optional<Origin> origin(UUID company, UUID parent, Long employmentVersion, boolean lock);

    Optional<Origin> periodOrigin(UUID company, PeriodRevision period, boolean lock);

    Optional<ContractDocument> find(Origin origin);

    void insert(Origin origin, ContractDocument document, UUID actor);
}
