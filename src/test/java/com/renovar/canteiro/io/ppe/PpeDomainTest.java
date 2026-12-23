package com.renovar.canteiro.io.ppe;

import com.renovar.canteiro.io.ppe.domain.PpeDeliveryBlock;
import com.renovar.canteiro.io.ppe.domain.PpeLotCosting;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PpeDomainTest {
    private static BigDecimal money(String value) { return new BigDecimal(value); }

    @Test
    void sharesFreightAndDiscountInExactCents() {
        assertEquals(List.of(money("33.33"), money("33.34"), money("33.33")),
                PpeLotCosting.distribute(money("100.00"), List.of(money("1.00"), money("1.00"), money("1.00"))));
        // Frete maior que os itens e brinde sem valor.
        assertEquals(List.of(money("75.00"), money("0.00"), money("25.00")),
                PpeLotCosting.distribute(money("100.00"), List.of(money("3.00"), money("0.00"), money("1.00"))));
        assertThrows(IllegalArgumentException.class, () -> PpeLotCosting.distribute(money("1.00"), List.of(money("0.00"))));
    }

    @Test
    void remainingValueNeverPassesWhatWasPaid() {
        assertEquals(money("100.00"), PpeLotCosting.remaining(money("100.00"), 3, 3));
        assertEquals(money("66.67"), PpeLotCosting.remaining(money("100.00"), 3, 2));
        assertEquals(money("0.00"), PpeLotCosting.remaining(money("100.00"), 3, 0));
        assertEquals(money("100.00"), PpeLotCosting.remaining(money("100.00"), 3, 5));
        assertNull(PpeLotCosting.remaining(null, 3, 2));
    }

    @Test
    void blocksDeliveryOnlyForCaExpiredAtPurchaseOrManufacturerExpiry() {
        LocalDate today = LocalDate.of(2026, 12, 22);
        assertNull(PpeDeliveryBlock.of(true, today.minusDays(10), today.minusDays(1), today, today));
        assertEquals(PpeDeliveryBlock.CA_EXPIRED_AT_PURCHASE, PpeDeliveryBlock.of(true, today, today.minusDays(1), null, today));
        assertNull(PpeDeliveryBlock.of(false, today, today.minusDays(1), null, today));
        assertEquals(PpeDeliveryBlock.MANUFACTURER_EXPIRED, PpeDeliveryBlock.of(false, today, null, today.minusDays(1), today));
    }
}
