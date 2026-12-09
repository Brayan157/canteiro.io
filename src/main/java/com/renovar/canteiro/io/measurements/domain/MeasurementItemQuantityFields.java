package com.renovar.canteiro.io.measurements.domain;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * Recusa grandezas que não pertencem ao tipo de cobrança do item (ex.: kg/m² num item em m²), em vez de ignorá-las
 * sem aviso. {@code unitQuantity} continua opcional e informativa nos tipos não-UNIT (AGENTS 8.2.8).
 */
public final class MeasurementItemQuantityFields {
    private MeasurementItemQuantityFields() { }

    public static void requireOnlyApplicable(MeasurementChargeType chargeType, BigDecimal areaSquareMeters,
                                             BigDecimal linearMeters, BigDecimal kilogramsPerSquareMeter,
                                             BigDecimal kilogramsPerLinearMeter) {
        if (chargeType == null) return;
        boolean area = chargeType == MeasurementChargeType.SQUARE_METER || chargeType == MeasurementChargeType.KILOGRAM_PER_SQUARE_METER;
        boolean linear = chargeType == MeasurementChargeType.LINEAR_METER || chargeType == MeasurementChargeType.KILOGRAM_PER_LINEAR_METER;
        List<String> invalid = new ArrayList<>();
        if (!area && areaSquareMeters != null) invalid.add("área (areaSquareMeters)");
        if (!linear && linearMeters != null) invalid.add("metragem (linearMeters)");
        if (chargeType != MeasurementChargeType.KILOGRAM_PER_SQUARE_METER && kilogramsPerSquareMeter != null)
            invalid.add("kg/m² (kilogramsPerSquareMeter)");
        if (chargeType != MeasurementChargeType.KILOGRAM_PER_LINEAR_METER && kilogramsPerLinearMeter != null)
            invalid.add("kg/m (kilogramsPerLinearMeter)");
        if (!invalid.isEmpty()) {
            throw new IllegalArgumentException("O tipo de cobrança " + label(chargeType) + " não usa: "
                    + String.join(", ", invalid) + ". Remova esses campos ou escolha o tipo de cobrança correto.");
        }
    }

    private static String label(MeasurementChargeType type) {
        return switch (type) {
            case SQUARE_METER -> "m²";
            case LINEAR_METER -> "metro linear";
            case KILOGRAM_PER_SQUARE_METER -> "kg/m²";
            case KILOGRAM_PER_LINEAR_METER -> "kg/metro linear";
            case UNIT -> "unidade";
        };
    }
}
