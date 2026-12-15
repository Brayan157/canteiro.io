package com.renovar.canteiro.io.platform.catalog.domain;

import lombok.Getter;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

@Getter
public final class PlanBundlePrice {

    private final UUID id;
    private final UUID planBundleId;
    private final BigDecimal amount;
    private final BigDecimal annualAmount;
    private final LocalDate validFrom;
    private LocalDate validUntil;
    private final Instant createdAt;
    private final Instant updatedAt;

    private PlanBundlePrice(
            UUID id,
            UUID planBundleId,
            BigDecimal amount,
            BigDecimal annualAmount,
            LocalDate validFrom,
            LocalDate validUntil,
            Instant createdAt,
            Instant updatedAt
    ) {
        this.id = id;
        this.planBundleId = requirePlanBundleId(planBundleId);
        this.amount = requireAmount(amount);
        this.annualAmount = requireAnnualAmount(annualAmount);
        this.validFrom = requireValidFrom(validFrom);
        this.validUntil = requireValidUntil(validFrom, validUntil);
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    public static PlanBundlePrice create(
            UUID planBundleId,
            BigDecimal amount,
            LocalDate validFrom,
            LocalDate validUntil
    ) {
        return create(planBundleId, amount, null, validFrom, validUntil);
    }

    public static PlanBundlePrice create(UUID planBundleId, BigDecimal amount, BigDecimal annualAmount, LocalDate validFrom,
                                LocalDate validUntil) {
        return new PlanBundlePrice(null, planBundleId, amount, annualAmount, validFrom, validUntil, null, null);
    }

    public static PlanBundlePrice rehydrate(
            UUID id,
            UUID planBundleId,
            BigDecimal amount,
            LocalDate validFrom,
            LocalDate validUntil,
            Instant createdAt,
            Instant updatedAt
    ) {
        return rehydrate(id, planBundleId, amount, null, validFrom, validUntil, createdAt, updatedAt);
    }

    public static PlanBundlePrice rehydrate(UUID id, UUID planBundleId, BigDecimal amount, BigDecimal annualAmount, LocalDate validFrom,
                                   LocalDate validUntil, Instant createdAt, Instant updatedAt) {
        return new PlanBundlePrice(id, planBundleId, amount, annualAmount, validFrom, validUntil, createdAt, updatedAt);
    }

    public void endOn(LocalDate validUntil) {
        this.validUntil = requireValidUntil(validFrom, validUntil);
    }

    private static UUID requirePlanBundleId(UUID planBundleId) {
        if (planBundleId == null) {
            throw new IllegalArgumentException("Informe o pacote do preço.");
        }
        return planBundleId;
    }

    private static BigDecimal requireAmount(BigDecimal amount) {
        if (amount == null || amount.signum() < 0) {
            throw new IllegalArgumentException("O preço do pacote não pode ser negativo.");
        }
        try {
            return amount.setScale(2, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException("O preço do pacote pode ter no máximo duas casas decimais.", exception);
        }
    }

    private static BigDecimal requireAnnualAmount(BigDecimal annualAmount) {
        if (annualAmount == null) {
            return null;
        }
        if (annualAmount.signum() <= 0) {
            throw new IllegalArgumentException("O preço anual do pacote precisa ser maior que zero.");
        }
        try {
            return annualAmount.setScale(2, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException("O preço anual do pacote pode ter no máximo duas casas decimais.", exception);
        }
    }

    private static LocalDate requireValidFrom(LocalDate validFrom) {
        if (validFrom == null) {
            throw new IllegalArgumentException("Informe o início da vigência do preço.");
        }
        return validFrom;
    }

    private static LocalDate requireValidUntil(LocalDate validFrom, LocalDate validUntil) {
        if (validUntil != null && validUntil.isBefore(validFrom)) {
            throw new IllegalArgumentException("O fim da vigência não pode ser antes do início.");
        }
        return validUntil;
    }
}
