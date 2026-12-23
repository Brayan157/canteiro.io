package com.renovar.canteiro.io.governance.application;

import com.renovar.canteiro.io.governance.application.undo.UndoHandler;
import com.renovar.canteiro.io.governance.domain.ChangeRequest;

import java.util.List;
import java.util.Map;

public record ChangeRequestListItem(
        ChangeRequest changeRequest,
        ChangeRequestRequesterProjection requester,
        ChangeRequestEntityProjection entity,
        Map<String, Object> previousData,
        Map<String, Object> proposedData,
        Map<String, Object> proposedSummary,
        BillingApprovalReview billingReview,
        SettlementApprovalReview settlementReview,
        PayableApprovalReview payableReview,
        List<UndoHandler.Field> fieldChanges
) {
}
