package com.renovar.canteiro.io.governance.api.response;

import com.renovar.canteiro.io.governance.application.BillingApprovalReview;
import com.renovar.canteiro.io.shared.domain.CurrencyCode;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public record BillingApprovalReviewResponse(UUID contractId, String contractName,
        @Schema(types = {"string", "null"}, description = "Official contract reference shown as the contract number.") String contractReference,
        CurrencyCode currency, LocalDate dueOn,
        @Schema(format = "decimal", example = "150.00") String proposedAmount,
        List<Service> services) {

    @Schema(name = "BillingApprovalReviewServiceResponse")
    public record Service(UUID serviceId, String serviceName,
            @Schema(format = "decimal", example = "150.00") String proposedAmount) { }

    public static BillingApprovalReviewResponse from(BillingApprovalReview review) {
        if (review == null) return null;
        return new BillingApprovalReviewResponse(review.contractId(), review.contractName(), review.contractReference(),
                review.currency(), review.dueOn(), review.proposedAmount(), review.services().stream()
                        .map(service -> new Service(service.serviceId(), service.serviceName(), service.proposedAmount())).toList());
    }
}
