package com.renovar.canteiro.io.payables.application;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SupplierNfeParserTest {
    private static final String FIRST_43 = "3526121234567800019555001000000042112345678";

    @Test
    void readsProcessedInvoiceAndDeclaredInstallment() {
        String key = fixtureKey();
        var parsed = SupplierNfeParser.parse(fixture(key, key));
        assertThat(parsed.accessKey()).isEqualTo(key);
        assertThat(parsed.issuerDocument()).isEqualTo("12345678000195");
        assertThat(parsed.recipientDocument()).isEqualTo("98765432000198");
        assertThat(parsed.issuedOn()).isEqualTo(LocalDate.of(2026, 12, 7));
        assertThat(parsed.installments()).hasSize(1);
        assertThat(parsed.installments().getFirst().amount()).isEqualByComparingTo("100.00");
    }

    @Test
    void rejectsInconsistentProtocolAndExternalEntityDeclarations() {
        String key = fixtureKey();
        assertThatThrownBy(() -> SupplierNfeParser.parse(fixture(key, "0".repeat(44))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SupplierNfeParser.parse("<!DOCTYPE nfeProc><nfeProc/>".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private String fixtureKey() {
        int sum = 0;
        for (int index = FIRST_43.length() - 1; index >= 0; index--) {
            sum += (FIRST_43.charAt(index) - '0') * (2 + (FIRST_43.length() - 1 - index) % 8);
        }
        return FIRST_43 + ((11 - sum % 11) > 9 ? 0 : 11 - sum % 11);
    }

    private byte[] fixture(String key, String protocolKey) {
        return """
                <nfeProc xmlns="http://www.portalfiscal.inf.br/nfe" versao="4.00">
                  <NFe><infNFe Id="NFe%s" versao="4.00">
                    <ide><mod>55</mod><nNF>42</nNF><dhEmi>2026-12-07T23:59:00-03:00</dhEmi><tpAmb>1</tpAmb></ide>
                    <emit><CNPJ>12345678000195</CNPJ></emit><dest><CNPJ>98765432000198</CNPJ></dest>
                    <cobr><dup><dVenc>2026-12-15</dVenc><vDup>100.00</vDup></dup></cobr>
                  </infNFe></NFe><protNFe versao="4.00"><infProt><tpAmb>1</tpAmb><chNFe>%s</chNFe>
                    <nProt>135260000000001</nProt><cStat>100</cStat></infProt></protNFe>
                </nfeProc>
                """.formatted(key, protocolKey).getBytes(StandardCharsets.UTF_8);
    }
}
