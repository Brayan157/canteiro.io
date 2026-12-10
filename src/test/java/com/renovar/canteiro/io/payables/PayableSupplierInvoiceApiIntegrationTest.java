package com.renovar.canteiro.io.payables;

import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PayableSupplierInvoiceApiIntegrationTest extends PayableCatalogApiIntegrationTest {
    private static final String ROOT = "/api/v1/company/payables";
    private static final String PAYEE = "12345678000195";
    private static final String BUYER = "98765432000198";

    @Test
    void preservesOnePrivateSourceChecksTenantAndKeepsTheTitleUnchanged() throws Exception {
        var owner = owner();
        jdbc.update("UPDATE company SET document = ? WHERE id = ?", BUYER, owner.company());
        String supplier = call(owner, post(SUPPLIERS), Map.of("name", "Fornecedor NF-e", "document", PAYEE), 201)
                .at("/supplier/id").asText();
        String group = group(owner, supplier, "100.00");
        String source = path(group) + "/source";
        var writer = actor(owner.company(), Map.of(AccessModule.PAYABLES, List.of(AccessAction.READ, AccessAction.CREATE_DIRECT)));
        var reader = actor(owner.company(), Map.of(AccessModule.PAYABLES, List.of(AccessAction.READ)));
        var exporter = actor(owner.company(), Map.of(AccessModule.PAYABLES, List.of(AccessAction.READ, AccessAction.EXPORT)));
        byte[] xml = fixture(key());

        upload(reader, source, xml, 403);
        upload(writer, source, xml, 201);
        upload(writer, source, xml, 200);
        upload(writer, source, (new String(xml, StandardCharsets.UTF_8) + "\n").getBytes(StandardCharsets.UTF_8), 409);
        upload(writer, path(group(owner, supplier, "101.00")) + "/source", xml, 409);
        upload(writer, path(group(owner, supplier, "100.00")) + "/source", xml, 409);

        assertEquals(key(), call(reader, get(path(group)), null, 200).path("accessKey").asText());
        call(owner(), get(path(group)), null, 404);
        call(reader, get(source), null, 403);
        byte[] downloaded = mvc.perform(get(source).with(jwt().jwt(token -> token.subject(exporter.user().toString()))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        assertArrayEquals(xml, downloaded);
        assertEquals(1L, jdbc.queryForObject("SELECT COUNT(*) FROM payable_supplier_invoice WHERE company_id = ?", Long.class, owner.company()));
        assertEquals("OPEN", jdbc.queryForObject("SELECT status FROM payable WHERE financial_group_id = ?", String.class, UUID.fromString(group)));
        assertEquals("100.00", jdbc.queryForObject("SELECT original_amount FROM payable WHERE financial_group_id = ?", java.math.BigDecimal.class,
                UUID.fromString(group)).toPlainString());
    }

    private String group(Actor owner, String supplier, String amount) throws Exception {
        return call(owner, post(ROOT), Map.of("operationId", UUID.randomUUID(), "financialScope", "COMPANY", "supplierId", supplier,
                "titles", List.of(Map.of("reference", "NF-e de fornecedor", "originalAmount", amount, "dueOn", "2026-12-15"))), 201)
                .path("financialGroupId").asText();
    }

    private void upload(Actor actor, String path, byte[] xml, int expected) throws Exception {
        mvc.perform(multipart(org.springframework.http.HttpMethod.PUT, path)
                        .file(new MockMultipartFile("file", "nota.xml", "application/xml", xml))
                        .with(jwt().jwt(token -> token.subject(actor.user().toString()))))
                .andExpect(status().is(expected));
    }

    private String path(String group) {
        return ROOT + "/groups/" + group + "/supplier-invoice";
    }

    private String key() {
        String prefix = "3526121234567800019555001000000042112345678";
        int sum = 0;
        for (int index = 42; index >= 0; index--) {
            sum += (prefix.charAt(index) - '0') * (2 + (42 - index) % 8);
        }
        int digit = 11 - sum % 11;
        return prefix + (digit > 9 ? 0 : digit);
    }

    private byte[] fixture(String key) {
        return """
                <nfeProc xmlns="http://www.portalfiscal.inf.br/nfe" versao="4.00"><NFe><infNFe Id="NFe%s" versao="4.00">
                  <ide><mod>55</mod><nNF>42</nNF><dhEmi>2026-12-07T12:00:00-03:00</dhEmi><tpAmb>1</tpAmb></ide>
                  <emit><CNPJ>%s</CNPJ></emit><dest><CNPJ>%s</CNPJ></dest>
                  <cobr><dup><dVenc>2026-12-15</dVenc><vDup>100.00</vDup></dup></cobr>
                </infNFe></NFe><protNFe versao="4.00"><infProt><tpAmb>1</tpAmb><chNFe>%s</chNFe>
                  <nProt>135260000000001</nProt><cStat>100</cStat></infProt></protNFe></nfeProc>
                """.formatted(key, PAYEE, BUYER, key).getBytes(StandardCharsets.UTF_8);
    }
}
