package com.renovar.canteiro.io.receivables.domain;

import java.util.UUID;

/** O mínimo para decidir o pagador de um título: cliente da obra, pagador atual e situação. */
public record ReceivablePayerTarget(UUID receivableId, String reference, UUID contractId, UUID workCustomerId,
                                    UUID payerCustomerId, String payerSource, ReceivableStatus status) {
    public boolean closedForChanges() {
        return status == ReceivableStatus.CANCELLED || status == ReceivableStatus.RENEGOTIATED;
    }
}
