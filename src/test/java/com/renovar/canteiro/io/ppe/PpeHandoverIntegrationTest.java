package com.renovar.canteiro.io.ppe;

import com.renovar.canteiro.io.AbstractPostgresIntegrationTest;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.access.domain.PermissionRepository;
import com.renovar.canteiro.io.access.domain.Role;
import com.renovar.canteiro.io.access.domain.RolePermission;
import com.renovar.canteiro.io.access.domain.RolePermissionRepository;
import com.renovar.canteiro.io.access.domain.RoleRepository;
import com.renovar.canteiro.io.access.domain.UserRole;
import com.renovar.canteiro.io.access.domain.UserRoleRepository;
import com.renovar.canteiro.io.customers.domain.FinalCustomer;
import com.renovar.canteiro.io.customers.domain.FinalCustomerRepository;
import com.renovar.canteiro.io.customers.domain.FinalCustomerType;
import com.renovar.canteiro.io.identity.domain.CompanyUser;
import com.renovar.canteiro.io.identity.domain.CompanyUserRepository;
import com.renovar.canteiro.io.identity.domain.User;
import com.renovar.canteiro.io.identity.domain.UserRepository;
import com.renovar.canteiro.io.identity.domain.UserType;
import com.renovar.canteiro.io.platform.company.domain.Company;
import com.renovar.canteiro.io.platform.company.domain.CompanyRepository;
import com.renovar.canteiro.io.works.domain.Work;
import com.renovar.canteiro.io.works.domain.WorkExecutionLocationType;
import com.renovar.canteiro.io.works.domain.WorkRepository;
import com.renovar.canteiro.io.works.domain.WorkStatus;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import static com.renovar.canteiro.io.access.domain.AccessAction.ACCESS_ALL_WAREHOUSES;
import static com.renovar.canteiro.io.access.domain.AccessAction.ADJUST_PPE_STOCK;
import static com.renovar.canteiro.io.access.domain.AccessAction.DELIVER_PPE;
import static com.renovar.canteiro.io.access.domain.AccessAction.EXPORT;
import static com.renovar.canteiro.io.access.domain.AccessAction.MANAGE_PPE_CATALOG;
import static com.renovar.canteiro.io.access.domain.AccessAction.MANAGE_PPE_PURCHASES;
import static com.renovar.canteiro.io.access.domain.AccessAction.READ;
import static com.renovar.canteiro.io.access.domain.AccessAction.VIEW_PPE_COSTS;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

@AutoConfigureMockMvc
class PpeHandoverIntegrationTest extends AbstractPostgresIntegrationTest {
    private static final String PPE = "/api/v1/company/ppe";
    private static final AccessAction[] ALL = {READ, MANAGE_PPE_CATALOG, MANAGE_PPE_PURCHASES, ADJUST_PPE_STOCK, VIEW_PPE_COSTS, ACCESS_ALL_WAREHOUSES,
            DELIVER_PPE, EXPORT};
    private static final LocalDate TODAY = LocalDate.now(java.time.ZoneId.of("America/Sao_Paulo"));

    @Autowired MockMvc mvc;
    @Autowired CompanyRepository companies;
    @Autowired UserRepository users;
    @Autowired CompanyUserRepository memberships;
    @Autowired RoleRepository roles;
    @Autowired PermissionRepository permissions;
    @Autowired RolePermissionRepository rolePermissions;
    @Autowired UserRoleRepository userRoles;
    @Autowired FinalCustomerRepository customers;
    @Autowired WorkRepository works;
    @Autowired JdbcTemplate jdbc;
    private final ObjectMapper json = new ObjectMapper();

    record Actor(UUID company, UUID user) { }

    /** Empresa com um almoxarifado, uma luva com saldo e uma pessoa na obra. */
    record Site(Actor owner, UUID work, String warehouse, String size, String lot, UUID person) { }

    // ---------- Entrega, troca e devolução ----------

