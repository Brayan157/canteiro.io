package com.renovar.canteiro.io.governance.api.response;

import com.renovar.canteiro.io.governance.application.PayableApprovalReview;
import com.renovar.canteiro.io.shared.domain.CurrencyCode;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDate;
import java.util.List;

public record PayableApprovalReviewResponse(
        @Schema(description = "Proposed destination: WORK or COMPANY.") String financialScope,
        @Schema(types = {"string", "null"}, description = "Work name when the destination is a work.") String workName,
        @Schema(types = {"string", "null"}, description = "Contract name when the payable is linked to a contract.") String contractName,
        @Schema(types = {"string", "null"}, description = "Supplier name when the payable has a supplier.") String supplierName,
        CurrencyCode currency,
        @Schema(format = "decimal", example = "1800.00", description = "Sum of the proposed titles, computed by the API.") String totalAmount,
        List<Title> titles) {

    public record Title(
            @Schema(types = {"string", "null"}) String reference,
            @Schema(format = "date") LocalDate dueOn,
            @Schema(format = "decimal", example = "1800.00") String amount) {
    }

    public static PayableApprovalReviewResponse from(PayableApprovalReview review) {
        if (review == null) return null;
        return new PayableApprovalReviewResponse(review.financialScope(), review.workName(), review.contractName(),
                review.supplierName(), review.currency(), review.totalAmount(),
                review.titles().stream().map(t -> new Title(t.reference(), t.dueOn(), t.amount())).toList());
    }
}
