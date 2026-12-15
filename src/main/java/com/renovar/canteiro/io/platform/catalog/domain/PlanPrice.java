package com.renovar.canteiro.io.platform.catalog.domain;

import lombok.Getter;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

@Getter
public final class PlanPrice {

    private final UUID id;
    private final UUID planId;
    private final BigDecimal amount;
    private final BigDecimal annualAmount;
    private final LocalDate validFrom;
    private LocalDate validUntil;
    private final Instant createdAt;
    private final Instant updatedAt;

    private PlanPrice(
            UUID id,
            UUID planId,
            BigDecimal amount,
            BigDecimal annualAmount,
            LocalDate validFrom,
            LocalDate validUntil,
            Instant createdAt,
            Instant updatedAt
    ) {
        this.id = id;
        this.planId = requirePlanId(planId);
        this.amount = requireAmount(amount);
        this.annualAmount = requireAnnualAmount(annualAmount);
        this.validFrom = requireValidFrom(validFrom);
        this.validUntil = requireValidUntil(validFrom, validUntil);
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    public static PlanPrice create(UUID planId, BigDecimal amount, LocalDate validFrom, LocalDate validUntil) {
        return create(planId, amount, null, validFrom, validUntil);
    }

    public static PlanPrice create(UUID planId, BigDecimal amount, BigDecimal annualAmount, LocalDate validFrom,
                                LocalDate validUntil) {
        return new PlanPrice(null, planId, amount, annualAmount, validFrom, validUntil, null, null);
    }

    public static PlanPrice rehydrate(
            UUID id,
            UUID planId,
            BigDecimal amount,
            LocalDate validFrom,
            LocalDate validUntil,
            Instant createdAt,
            Instant updatedAt
    ) {
        return rehydrate(id, planId, amount, null, validFrom, validUntil, createdAt, updatedAt);
    }

    public static PlanPrice rehydrate(UUID id, UUID planId, BigDecimal amount, BigDecimal annualAmount, LocalDate validFrom,
                                   LocalDate validUntil, Instant createdAt, Instant updatedAt) {
        return new PlanPrice(id, planId, amount, annualAmount, validFrom, validUntil, createdAt, updatedAt);
    }

    public void endOn(LocalDate validUntil) {
        this.validUntil = requireValidUntil(validFrom, validUntil);
    }

    private static UUID requirePlanId(UUID planId) {
        if (planId == null) {
            throw new IllegalArgumentException("Informe o plano do preço.");
        }
        return planId;
    }

    private static BigDecimal requireAmount(BigDecimal amount) {
        if (amount == null || amount.signum() < 0) {
            throw new IllegalArgumentException("O preço do plano não pode ser negativo.");
        }
        try {
            return amount.setScale(2, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException("O preço do plano pode ter no máximo duas casas decimais.", exception);
        }
    }

    private static BigDecimal requireAnnualAmount(BigDecimal annualAmount) {
        if (annualAmount == null) {
            return null;
        }
        if (annualAmount.signum() <= 0) {
            throw new IllegalArgumentException("O preço anual do plano precisa ser maior que zero.");
        }
        try {
            return annualAmount.setScale(2, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException("O preço anual do plano pode ter no máximo duas casas decimais.", exception);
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