    @Test
    void deliversExchangesAndReturnsKeepingStockAndSheetTogether() throws Exception {
        var site = site(10);
        var body = delivery(site, 3);
        var first = call(site.owner(), post(PPE + "/handovers"), body, 201);
        assertEquals(id(first), id(call(site.owner(), post(PPE + "/handovers"), body, 200)));
        assertEquals(1, count("ppe_handover", site.owner()));
        assertEquals(7, balance(site, false));
        assertEquals("CA-100", first.at("/items/0/caNumber").asText());
        assertEquals(TODAY.plusDays(30).toString(), first.at("/items/0/replaceBy").asText());
        assertTrue(first.path("signatureMethod").isNull());
        body.put("occurredOn", TODAY.minusDays(0).toString());
        body.put("workId", null);
        assertEquals("PPE_OPERATION_CONFLICT", call(site.owner(), post(PPE + "/handovers"), body, 409).path("reason").asText());

        // Troca: devolve um bom, descarta um e recebe outro no mesmo ato.
        String item = first.at("/items/0/id").asText();
        var exchange = delivery(site, 1);
        exchange.put("returns", List.of(back(item, 1, "SIZE", "RETURNED"), back(item, 1, "WEAR", "DISCARDED")));
        var second = call(site.owner(), post(PPE + "/handovers"), exchange, 201);
        assertEquals(2, second.path("returns").size());
        assertEquals(6, balance(site, false));
        var person = call(site.owner(), get(person(site)), null, 200);
        assertEquals(2, person.path("heldItems").size());
        assertEquals("PPE_RETURN_EXCEEDS_HELD", call(site.owner(), post(PPE + "/handovers"), giveBack(site, item, 2, "WEAR", "DISCARDED"), 409).path("reason").asText());

        // Só volta ao estoque depois de conferido, como usado, sem valor e no estoque geral.
        var waiting = call(site.owner(), get(PPE + "/returns/awaiting-cleaning"), null, 200);
        assertEquals(1, waiting.path("totalItems").asInt());
        String returned = waiting.at("/items/0/id").asText();
        assertEquals(0, balance(site, true));
        call(site.owner(), post(PPE + "/returns/" + returned + "/resolve"), Map.of("resolution", "RESTOCKED"), 204);
        call(site.owner(), post(PPE + "/returns/" + returned + "/resolve"), Map.of("resolution", "RESTOCKED"), 204);
        assertEquals("PPE_RETURN_RESOLVED", call(site.owner(), post(PPE + "/returns/" + returned + "/resolve"), Map.of("resolution", "DISCARDED"), 409).path("reason").asText());
        assertEquals(1, balance(site, true));
        var stock = call(site.owner(), get(PPE + "/stock"), null, 200);
        assertEquals(2, stock.path("totalItems").asInt());
        assertTrue(stock.at("/items/1/used").asBoolean());
        assertFalse(stock.at("/items/1/hasValue").asBoolean());

        // O usado também pode ser entregue e contado, separado do novo.
        var used = delivery(site, 1);
        used.put("deliveries", List.of(Map.of("lotId", site.lot(), "used", true, "quantity", 1)));
        var third = call(site.owner(), post(PPE + "/handovers"), used, 201);
        assertTrue(third.at("/items/0/used").asBoolean());
        assertEquals("PPE_STOCK_INSUFFICIENT", call(site.owner(), post(PPE + "/handovers"), renewed(used), 409).path("reason").asText());
        assertEquals("PPE_RETURN_ALREADY_USED", cancel(site, id(second), 409).path("reason").asText());
        cancel(site, id(third), 200);
        call(site.owner(), post(PPE + "/warehouses/" + site.warehouse() + "/counts"), Map.of("operationId", UUID.randomUUID(), "reason", "Sumiu",
                "lines", List.of(Map.of("lotId", site.lot(), "used", true, "expectedQuantity", 1, "countedQuantity", 0),
                        Map.of("lotId", site.lot(), "expectedQuantity", 6, "countedQuantity", 6))), 204);
        assertEquals(0, balance(site, true));
        assertEquals(6, balance(site, false));
    }

    @Test
    void cancelsAnActAndPutsEverythingBack() throws Exception {
        var site = site(5);
        var first = call(site.owner(), post(PPE + "/handovers"), delivery(site, 2), 201);
        String item = first.at("/items/0/id").asText();
        var back = call(site.owner(), post(PPE + "/handovers"), giveBack(site, item, 2, "NO_LONGER_NEEDED", "RETURNED"), 201);
        assertEquals("PPE_HANDOVER_HAS_RETURNS", cancel(site, id(first), 409).path("reason").asText());
        call(site.owner(), post(PPE + "/returns/" + back.at("/returns/0/id").asText() + "/resolve"), Map.of("resolution", "RESTOCKED"), 204);
        assertEquals(2, balance(site, true));
        cancel(site, id(back), 200);
        assertEquals(0, balance(site, true));
        assertEquals(2, call(site.owner(), get(person(site)), null, 200).at("/heldItems/0/heldQuantity").asInt());
        var cancelled = cancel(site, id(first), 200);
        assertEquals("Lançado errado", cancelled.path("cancelReason").asText());
        cancel(site, id(first), 200);
        assertEquals(5, balance(site, false));
        assertEquals("PPE_HANDOVER_CANCELLED", call(site.owner(), post(PPE + "/handovers/" + id(first) + "/cancel"), Map.of("reason", "Outro"), 409).path("reason").asText());
        assertEquals("PPE_HANDOVER_CANCELLED", sign(site.owner(), id(first), "DRAWN", drawing(true), 409).path("reason").asText());
        assertEquals(0, call(site.owner(), get(person(site)), null, 200).path("heldItems").size());
        assertEquals(2, call(site.owner(), get(person(site) + "/handovers"), null, 200).path("totalItems").asInt());
        assertEquals("PPE_SHEET_EMPTY", call(site.owner(), get(person(site) + "/sheet/pdf"), null, 409).path("reason").asText());
        assertEquals("PPE_SHEET_EMPTY", call(site.owner(), get(person(site) + "/sheet/pdf").param("content", "COMPLETE"), null, 409).path("reason").asText());
        // Uma devolução cancelada antes da conferência sai da fila.
        var again = call(site.owner(), post(PPE + "/handovers"), delivery(site, 1), 201);
        var pending = call(site.owner(), post(PPE + "/handovers"), giveBack(site, again.at("/items/0/id").asText(), 1, "SIZE", "RETURNED"), 201);
        cancel(site, id(pending), 200);
        assertEquals(0, call(site.owner(), get(PPE + "/returns/awaiting-cleaning"), null, 200).path("totalItems").asInt());
        call(site.owner(), post(PPE + "/returns/" + pending.at("/returns/0/id").asText() + "/resolve"), Map.of("resolution", "RESTOCKED"), 409);
    }

