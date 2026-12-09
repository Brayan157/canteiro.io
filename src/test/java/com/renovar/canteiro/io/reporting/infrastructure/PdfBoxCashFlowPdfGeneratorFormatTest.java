package com.renovar.canteiro.io.reporting.infrastructure;

import com.renovar.canteiro.io.shared.domain.CurrencyCode;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PdfBoxCashFlowPdfGeneratorFormatTest {

    @Test
    void formatsAmountsInBrazilianStyleWithTheReportCurrencySymbol() {
        assertEquals("R$ 385,00", PdfBoxCashFlowPdfGenerator.formatAmount(new BigDecimal("385.00"), CurrencyCode.BRL));
        assertEquals("R$ 1.234.567,89", PdfBoxCashFlowPdfGenerator.formatAmount(new BigDecimal("1234567.89"), CurrencyCode.BRL));
        assertEquals("-US$ 10,50", PdfBoxCashFlowPdfGenerator.formatAmount(new BigDecimal("-10.5"), CurrencyCode.USD));
        assertEquals("Indisponível", PdfBoxCashFlowPdfGenerator.formatAmount(null, CurrencyCode.BRL));
    }
}
