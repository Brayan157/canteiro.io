package com.renovar.canteiro.io.platform.company.api;

import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionBillingRepository.BillingPeriod;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.util.List;
import java.util.UUID;

public record CompanyOnboardingCreateRequest(
        @NotBlank String corporateName,
        String tradeName,
        @NotBlank String document,
        @NotBlank @Email String email,
        String phone,
        String address,
        @NotBlank @Email String ownerEmail,
        @NotEmpty List<@NotNull UUID> planIds,
        @io.swagger.v3.oas.annotations.media.Schema(description = "Total revisado para o período escolhido. Divergência na cotação retorna 409 antes do cadastro.")
        @jakarta.validation.constraints.PositiveOrZero java.math.BigDecimal expectedAmount,
        @io.swagger.v3.oas.annotations.media.Schema(defaultValue = "MONTHLY") BillingPeriod billingPeriod
) {
}