    @Test
    void recordsWhatThePersonAlreadyHadWithoutTouchingStock() throws Exception {
        var site = site(4);
        var body = base(site, site.person(), "EMPLOYEE");
        body.remove("warehouseId");
        body.put("occurredOn", "2024-03-01");
        body.put("previousItems", List.of(Map.of("sizeId", site.size(), "quantity", 1, "caNumber", "CA-7", "manufacturerExpiresOn", TODAY.plusYears(1).toString())));
        var act = call(site.owner(), post(PPE + "/handovers"), body, 201);
        assertTrue(act.path("previous").asBoolean());
        assertEquals("2024-03-31", act.at("/items/0/replaceBy").asText());
        assertEquals(4, balance(site, false));
        var mixed = delivery(site, 1);
        mixed.put("previousItems", body.get("previousItems"));
        call(site.owner(), post(PPE + "/handovers"), mixed, 400);

        var back = call(site.owner(), post(PPE + "/handovers"), giveBack(site, act.at("/items/0/id").asText(), 1, "NO_LONGER_NEEDED", "RETURNED"), 201);
        call(site.owner(), post(PPE + "/returns/" + back.at("/returns/0/id").asText() + "/resolve"), Map.of("resolution", "RESTOCKED"), 204);
        var stock = call(site.owner(), get(PPE + "/stock").param("search", "CA-7"), null, 200);
        assertEquals(1, stock.path("totalItems").asInt());
        assertTrue(stock.at("/items/0/used").asBoolean());
    }

    @Test
    void refusesWhatCannotBeDelivered() throws Exception {
        var site = site(5);
        for (var change : List.<Map<String, Object>>of(Map.of("occurredOn", TODAY.plusDays(1).toString()), Map.of("occurredOn", TODAY.minusDays(1).toString()),
                Map.of("occurredOn", "0026-12-01"), Map.of("deliveries", List.of()))) {
            var body = delivery(site, 1);
            body.putAll(change);
            call(site.owner(), post(PPE + "/handovers"), body, 400);
        }
        var noWarehouse = delivery(site, 1);
        noWarehouse.remove("warehouseId");
        call(site.owner(), post(PPE + "/handovers"), noWarehouse, 400);
        assertEquals("PPE_STOCK_INSUFFICIENT", call(site.owner(), post(PPE + "/handovers"), delivery(site, 6), 409).path("reason").asText());

        // Lote vencido, CA vencido na compra e material comprado para outra obra.
        String expired = initial(site, Map.of("manufacturerExpiresOn", TODAY.minusDays(1).toString()));
        assertEquals("PPE_LOT_BLOCKED", call(site.owner(), post(PPE + "/handovers"), delivery(site, expired, null, 1), 409).path("reason").asText());
        String lateCa = buy(site, null, TODAY.minusDays(5));
        assertEquals("PPE_LOT_BLOCKED", call(site.owner(), post(PPE + "/handovers"), delivery(site, lateCa, null, 1), 409).path("reason").asText());
        UUID other = work(site.owner(), "Obra vizinha");
        String theirs = buy(site, other, TODAY.plusYears(1));
        var mismatch = call(site.owner(), post(PPE + "/handovers"), delivery(site, theirs, other, 1), 409);
        assertEquals("PPE_COST_WORK_MISMATCH", mismatch.path("reason").asText());
        assertTrue(mismatch.path("detail").asText().contains("Obra vizinha"));
        String mine = buy(site, site.work(), TODAY.plusYears(1));
        var act = call(site.owner(), post(PPE + "/handovers"), delivery(site, mine, site.work(), 1), 201);
        // Compra com entrega não pode mais ser cancelada, e o cancelamento da entrega devolve o saldo à mesma obra.
        cancel(site, id(act), 200);
        assertEquals(2, jdbc.queryForObject("select sum(quantity) from ppe_stock_movement where lot_id = ? and cost_work_id = ?", Integer.class, UUID.fromString(mine), site.work()));

        jdbc.update("update employee set active = false where id = ?", site.person());
        assertEquals("PPE_PERSON_INACTIVE", call(site.owner(), post(PPE + "/handovers"), delivery(site, 1), 409).path("reason").asText());
    }

    @Test
    void neverDeliversTheLastPieceTwiceNorReturnsTheSamePieceTwice() throws Exception {
        var site = site(1);
        assertEquals(List.of(201, 409, 409, 409), together(4, index -> code(site.owner(), post(PPE + "/handovers"), delivery(site, 1))).stream().sorted().toList());
        assertEquals(0, balance(site, false));
        String item = call(site.owner(), get(person(site)), null, 200).at("/heldItems/0/id").asText();
        assertEquals(List.of(201, 409, 409, 409), together(4, index -> code(site.owner(), post(PPE + "/handovers"), giveBack(site, item, 1, "WEAR", "RETURNED")))
                .stream().sorted().toList());
        String returned = call(site.owner(), get(PPE + "/returns/awaiting-cleaning"), null, 200).at("/items/0/id").asText();
        assertEquals(List.of(204, 204, 204, 204), together(4, index -> code(site.owner(), post(PPE + "/returns/" + returned + "/resolve"), Map.of("resolution", "RESTOCKED"))));
        assertEquals(1, balance(site, true));
        var same = delivery(site, 1);
        same.put("deliveries", List.of(Map.of("lotId", site.lot(), "used", true, "quantity", 1)));
        assertEquals(List.of(200, 200, 200, 201), together(4, index -> code(site.owner(), post(PPE + "/handovers"), same)).stream().sorted().toList());

        // Cancelar a entrega e devolver o item ao mesmo tempo: só um dos dois vale.
        var held = call(site.owner(), get(person(site)), null, 200).at("/heldItems/0");
        var results = together(2, index -> index == 0
                ? code(site.owner(), post(PPE + "/handovers/" + held.path("handoverId").asText() + "/cancel"), Map.of("reason", "Erro"))
                : code(site.owner(), post(PPE + "/handovers"), giveBack(site, id(held), 1, "WEAR", "DISCARDED")));
        assertEquals(1, results.stream().filter(status -> status < 300).count(), results.toString());
    }

