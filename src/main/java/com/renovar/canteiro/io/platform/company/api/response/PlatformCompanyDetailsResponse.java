package com.renovar.canteiro.io.platform.company.api.response;

import com.renovar.canteiro.io.platform.catalog.domain.CatalogPricingSource;
import com.renovar.canteiro.io.platform.subscription.api.PlatformSubscriptionCourtesyController.CourtesyResponse;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionAccessLevel;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionStatus;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public record PlatformCompanyDetailsResponse(
        UUID id, String corporateName, String tradeName, String document, String email, String phone, String address,
        String logo, boolean active, Instant createdAt, Instant updatedAt, SubscriptionAccessLevel accessLevel,
        List<SubscriptionResponse> subscriptions
) {
    public record SubscriptionResponse(
            UUID id, SubscriptionStatus status, BigDecimal quotedAmount, CatalogPricingSource pricingSource,
            UUID planBundleId, LocalDate pricingEffectiveDate, LocalDate trialStartedOn, LocalDate trialEndsOn,
            Instant createdAt, List<SubscriptionItemResponse> items,
            @Schema(description = "Self-service plan changes, billing period changes and cancellations, newest first. effectiveOn of a CANCEL or CHANGE_PERIOD is the first day of the new situation.")
            List<SubscriptionChangeResponse> changes,
            @Schema(allowableValues = {"MONTHLY", "ANNUAL"}, description = "Billing period in force today.") String billingPeriod,
            @Schema(types = {"string", "null"}, format = "decimal", example = "1990.00", description = "Annual amount in force today, only for ANNUAL.") String annualAmount,
            @Schema(description = "Paid subscription agreed with a company that was on courtesy. trialEndsOn is then the agreed first due date.") boolean fromCourtesy,
            @Schema(nullable = true, description = "Courtesy granted on this subscription, active while endedAt is null.") CourtesyResponse courtesy
    ) {
    }

    public record SubscriptionChangeResponse(UUID id,
            @Schema(allowableValues = {"CHANGE_PLAN", "CHANGE_PERIOD", "CANCEL"}) String type,
            Instant requestedAt, LocalDate effectiveOn,
            @Schema(types = {"string", "null"}) String offerName, List<String> planNames,
            @Schema(types = {"string", "null"}, format = "decimal", example = "199.00") String monthlyAmount,
            @Schema(types = {"string", "null"}, format = "decimal", example = "0.00") String proratedAmount,
            @Schema(allowableValues = {"MONTHLY", "ANNUAL"}) String billingPeriod,
            @Schema(types = {"string", "null"}, format = "decimal", example = "1990.00") String annualAmount) {
    }

    public record SubscriptionItemResponse(UUID planId, String planCode, String planName) {
    }
}
