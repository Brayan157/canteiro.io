package com.renovar.canteiro.io.platform.subscription.api.response;

import com.renovar.canteiro.io.platform.subscription.domain.PlatformChargeStatus;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionAccessLevel;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public record PlatformChargeSummaryResponse(
        UUID id,
        UUID subscriptionId,
        ChargeCompanyResponse company,
        @Schema(example = "99.90") String amount,
        @Schema(example = "BRL", allowableValues = "BRL") String currency,
        LocalDate dueDate,
        PlatformChargeStatus status,
        @Schema(
                nullable = true,
                description = "Latest gateway observation supporting the confirmed status, when recorded."
        ) Instant confirmationObservedAt,
        SubscriptionAccessLevel accessLevel
) {
    public record ChargeCompanyResponse(UUID id, String corporateName, String tradeName) {
    }
}
