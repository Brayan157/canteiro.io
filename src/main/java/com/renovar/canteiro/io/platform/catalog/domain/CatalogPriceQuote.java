package com.renovar.canteiro.io.platform.catalog.domain;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Set;
import java.util.UUID;

public record CatalogPriceQuote(
        Set<UUID> planIds,
        BigDecimal amount,
        LocalDate effectiveDate,
        CatalogPricingSource source,
        UUID planBundleId
) {

    public CatalogPriceQuote {
        planIds = Set.copyOf(planIds);
        if (planIds.isEmpty()) {
            throw new IllegalArgumentException("A cotação precisa de pelo menos um plano.");
        }
        if (amount == null || amount.signum() < 0) {
            throw new IllegalArgumentException("O valor da cotação não pode ser negativo.");
        }
        if (effectiveDate == null || source == null) {
            throw new IllegalArgumentException("Informe a data de vigência e a origem da cotação.");
        }
        if (source == CatalogPricingSource.PLAN_BUNDLE && planBundleId == null) {
            throw new IllegalArgumentException("A cotação de pacote precisa identificar o pacote de planos.");
        }
        if (source == CatalogPricingSource.INDIVIDUAL_PLANS && planBundleId != null) {
            throw new IllegalArgumentException("Uma cotação de plano avulso não pode ter pacote.");
        }
    }
}
