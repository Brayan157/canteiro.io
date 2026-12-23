package com.renovar.canteiro.io.governance.api.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.governance.domain.ChangeRequestOperation;
import com.renovar.canteiro.io.governance.domain.ChangeRequestStatus;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public record ChangeRequestResponse(
        UUID id,
        UUID requesterUserId,
        ChangeRequestRequesterResponse requester,
        AuditModule module,
        ChangeRequestOperation operation,
        String entityType,
        UUID entityId,
        ChangeRequestEntityResponse entity,
        long entityVersion,
        int revision,
        ChangeRequestStatus status,
        Map<String, Object> previousData,
        Map<String, Object> proposedData,
        Map<String, Object> proposedSummary,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Schema(description = "Proposed net billing installment only. Requires BILLING.READ and BILLING.APPROVE in addition to inbox access.")
        BillingApprovalReviewResponse billingReview,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Schema(description = "Pending receivable request (settlement, reversal and similar) only. Requires RECEIVABLES.READ and RECEIVABLES.APPROVE in addition to inbox access.")
        SettlementApprovalReviewResponse settlementReview,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Schema(description = "Pending payable creation only. Requires PAYABLES.READ and PAYABLES.APPROVE in addition to inbox access.")
        PayableApprovalReviewResponse payableReview,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Schema(description = "Fields that change if approved, compared with the current record. Requires READ on the record's module. "
                + "Absent when the record type has no comparison, the caller cannot read it or it cannot be compared; empty when nothing changes. "
                + "Tax documents are never returned, only whether they are present or replaced.")
        List<ChangeRequestFieldResponse> fieldChanges,
        String justification,
        Instant createdAt
) {
}
