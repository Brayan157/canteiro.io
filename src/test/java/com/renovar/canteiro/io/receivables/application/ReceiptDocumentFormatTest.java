package com.renovar.canteiro.io.receivables.application;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ReceiptDocumentFormatTest {
    @Test
    void formatsCnpjAndCpfWhetherStoredWithOrWithoutPunctuation() {
        assertEquals("CNPJ 74.232.862/0001-86", ReceivableReceiptDocumentService.document("74.232.862/0001-86"));
        assertEquals("CNPJ 74.232.862/0001-86", ReceivableReceiptDocumentService.document("74232862000186"));
        assertEquals("CPF 123.456.789-09", ReceivableReceiptDocumentService.document("123.456.789-09"));
        assertEquals("documento ABC-1", ReceivableReceiptDocumentService.document(" ABC-1 "));
        assertEquals("", ReceivableReceiptDocumentService.document(null));
    }
}
