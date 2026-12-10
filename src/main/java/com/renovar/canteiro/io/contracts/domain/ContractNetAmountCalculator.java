package com.renovar.canteiro.io.contracts.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

public final class ContractNetAmountCalculator {

    private ContractNetAmountCalculator() {
    }

    public static ContractNetAmount calculate(List<ContractService> services, ContractDiscount contractDiscount) {
        return calculate(services, contractDiscount, BigDecimal.ZERO);
    }

    public static ContractNetAmount calculate(List<ContractService> services, ContractDiscount contractDiscount,
                                              BigDecimal measurementAdjustmentAmount) {
        BigDecimal subtotal = services.stream()
                .filter(service -> service.getStatus().countsCommercially())
                .map(ContractService::getEffectiveNetAmount)
                .reduce(BigDecimal.ZERO.setScale(2), BigDecimal::add)
                .setScale(2, RoundingMode.HALF_UP);
        return calculateSubtotal(subtotal, contractDiscount, measurementAdjustmentAmount);
    }

    /** Same financial rule for a bounded/aggregated read without materializing all services. */
    public static ContractNetAmount calculateSubtotal(BigDecimal subtotal, ContractDiscount contractDiscount,
                                                       BigDecimal measurementAdjustmentAmount) {
        subtotal = nonNegativeMoney(subtotal, "Service subtotal must not be negative");
        BigDecimal discountAmount = calculateDiscountAmount(subtotal, contractDiscount)
                .add(nonNegativeMoney(measurementAdjustmentAmount, "Measurement adjustment amount must not be negative"))
                .setScale(2, RoundingMode.HALF_UP);
        if (discountAmount.compareTo(subtotal) > 0) {
            throw new IllegalArgumentException("Os ajustes do contrato não podem passar do subtotal dos serviços.");
        }
        BigDecimal netAmount = subtotal.subtract(discountAmount).setScale(2, RoundingMode.HALF_UP);
        if (netAmount.signum() < 0) {
            throw new IllegalArgumentException("O valor líquido do contrato não pode ser negativo.");
        }
        return new ContractNetAmount(subtotal, discountAmount, netAmount);
    }

    private static BigDecimal calculateDiscountAmount(BigDecimal subtotal, ContractDiscount contractDiscount) {
        if (contractDiscount == null) {
            return BigDecimal.ZERO.setScale(2);
        }
        BigDecimal amount = contractDiscount.getDiscountType() == DiscountType.FIXED
                ? contractDiscount.getDiscountValue()
                : subtotal.multiply(contractDiscount.getDiscountValue())
                        .divide(new BigDecimal("100"), 2, RoundingMode.HALF_UP);
        amount = amount.setScale(2, RoundingMode.HALF_UP);
        if (amount.compareTo(subtotal) > 0) {
            throw new IllegalArgumentException("O desconto do contrato não pode passar do subtotal dos serviços.");
        }
        return amount;
    }

    private static BigDecimal nonNegativeMoney(BigDecimal value, String message) {
        if (value == null || value.signum() < 0) {
            throw new IllegalArgumentException(message);
        }
        return value.setScale(2, RoundingMode.HALF_UP);
    }
}