    @Test
    void protectsHistoryInTheDatabase() throws Exception {
        var site = site(3);
        var act = call(site.owner(), post(PPE + "/handovers"), delivery(site, 1), 201);
        sign(site.owner(), id(act), "DRAWN", drawing(true), 200);
        UUID handover = UUID.fromString(id(act));
        UUID item = UUID.fromString(act.at("/items/0/id").asText());
        for (String sql : List.of("update ppe_handover set occurred_on = occurred_on - 1 where id = ?", "delete from ppe_signature where handover_id = ?",
                "update ppe_handover_item set quantity = 2 where handover_id = ?", "delete from ppe_handover_item where handover_id = ?")) {
            assertThrows(DataAccessException.class, () -> jdbc.update(sql, handover), sql);
        }
        assertThrows(DataAccessException.class, () -> jdbc.update("insert into ppe_handover_return(id, company_id, handover_id, item_id, quantity, reason, destination) "
                + "values (gen_random_uuid(), ?, ?, ?, 2, 'WEAR', 'DISCARDED')", site.owner().company(), handover, item));
    }

    // ---------- Assinatura e PDF ----------

    @Test
    void signsOnceOnScreenAndLetsPaperBeReplaced() throws Exception {
        var site = site(5);
        String drawn = id(call(site.owner(), post(PPE + "/handovers"), delivery(site, 1), 201));
        sign(site.owner(), drawn, "DRAWN", drawing(false), 400);
        sign(site.owner(), drawn, "DRAWN", "nada".getBytes(), 400);
        sign(site.owner(), drawn, "PAPER", "%PDF-quebrado".getBytes(), 400);
        assertEquals(1, call(site.owner(), get(PPE + "/people").param("pendingSignature", "true"), null, 200).path("totalItems").asInt());
        byte[] ink = drawing(true);
        assertEquals("DRAWN", sign(site.owner(), drawn, "DRAWN", ink, 200).path("signatureMethod").asText());
        sign(site.owner(), drawn, "DRAWN", ink, 200);
        assertEquals("PPE_ALREADY_SIGNED", sign(site.owner(), drawn, "PAPER", photo(), 409).path("reason").asText());
        assertEquals(1, count("ppe_signature", site.owner()));
        assertEquals(0, call(site.owner(), get(PPE + "/people").param("pendingSignature", "true"), null, 200).path("totalItems").asInt());
        var file = mvc.perform(prepare(site.owner(), get(PPE + "/handovers/" + drawn + "/signature"), null)).andReturn().getResponse();
        assertArrayEquals(ink, file.getContentAsByteArray());
        assertEquals("no-store", file.getHeader("Cache-Control"));

        String paper = id(call(site.owner(), post(PPE + "/handovers"), delivery(site, 1), 201));
        call(site.owner(), get(PPE + "/handovers/" + paper + "/signature"), null, 404);
        byte[] receipt = pdf(site.owner(), PPE + "/handovers/" + paper + "/receipt/pdf");
        assertTrue(text(receipt).contains("Assinatura pendente"));
        sign(site.owner(), paper, "PAPER", receipt, 200);
        assertEquals("image/jpeg", sign(site.owner(), paper, "PAPER", photo(), 200).path("signatureContentType").asText());
        assertEquals(3, count("ppe_signature", site.owner()));
        assertEquals(0, jdbc.queryForObject("select count(*) from audit_event where company_id = ? and (after_data::text like '%base64%' or metadata::text like '%sha%')",
                Integer.class, site.owner().company()));
    }

