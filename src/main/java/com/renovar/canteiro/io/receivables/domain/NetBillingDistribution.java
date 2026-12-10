package com.renovar.canteiro.io.receivables.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;

/** Proportional net capacities. Existing commitments are removed before invoking this calculation. */
public final class NetBillingDistribution {
    private NetBillingDistribution() { }

    public static Map<String, BigDecimal> allocate(BigDecimal netAmount, Map<String, BigDecimal> grossWeights) {
        BigDecimal amount = netAmount.setScale(2, RoundingMode.UNNECESSARY);
        if (grossWeights.values().stream().anyMatch(value -> value == null || value.signum() < 0 || value.stripTrailingZeros().scale() > 2)) {
            throw new IllegalArgumentException("Os valores para dividir o saldo não podem ser negativos.");
        }
        BigDecimal total = grossWeights.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2);
        if (amount.signum() < 0 || amount.compareTo(total) > 0) throw new IllegalStateException("O saldo a cobrar do contrato precisa de conciliação financeira.");
        var keys = grossWeights.keySet().stream().sorted().toList();
        // Divide o DESCONTO (bruto − líquido) com a mesma regra de ContractDiscountApportionment, usada na cobertura
        // da NF: cada parte arredondada HALF_UP e a sobra de centavos no maior valor (empate: menor chave). Assim o
        // líquido disponível de cada serviço é exatamente o líquido que a NF vai exigir, sem diferença de 1 centavo.
        BigDecimal discount = total.subtract(amount);
        Map<String, BigDecimal> discountShares = new LinkedHashMap<>();
        BigDecimal assigned = BigDecimal.ZERO.setScale(2);
        for (String key : keys) {
            BigDecimal share = total.signum() == 0 ? BigDecimal.ZERO.setScale(2)
                    : grossWeights.get(key).multiply(discount).divide(total, 2, RoundingMode.HALF_UP);
            discountShares.put(key, share); assigned = assigned.add(share);
        }
        BigDecimal residual = discount.subtract(assigned);
        var bySize = keys.stream().sorted(Comparator.<String, BigDecimal>comparing(grossWeights::get).reversed()
                .thenComparing(Comparator.naturalOrder())).toList();
        for (String key : bySize) {
            if (residual.signum() == 0) break;
            BigDecimal current = discountShares.get(key);
            // Nunca deixa a parte do desconto negativa nem maior que o bruto do próprio serviço.
            BigDecimal adjusted = current.add(residual).max(BigDecimal.ZERO.setScale(2)).min(grossWeights.get(key).setScale(2));
            residual = residual.subtract(adjusted.subtract(current));
            discountShares.put(key, adjusted);
        }
        if (residual.signum() != 0) throw new IllegalStateException("O arredondamento do saldo a cobrar não fechou.");
        Map<String, BigDecimal> result = new LinkedHashMap<>();
        for (String key : keys) result.put(key, grossWeights.get(key).setScale(2).subtract(discountShares.get(key)));
        return Collections.unmodifiableMap(result);
    }

    public static BigDecimal consumeGross(BigDecimal requestedNet, BigDecimal availableNet, BigDecimal availableGross) {
        BigDecimal net = requestedNet.setScale(2, RoundingMode.UNNECESSARY);
        if (net.signum() <= 0 || net.compareTo(availableNet) > 0) throw new IllegalStateException("O valor pedido passa do disponível na origem.");
        return net.compareTo(availableNet) == 0 ? availableGross
                : net.multiply(availableGross).divide(availableNet, 2, RoundingMode.DOWN);
    }
}
