package com.renovar.canteiro.io.receivables.application;

import com.renovar.canteiro.io.receivables.application.ReceivableNoticeService.ReceivableNoticeItem;
import com.renovar.canteiro.io.receivables.application.ReceivableNoticeService.Status;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ReceivableNoticeRepository {
    List<ReceivableNoticeItem> history(UUID companyId, UUID receivableId);

    Optional<ReceivableNoticeItem> unresolved(UUID companyId, UUID receivableId);

    Optional<ReceivableNoticeItem> findByOperation(UUID companyId, UUID receivableId, UUID operationId);

    boolean reserve(ReceivableNoticeItem item, UUID companyId, UUID userId, UUID operationId, UUID contractId, UUID receivableId);

    void finish(UUID companyId, UUID id, Status status, Instant sentAt);
}