    @Test
    void sheetShowsDeliveriesAndLeavesPrivateDataOut() throws Exception {
        var site = site(20);
        jdbc.update("update employee set document_type = 'CPF', document_number = '52998224725', compensation_amount = 4321.09, compensation_frequency = 'MONTHLY' where id = ?", site.person());
        var act = call(site.owner(), post(PPE + "/handovers"), delivery(site, 2), 201);
        sign(site.owner(), id(act), "DRAWN", drawing(true), 200);
        var exchange = delivery(site, 1);
        exchange.put("returns", List.of(back(act.at("/items/0/id").asText(), 1, "WEAR", "DISCARDED")));
        call(site.owner(), post(PPE + "/handovers"), exchange, 201);
        var wrong = call(site.owner(), post(PPE + "/handovers"), delivery(site, 7), 201);
        cancel(site, id(wrong), 200);

        jdbc.update("update employee set employment_start_date = date '2025-03-10' where id = ?", site.person());
        byte[] bytes = pdf(site.owner(), person(site) + "/sheet/pdf?content=COMPLETE");
        String text = text(bytes);
        for (String expected : List.of("Ficha de fornecimento de EPI", "Ficha completa", "10/03/2025", "art. 158", "José da Conceição", "MAT-1", "Soldador", "Obra teste", "Luva", "CA-100", "2 pares",
                "desgaste, descartado", "Assinada na tela em", "Assinatura pendente")) {
            assertTrue(text.contains(expected), expected + "\n" + text);
        }
        for (String forbidden : List.of("52998224725", "529.982.247-25", "4321", "4.321", "7 pares", "R$")) assertFalse(text.contains(forbidden), forbidden);
        String output = System.getenv("PPE_SHEET_OUTPUT");
        if (output != null) Files.write(Path.of(output), bytes);

        // A ficha de uso diário traz só o que está com a pessoa, com a quantidade de hoje.
        byte[] today = pdf(site.owner(), person(site) + "/sheet/pdf");
        String current = text(today);
        for (String expected : List.of("Só os EPIs em uso hoje", "(recebeu 2)", "Assinada na tela em", "Assinatura pendente", "Local de trabalho")) assertTrue(current.contains(expected), expected + "\n" + current);
        for (String forbidden : List.of("Devolução", "desgaste", "descartado", "2 pares", "7 pares", "52998224725", "salário")) assertFalse(current.contains(forbidden), forbidden);
        if (output != null) Files.write(Path.of(output.replace(".pdf", "-atual.pdf")), today);
        call(site.owner(), get(person(site) + "/sheet/pdf").param("from", TODAY.toString()).param("through", TODAY.toString()), null, 400);

        // Obra inteira: uma página por pessoa; quem não tem EPI fica de fora; período usa a lotação da época.
        UUID second = employee(site.owner(), "Maria de Souza", site.work(), TODAY.minusDays(40), null);
        employee(site.owner(), "Sem EPI nenhum", site.work(), TODAY.minusDays(40), null);
        var other = base(site, second, "EMPLOYEE");
        other.put("deliveries", List.of(Map.of("lotId", site.lot(), "quantity", 1)));
        call(site.owner(), post(PPE + "/handovers"), other, 201);
        byte[] all = pdf(site.owner(), PPE + "/works/" + site.work() + "/sheets/pdf");
        try (var document = Loader.loadPDF(all)) { assertEquals(2, document.getNumberOfPages()); }
        assertFalse(text(all).contains("Sem EPI nenhum"));
        jdbc.update("update work_assignment set ended_on = ? where employee_id = ?", TODAY.minusDays(1), second);
        assertFalse(text(pdf(site.owner(), PPE + "/works/" + site.work() + "/sheets/pdf")).contains("Maria"));
        assertTrue(text(pdf(site.owner(), PPE + "/works/" + site.work() + "/sheets/pdf?content=COMPLETE&from=" + TODAY.minusDays(10) + "&through=" + TODAY)).contains("Maria"));
        call(site.owner(), get(person(site) + "/sheet/pdf").param("content", "COMPLETE").param("from", TODAY.toString()), null, 400);
        call(site.owner(), get(person(site) + "/sheet/pdf").param("content", "COMPLETE").param("from", "2020-01-01").param("through", "2020-02-01"), null, 409);
        assertEquals(5, jdbc.queryForObject("select count(*) from audit_event where company_id = ? and action = 'EXPORT'", Integer.class, site.owner().company()));
    }

    @Test
    void longSheetContinuesOnTheNextPage() throws Exception {
        var site = site(500);
        String name = "Luva de proteção com nome bem comprido para testar a quebra de linha na coluna da ficha 日本";
        String size = call(site.owner(), post(PPE + "/items"), itemBody(name), 201).at("/sizes/0/id").asText();
        var lots = new ArrayList<Map<String, Object>>();
        for (int index = 0; index < 45; index++) lots.add(Map.of("lotId", initial(site, size, Map.of()), "quantity", 1));
        var big = base(site, site.person(), "EMPLOYEE");
        big.put("deliveries", lots);
        call(site.owner(), post(PPE + "/handovers"), big, 201);
        for (int index = 0; index < 12; index++) call(site.owner(), post(PPE + "/handovers"), delivery(site, 1), 201);
        byte[] bytes = pdf(site.owner(), person(site) + "/sheet/pdf");
        try (var document = Loader.loadPDF(bytes)) { assertTrue(document.getNumberOfPages() >= 4); }
        assertTrue(text(bytes).contains("(continuação)"));
        assertEquals(45, text(bytes).split("Luva de proteção", -1).length - 1);
        // A primeira página já traz itens, e cada página tem a assinatura ao lado deles.
        try (var document = Loader.loadPDF(bytes)) {
            for (int page = 1; page <= document.getNumberOfPages(); page++) {
                var stripper = new org.apache.pdfbox.text.PDFTextStripper();
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                String content = stripper.getText(document);
                assertTrue(content.contains("Luva") && content.contains("Assinatura pendente"), "página " + page);
            }
        }
        String output = System.getenv("PPE_SHEET_OUTPUT");
        if (output != null) Files.write(Path.of(output.replace(".pdf", "-longa.pdf")), bytes);
    }

    // ---------- Pessoas de fora, foto e acesso ----------

