package com.renovar.canteiro.io.measurements.domain;

import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MeasurementItemQuantityFieldsTest {
    final BigDecimal one=BigDecimal.ONE;
    @Test void squareMeterRejectsKilogramAndLinearFields(){
        var error=assertThrows(IllegalArgumentException.class,()->MeasurementItemQuantityFields.requireOnlyApplicable(
                MeasurementChargeType.SQUARE_METER,one,null,one,null));
        assertTrue(error.getMessage().contains("kg/m²"));
        assertThrows(IllegalArgumentException.class,()->MeasurementItemQuantityFields.requireOnlyApplicable(
                MeasurementChargeType.SQUARE_METER,one,one,null,null));
    }
    @Test void unitAndLinearRejectForeignFields(){
        assertThrows(IllegalArgumentException.class,()->MeasurementItemQuantityFields.requireOnlyApplicable(
                MeasurementChargeType.UNIT,null,null,null,one));
        assertThrows(IllegalArgumentException.class,()->MeasurementItemQuantityFields.requireOnlyApplicable(
                MeasurementChargeType.LINEAR_METER,one,one,null,null));
    }
    @Test void applicableFieldsAreAccepted(){
        assertDoesNotThrow(()->MeasurementItemQuantityFields.requireOnlyApplicable(MeasurementChargeType.SQUARE_METER,one,null,null,null));
        assertDoesNotThrow(()->MeasurementItemQuantityFields.requireOnlyApplicable(MeasurementChargeType.KILOGRAM_PER_SQUARE_METER,one,null,one,null));
        assertDoesNotThrow(()->MeasurementItemQuantityFields.requireOnlyApplicable(MeasurementChargeType.KILOGRAM_PER_LINEAR_METER,null,one,null,one));
        assertDoesNotThrow(()->MeasurementItemQuantityFields.requireOnlyApplicable(MeasurementChargeType.UNIT,null,null,null,null));
    }
}
