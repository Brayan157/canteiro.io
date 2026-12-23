package com.renovar.canteiro.io.ppe.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * Divide valores em centavos exatos pelo acumulado: cada parte é a diferença entre dois acumulados arredondados,
 * então a soma sempre fecha e a última parte absorve a sobra. Serve ao rateio de frete e desconto, que pode
 * passar do valor dos itens (limite que ProportionalMoneyAllocation não aceita), e ao custo por unidade do lote.
 */
public final class PpeLotCosting {
    private PpeLotCosting() { }

    public static List<BigDecimal> distribute(BigDecimal total, List<BigDecimal> weights) {
        BigDecimal sum = weights.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        if (total.signum() < 0 || sum.signum() <= 0 || weights.stream().anyMatch(weight -> weight.signum() < 0)) {
            throw new IllegalArgumentException("A divisão exige valores não negativos.");
        }
        List<BigDecimal> shares = new ArrayList<>();
        BigDecimal reached = BigDecimal.ZERO;
        BigDecimal assigned = BigDecimal.ZERO.setScale(2);
        for (BigDecimal weight : weights) {
            reached = reached.add(weight);
            BigDecimal upTo = total.multiply(reached).divide(sum, 2, RoundingMode.HALF_UP);
            shares.add(upTo.subtract(assigned));
            assigned = upTo;
        }
        return List.copyOf(shares);
    }

    /** Custo do que resta no lote. Sobra de contagem não aumenta o valor pago. */
    public static BigDecimal remaining(BigDecimal totalCost, int lotQuantity, int balance) {
        if (totalCost == null) return null;
        if (balance >= lotQuantity) return totalCost;
        return totalCost.multiply(BigDecimal.valueOf(balance)).divide(BigDecimal.valueOf(lotQuantity), 2, RoundingMode.HALF_UP);
    }
}