    @Test
    void keepsOptionalExternalPeopleAndItemPhoto() throws Exception {
        var site = site(5);
        var created = call(site.owner(), post(PPE + "/external-people"), Map.of("name", " Diarista ", "jobTitle", "Ajudante", "employerName", "Terceira Ltda",
                "workId", site.work()), 201);
        assertEquals("Diarista", created.path("name").asText());
        var body = base(site, UUID.fromString(id(created)), "EXTERNAL");
        body.put("deliveries", List.of(Map.of("lotId", site.lot(), "quantity", 1)));
        call(site.owner(), post(PPE + "/handovers"), body, 201);
        assertTrue(text(pdf(site.owner(), PPE + "/people/EXTERNAL/" + id(created) + "/sheet/pdf")).contains("Terceira Ltda"));
        var update = new HashMap<String, Object>(Map.of("expectedVersion", 0, "name", "Diarista", "employerName", "Terceira Ltda", "active", false));
        var changed = call(site.owner(), put(PPE + "/external-people/" + id(created)), update, 200);
        assertFalse(changed.path("active").asBoolean());
        assertFalse(text(pdf(site.owner(), PPE + "/people/EXTERNAL/" + id(created) + "/sheet/pdf")).contains("CLT"));
        assertEquals("PPE_VERSION_CONFLICT", call(site.owner(), put(PPE + "/external-people/" + id(created)), update, 409).path("reason").asText());
        // Inativo, mas ainda com EPI: continua na lista até devolver.
        assertEquals(1, call(site.owner(), get(PPE + "/people").param("search", "terceira"), null, 200).path("totalItems").asInt());

        String item = call(site.owner(), get(PPE + "/items"), null, 200).at("/items/0/id").asText();
        call(site.owner(), get(PPE + "/items/" + item + "/photo"), null, 404);
        var upload = multipart(HttpMethod.PUT, PPE + "/items/" + item + "/photo").file(new MockMultipartFile("file", "luva.jpg", "image/jpeg", photo()));
        String photo = call(site.owner(), upload, null, 200).path("photoId").asText();
        assertEquals(photo, call(site.owner(), get(PPE + "/items"), null, 200).at("/items/0/photoId").asText());
        call(site.owner(), multipart(HttpMethod.PUT, PPE + "/items/" + item + "/photo").file(new MockMultipartFile("file", "x.jpg", "image/jpeg", "oi".getBytes())), null, 400);
        assertArrayEquals(photo(), mvc.perform(prepare(site.owner(), get(PPE + "/items/" + item + "/photo"), null)).andReturn().getResponse().getContentAsByteArray());
        call(site.owner(), get(PPE + "/items/" + item + "/photo"), null, 200, false);
        call(site.owner(), delete(PPE + "/items/" + item + "/photo"), null, 204);
        assertTrue(call(site.owner(), get(PPE + "/items"), null, 200).at("/items/0/photoId").isNull());
    }

    @Test
    void isolatesCompaniesWorksAndPermissions() throws Exception {
        var site = site(9);
        var act = call(site.owner(), post(PPE + "/handovers"), delivery(site, 1), 201);
        sign(site.owner(), id(act), "DRAWN", drawing(true), 200);
        UUID other = work(site.owner(), "Obra proibida");
        UUID hidden = employee(site.owner(), "Pessoa de outra obra", other, TODAY.minusDays(3), null);
        var hiddenAct = base(site, hidden, "EMPLOYEE");
        hiddenAct.put("workId", other);
        hiddenAct.put("deliveries", List.of(Map.of("lotId", site.lot(), "quantity", 1)));
        var secret = call(site.owner(), post(PPE + "/handovers"), hiddenAct, 201);

        var stranger = owner();
        for (String path : List.of(person(site), person(site) + "/handovers", PPE + "/handovers/" + id(act), PPE + "/handovers/" + id(act) + "/signature",
                PPE + "/handovers/" + id(act) + "/receipt/pdf", person(site) + "/sheet/pdf", PPE + "/works/" + site.work() + "/sheets/pdf")) {
            call(stranger, get(path), null, 404);
        }
        assertEquals(0, call(stranger, get(PPE + "/people"), null, 200).path("totalItems").asInt());
        call(stranger, post(PPE + "/handovers"), delivery(site, 1), 404);
        call(stranger, post(PPE + "/handovers/" + id(act) + "/cancel"), Map.of("reason", "x"), 404);
        sign(stranger, id(act), "DRAWN", drawing(true), 404);

        // Encarregado: só a obra liberada, com almoxarifado dela.
        var foreman = actor(site.owner().company(), List.of(READ, DELIVER_PPE, EXPORT));
        assertEquals(0, call(foreman, get(PPE + "/people"), null, 200).path("totalItems").asInt());
        jdbc.update("insert into work_access_grant (id, company_id, work_id, user_id, operation, starts_at, granted_by_user_id, granted_at) values (gen_random_uuid(), ?, ?, ?, 'READ', now() - interval '1 day', ?, now())",
                site.owner().company(), site.work(), foreman.user(), site.owner().user());
        assertEquals(1, call(foreman, get(PPE + "/people"), null, 200).path("totalItems").asInt());
        call(foreman, get(PPE + "/people/EMPLOYEE/" + hidden), null, 404);
        call(foreman, get(PPE + "/handovers/" + id(secret)), null, 404);
        call(foreman, post(PPE + "/handovers/" + id(secret) + "/cancel"), Map.of("reason", "x"), 404);
        call(foreman, get(PPE + "/works/" + other + "/sheets/pdf"), null, 404);
        call(foreman, post(PPE + "/handovers"), delivery(site, 1), 201);
        var noWork = delivery(site, 1);
        noWork.remove("workId");
        call(foreman, post(PPE + "/handovers"), noWork, 400);
        var wrongWork = delivery(site, 1);
        wrongWork.put("workId", other);
        call(foreman, post(PPE + "/handovers"), wrongWork, 400);
        call(foreman, post(PPE + "/external-people"), Map.of("name", "Sem obra"), 400);
        assertTrue(text(pdf(foreman, person(site) + "/sheet/pdf")).contains("José"));

        var reader = actor(site.owner().company(), List.of(READ, ACCESS_ALL_WAREHOUSES));
        assertEquals(2, call(reader, get(PPE + "/people"), null, 200).path("totalItems").asInt());
        call(reader, post(PPE + "/handovers"), delivery(site, 1), 403);
        call(reader, post(PPE + "/handovers/" + id(act) + "/cancel"), Map.of("reason", "x"), 403);
        sign(reader, id(act), "PAPER", photo(), 403);
        call(reader, get(PPE + "/handovers/" + id(act) + "/signature"), null, 403);
        call(reader, get(person(site) + "/sheet/pdf"), null, 403);
        call(actor(site.owner().company(), List.of()), get(PPE + "/people"), null, 403);
        String people = call(reader, get(PPE + "/people"), null, 200).toString().toLowerCase(java.util.Locale.ROOT);
        for (String forbidden : List.of("document", "compensation", "birth", "52998224725")) assertFalse(people.contains(forbidden), forbidden);
    }

