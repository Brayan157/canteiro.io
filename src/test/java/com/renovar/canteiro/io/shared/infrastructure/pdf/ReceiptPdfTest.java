package com.renovar.canteiro.io.shared.infrastructure.pdf;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReceiptPdfTest {
    @Test
    void writesAmountsInPortugueseWords() {
        assertEquals("um real", ReceiptPdf.amountInWords(new BigDecimal("1.00")));
        assertEquals("cinquenta reais", ReceiptPdf.amountInWords(new BigDecimal("50.00")));
        assertEquals("cem reais e um centavo", ReceiptPdf.amountInWords(new BigDecimal("100.01")));
        assertEquals("cento e vinte e três reais e quarenta e cinco centavos", ReceiptPdf.amountInWords(new BigDecimal("123.45")));
        assertEquals("mil reais", ReceiptPdf.amountInWords(new BigDecimal("1000.00")));
        assertEquals("mil duzentos e trinta e quatro reais e cinquenta e seis centavos", ReceiptPdf.amountInWords(new BigDecimal("1234.56")));
        assertEquals("dois mil e quinhentos reais", ReceiptPdf.amountInWords(new BigDecimal("2500.00")));
        assertEquals("um milhão de reais", ReceiptPdf.amountInWords(new BigDecimal("1000000.00")));
        assertEquals("dois milhões, trezentos mil e quatro reais", ReceiptPdf.amountInWords(new BigDecimal("2300004.00")));
        assertEquals("noventa e nove centavos", ReceiptPdf.amountInWords(new BigDecimal("0.99")));
    }

    @Test
    void rendersAPdfEvenWithCharactersTheStandardFontCannotDraw() {
        byte[] pdf = ReceiptPdf.render(new ReceiptPdf.Document("RECIBO", "Empresa ✓", "CNPJ 1", "Texto com emoji 🙂 e acentuação",
                List.of(new ReceiptPdf.Field("Campo", "valor"), new ReceiptPdf.Field("Vazio", null)), "Rodapé"));
        assertTrue(new String(pdf, 0, 5).startsWith("%PDF"));
    }
}
