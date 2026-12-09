package com.renovar.canteiro.io.receivables.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Rateio determinístico das linhas legadas de desconto do contrato ({@link BillingAllocationType#CONTRACT_DISCOUNT})
 * de UMA cobrança entre os grupos de serviço da mesma cobrança.
 *
 * <p>Primeiro o desconto total da cobrança é dividido entre os serviços, proporcionalmente ao valor bruto de cada
 * serviço na cobrança; depois a parte de cada serviço é dividida entre as alocações (base/composições) do serviço,
 * proporcionalmente ao valor de cada alocação. Em cada nível cada parte é arredondada para centavos (HALF_UP) e a
 * diferença de arredondamento vai para o maior item (empate: menor identificador em texto). A soma das partes é
 * sempre exatamente igual ao desconto. Nada é persistido: o rateio é recalculado a partir das alocações imutáveis.
 *
 * <p>A mesma regra é reproduzida em SQL no relatório de controle de faturamento; mantenha ambas alinhadas.
 */
public final class ContractDiscountApportionment {
    private ContractDiscountApportionment() { }

    /**
     * @param installmentAllocations alocações ATIVAS de uma única cobrança
     * @return desconto (positivo) atribuído a cada alocação SERVICE; vazio quando o rateio não é comprovável
     *         (desconto sem serviço, desconto maior ou igual ao bruto ou alocação com valor líquido não positivo)
     */
    public static Optional<Map<UUID, BigDecimal>> apportion(Collection<BillingAllocation> installmentAllocations) {
        BigDecimal discount = BigDecimal.ZERO.setScale(2);
        Map<UUID, List<BillingAllocation>> byService = new LinkedHashMap<>();
        for (BillingAllocation allocation : installmentAllocations) {
            if (allocation.getType() == BillingAllocationType.CONTRACT_DISCOUNT) {
                discount = discount.add(allocation.getAllocatedAmount().negate());
            } else if (allocation.getType() == BillingAllocationType.SERVICE && allocation.getContractServiceId() != null
                    && allocation.getAllocatedAmount().signum() > 0) {
                byService.computeIfAbsent(allocation.getContractServiceId(), ignored -> new ArrayList<>()).add(allocation);
            } else {
                return Optional.empty();
            }
        }
        Map<UUID, BigDecimal> result = new LinkedHashMap<>();
        if (discount.signum() == 0) {
            byService.values().forEach(lines -> lines.forEach(line -> result.put(line.getId(), BigDecimal.ZERO.setScale(2))));
            return Optional.of(result);
        }
        if (discount.signum() < 0 || byService.isEmpty()) return Optional.empty();
        Map<UUID, BigDecimal> serviceWeights = new LinkedHashMap<>();
        byService.forEach((service, lines) -> serviceWeights.put(service, sum(lines)));
        if (discount.compareTo(sumValues(serviceWeights)) >= 0) return Optional.empty();
        Map<UUID, BigDecimal> serviceShares = split(discount, serviceWeights);
        for (var entry : byService.entrySet()) {
            Map<UUID, BigDecimal> lineWeights = new LinkedHashMap<>();
            entry.getValue().forEach(line -> lineWeights.put(line.getId(), line.getAllocatedAmount()));
            Map<UUID, BigDecimal> lineShares = split(serviceShares.get(entry.getKey()), lineWeights);
            for (var line : entry.getValue()) {
                BigDecimal share = lineShares.get(line.getId());
                if (line.getAllocatedAmount().subtract(share).signum() <= 0) return Optional.empty();
                result.put(line.getId(), share);
            }
        }
        return Optional.of(result);
    }

    /** Divide {@code amount} proporcionalmente aos pesos; o resíduo de arredondamento vai para o maior peso. */
    static Map<UUID, BigDecimal> split(BigDecimal amount, Map<UUID, BigDecimal> weights) {
        BigDecimal total = sumValues(weights);
        Map<UUID, BigDecimal> shares = new LinkedHashMap<>();
        BigDecimal assigned = BigDecimal.ZERO.setScale(2);
        for (var entry : weights.entrySet()) {
            BigDecimal share = entry.getValue().multiply(amount).divide(total, 2, RoundingMode.HALF_UP);
            shares.put(entry.getKey(), share);
            assigned = assigned.add(share);
        }
        UUID largest = weights.entrySet().stream()
                .sorted(Comparator.<Map.Entry<UUID, BigDecimal>, BigDecimal>comparing(Map.Entry::getValue).reversed()
                        .thenComparing(entry -> entry.getKey().toString()))
                .findFirst().orElseThrow().getKey();
        shares.put(largest, shares.get(largest).add(amount.subtract(assigned)));
        return shares;
    }

    private static BigDecimal sum(List<BillingAllocation> lines) {
        return lines.stream().map(BillingAllocation::getAllocatedAmount).reduce(BigDecimal.ZERO.setScale(2), BigDecimal::add);
    }

    private static BigDecimal sumValues(Map<UUID, BigDecimal> values) {
        return values.values().stream().reduce(BigDecimal.ZERO.setScale(2), BigDecimal::add);
    }
}