    // ---------- Apoio ----------

    interface Attempt { int run(int index) throws Exception; }

    private List<Integer> together(int total, Attempt attempt) throws Exception {
        var gate = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(total)) {
            var futures = new ArrayList<java.util.concurrent.Future<Integer>>();
            for (int index = 0; index < total; index++) {
                int current = index;
                futures.add(pool.submit(() -> { gate.await(); return attempt.run(current); }));
            }
            gate.countDown();
            var results = new ArrayList<Integer>();
            for (var future : futures) results.add(future.get());
            return results;
        }
    }

    private Site site(int quantity) throws Exception {
        var owner = owner();
        UUID work = work(owner, "Obra teste");
        String warehouse = id(call(owner, post(PPE + "/warehouses"), Map.of("name", "Obra", "workId", work), 201));
        String size = call(owner, post(PPE + "/items"), itemBody("Luva"), 201).at("/sizes/0/id").asText();
        UUID person = employee(owner, "José da Conceição", work, TODAY.minusDays(60), null);
        var bare = new Site(owner, work, warehouse, size, null, person);
        return new Site(owner, work, warehouse, size, initial(bare, size, Map.of("quantity", quantity)), person);
    }

    private static Map<String, Object> itemBody(String name) {
        return Map.of("name", name, "kind", "UPPER_LIMBS", "deliveryUnit", "PAIR", "hasCa", true, "mustReturn", true, "replacementDays", 30,
                "sizes", List.of(Map.of("label", "M")));
    }

    private String initial(Site site, Map<String, Object> extra) throws Exception { return initial(site, site.size(), extra); }

    private String initial(Site site, String size, Map<String, Object> extra) throws Exception {
        UUID operation = UUID.randomUUID();
        var line = new HashMap<String, Object>(Map.of("sizeId", size, "quantity", 5, "caNumber", "CA-100"));
        line.putAll(extra);
        call(site.owner(), post(PPE + "/warehouses/" + site.warehouse() + "/initial-counts"), Map.of("operationId", operation, "lines", List.of(line)), 204);
        return jdbc.queryForObject("select lot_id::text from ppe_stock_movement where operation_id = ?", String.class, operation);
    }

    private String buy(Site site, UUID costWork, LocalDate caExpires) throws Exception {
        var body = new HashMap<String, Object>(Map.of("operationId", UUID.randomUUID(), "warehouseId", site.warehouse(), "supplierName", "Loja fictícia",
                "boughtOn", TODAY.toString(), "boughtBy", "Pessoa fictícia", "freightAmount", "0.00", "discountAmount", "0.00",
                "lines", List.of(Map.of("sizeId", site.size(), "quantity", 2, "amount", "10.00", "caNumber", "CA-200", "caExpiresOn", caExpires.toString()))));
        if (costWork != null) body.put("costWorkId", costWork);
        return jdbc.queryForObject("select id::text from ppe_lot where purchase_id = ?", String.class,
                UUID.fromString(id(call(site.owner(), post(PPE + "/purchases"), body, 201))));
    }

    private Map<String, Object> base(Site site, UUID person, String type) {
        return new LinkedHashMap<>(Map.of("operationId", UUID.randomUUID(), "personType", type, "personId", person, "warehouseId", site.warehouse(),
                "workId", site.work(), "occurredOn", TODAY.toString()));
    }

    private Map<String, Object> delivery(Site site, int quantity) { return delivery(site, site.lot(), null, quantity); }

    private Map<String, Object> delivery(Site site, String lot, UUID costWork, int quantity) {
        var body = base(site, site.person(), "EMPLOYEE");
        var line = new HashMap<String, Object>(Map.of("lotId", lot, "quantity", quantity));
        if (costWork != null) line.put("costWorkId", costWork);
        body.put("deliveries", List.of(line));
        return body;
    }

    private static Map<String, Object> renewed(Map<String, Object> body) {
        var copy = new LinkedHashMap<>(body);
        copy.put("operationId", UUID.randomUUID());
        return copy;
    }

    private static Map<String, Object> back(String item, int quantity, String reason, String destination) {
        return Map.of("itemId", item, "quantity", quantity, "reason", reason, "destination", destination);
    }

    private Map<String, Object> giveBack(Site site, String item, int quantity, String reason, String destination) {
        var body = base(site, site.person(), "EMPLOYEE");
        body.put("returns", List.of(back(item, quantity, reason, destination)));
        return body;
    }

    private JsonNode cancel(Site site, String handover, int expected) throws Exception {
        return call(site.owner(), post(PPE + "/handovers/" + handover + "/cancel"), Map.of("reason", "Lançado errado"), expected);
    }

    private JsonNode sign(Actor actor, String handover, String method, byte[] content, int expected) throws Exception {
        return call(actor, multipart(PPE + "/handovers/" + handover + "/signature").file(new MockMultipartFile("file", "assinatura", null, content))
                .param("method", method), null, expected);
    }

    private static String person(Site site) { return PPE + "/people/EMPLOYEE/" + site.person(); }

    private int balance(Site site, boolean used) {
        return jdbc.queryForObject("select coalesce(sum(quantity), 0) from ppe_stock_movement where lot_id = ? and used = ?", Integer.class, UUID.fromString(site.lot()), used);
    }

    private static byte[] drawing(boolean ink) throws Exception {
        var image = new BufferedImage(600, 200, BufferedImage.TYPE_INT_ARGB);
        if (ink) {
            var graphics = image.createGraphics();
            graphics.setColor(Color.BLACK);
            graphics.setStroke(new BasicStroke(4));
            graphics.drawLine(40, 150, 300, 40);
            graphics.drawLine(300, 40, 560, 160);
            graphics.dispose();
        }
        return encoded(image, "png");
    }

    private static byte[] photo() throws Exception { return encoded(new BufferedImage(80, 60, BufferedImage.TYPE_INT_RGB), "jpg"); }

    private static byte[] encoded(BufferedImage image, String format) throws Exception {
        var output = new ByteArrayOutputStream();
        ImageIO.write(image, format, output);
        return output.toByteArray();
    }

    private byte[] pdf(Actor actor, String path) throws Exception {
        var response = mvc.perform(prepare(actor, get(path), null)).andReturn().getResponse();
        assertEquals(200, response.getStatus(), response.getContentAsString());
        assertEquals("application/pdf", response.getContentType());
        assertEquals("no-store", response.getHeader("Cache-Control"));
        assertTrue(response.getHeader("Content-Disposition").startsWith("attachment"));
        return response.getContentAsByteArray();
    }

    private static String text(byte[] pdf) throws Exception {
        try (var document = Loader.loadPDF(pdf)) { return new PDFTextStripper().getText(document); }
    }

    private int count(String table, Actor actor) { return jdbc.queryForObject("select count(*) from " + table + " where company_id = ?", Integer.class, actor.company()); }

    private static String id(JsonNode node) { return node.path("id").asText(); }

    private UUID work(Actor actor, String name) {
        var customer = customers.findByCompanyIdAndDocument(actor.company(), "12345678000195")
                .orElseGet(() -> customers.save(FinalCustomer.create(actor.company(), FinalCustomerType.LEGAL, "Cliente fictício", "12345678000195")));
        return works.save(Work.create(actor.company(), customer.getId(), name, "OB-1", WorkExecutionLocationType.FINAL_CUSTOMER_LOCATION, null,
                WorkStatus.ACTIVE, null, null, null)).getId();
    }

    private Actor owner() {
        String suffix = UUID.randomUUID().toString();
        var company = companies.save(Company.create("Empresa " + suffix, null, Long.toUnsignedString(UUID.randomUUID().getLeastSignificantBits()),
                suffix + "@example.com", null, null, null));
        return actor(company.getId(), List.of(ALL));
    }

    private Actor actor(UUID company, List<AccessAction> actions) {
        var user = User.create(UUID.randomUUID() + "@example.com", UserType.COMPANY);
        user.activate("hash-de-teste", Instant.now());
        user = users.save(user);
        memberships.save(CompanyUser.create(user.getId(), company));
        var role = roles.save(Role.create(company, "Perfil " + UUID.randomUUID(), null));
        actions.forEach(action -> rolePermissions.save(RolePermission.create(role.getId(),
                permissions.findByModuleAndAction(AccessModule.PPE, action).orElseThrow().getId())));
        userRoles.save(UserRole.create(user.getId(), role.getId(), company));
        return new Actor(company, user.getId());
    }

    private JsonNode call(Actor actor, AbstractMockHttpServletRequestBuilder<?> request, Object body, int expected) throws Exception {
        return call(actor, request, body, expected, true);
    }

    private JsonNode call(Actor actor, AbstractMockHttpServletRequestBuilder<?> request, Object body, int expected, boolean parse) throws Exception {
        var response = mvc.perform(prepare(actor, request, body)).andReturn().getResponse();
        String content = response.getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(expected, response.getStatus(), content);
        return json.readTree(!parse || content.isBlank() ? "{}" : content);
    }

    private int code(Actor actor, AbstractMockHttpServletRequestBuilder<?> request, Object body) throws Exception {
        return mvc.perform(prepare(actor, request, body)).andReturn().getResponse().getStatus();
    }

    private AbstractMockHttpServletRequestBuilder<?> prepare(Actor actor, AbstractMockHttpServletRequestBuilder<?> request, Object body) {
        request.with(jwt().jwt(token -> token.subject(actor.user().toString())));
        if (body != null) request.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
        return request;
    }

    private UUID employee(Actor owner, String name, UUID work, LocalDate from, LocalDate until) {
        UUID id = UUID.randomUUID(), employment = UUID.randomUUID();
        jdbc.update("insert into employee(id, company_id, full_name, registration_number, job_title) values (?, ?, ?, ?, 'Soldador')", id, owner.company(), name,
                name.startsWith("José") ? "MAT-1" : null);
        jdbc.update("insert into employee_employment(id, company_id, employee_id, started_on, recorded_by_user_id, recorded_at) values (?, ?, ?, ?, ?, now())",
                employment, owner.company(), id, from, owner.user());
        jdbc.update("insert into work_assignment(id, company_id, work_id, employee_id, employment_id, started_on, ended_on, recorded_by_user_id, recorded_at) values (?, ?, ?, ?, ?, ?, ?, ?, now())",
                UUID.randomUUID(), owner.company(), work, id, employment, from, until, owner.user());
        return id;
    }
}
