package com.renovar.canteiro.io.governance.api.response;

import com.renovar.canteiro.io.governance.application.SettlementApprovalReview;
import com.renovar.canteiro.io.shared.domain.CurrencyCode;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDate;
import java.util.UUID;

public record SettlementApprovalReviewResponse(UUID receivableId,
        @Schema(description = "Official title reference of the receivable.") String receivableReference,
        UUID contractId, String contractName,
        @Schema(types = {"string", "null"}, description = "Official contract reference shown as the contract number.") String contractReference,
        CurrencyCode currency,
        @Schema(types = {"string", "null"}, format = "decimal", example = "100.00", description = "Proposed amount; null when the request has none.") String amount,
        @Schema(types = {"string", "null"}, format = "date", description = "Proposed receipt date; null when the request has none.") LocalDate receivedOn,
        @Schema(types = {"string", "null"}, description = "Proposed payment method code; null when the request has none.") String paymentMethod) {

    public static SettlementApprovalReviewResponse from(SettlementApprovalReview review) {
        if (review == null) return null;
        return new SettlementApprovalReviewResponse(review.receivableId(), review.receivableReference(), review.contractId(),
                review.contractName(), review.contractReference(), review.currency(), review.amount(), review.receivedOn(),
                review.paymentMethod());
    }
}
