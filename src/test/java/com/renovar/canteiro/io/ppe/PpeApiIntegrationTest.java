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
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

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
import static com.renovar.canteiro.io.access.domain.AccessAction.APPROVE;
import static com.renovar.canteiro.io.access.domain.AccessAction.CANCEL_DIRECT;
import static com.renovar.canteiro.io.access.domain.AccessAction.CREATE_DIRECT;
import static com.renovar.canteiro.io.access.domain.AccessAction.MANAGE_PPE_CATALOG;
import static com.renovar.canteiro.io.access.domain.AccessAction.MANAGE_PPE_PURCHASES;
import static com.renovar.canteiro.io.access.domain.AccessAction.READ;
import static com.renovar.canteiro.io.access.domain.AccessAction.REJECT;
import static com.renovar.canteiro.io.access.domain.AccessAction.REQUEST_CANCEL;
import static com.renovar.canteiro.io.access.domain.AccessAction.REQUEST_CREATE;
import static com.renovar.canteiro.io.access.domain.AccessAction.UPDATE_DIRECT;
import static com.renovar.canteiro.io.access.domain.AccessAction.VIEW_PPE_COSTS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
class PpeApiIntegrationTest extends AbstractPostgresIntegrationTest {
    private static final String PPE = "/api/v1/company/ppe";
    private static final String PAYABLES = "/api/v1/company/payables";
    private static final AccessAction[] ALL_PPE = {READ, MANAGE_PPE_CATALOG, MANAGE_PPE_PURCHASES, ADJUST_PPE_STOCK, VIEW_PPE_COSTS, ACCESS_ALL_WAREHOUSES};
    private static final AccessAction[] ALL_PAYABLES = {READ, CREATE_DIRECT, UPDATE_DIRECT, CANCEL_DIRECT};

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

    // ---------- Almoxarifado e cadastro ----------

    @Test
    void keepsWarehousesAndItemsCoherentThroughTheirLife() throws Exception {
        var owner = owner();
        var work = work(owner);
        var depot = call(owner, post(PPE + "/warehouses"), Map.of("name", " Central "), 201);
        assertEquals("Central", depot.path("name").asText());
        assertEquals("PPE_NAME_TAKEN", call(owner, post(PPE + "/warehouses"), Map.of("name", "central"), 409).path("reason").asText());
        var site = call(owner, post(PPE + "/warehouses"), Map.of("name", "Obra", "workId", work), 201);
        assertEquals("Obra teste", site.path("workName").asText());
        call(owner, post(PPE + "/warehouses"), Map.of("name", "Fora", "workId", work(owner())), 400);

        var boot = item(owner, "Bota", true, "41", "42");
        assertEquals(2, boot.path("sizes").size());
        var glove = item(owner, "Luva", true);
        assertEquals(1, glove.path("sizes").size());
        assertTrue(glove.at("/sizes/0/label").isNull());
        assertEquals(400, code(owner, post(PPE + "/items"), itemBody("Repetido", true, "M", " m ")));

        String warehouse = depot.path("id").asText();
        initialCount(owner, warehouse, line(size(boot, 0), 5), 204);
        var body = itemBody("Bota", true, "42");
        body.put("sizes", List.of(Map.of("id", size(boot, 1), "label", "42")));
        body.put("expectedVersion", 0);
        body.put("active", true);
        assertEquals("PPE_SIZE_HAS_STOCK", call(owner, put(PPE + "/items/" + id(boot)), body, 409).path("reason").asText());
        body.put("sizes", List.of(Map.of("id", size(boot, 0), "label", "41"), Map.of("label", "43")));
        var updated = call(owner, put(PPE + "/items/" + id(boot)), body, 200);
        assertEquals(1, updated.path("version").asInt());
        assertEquals(List.of("41", "43", "42"), labels(updated));
        assertFalse(updated.at("/sizes/2/active").asBoolean());
        assertEquals("PPE_VERSION_CONFLICT", call(owner, put(PPE + "/items/" + id(boot)), body, 409).path("reason").asText());
        body.put("expectedVersion", 1);
        body.put("hasCa", false);
        assertEquals("PPE_ITEM_IN_USE", call(owner, put(PPE + "/items/" + id(boot)), body, 409).path("reason").asText());
        body.put("hasCa", true);
        body.put("active", false);
        assertEquals("PPE_ITEM_HAS_STOCK", call(owner, put(PPE + "/items/" + id(boot)), body, 409).path("reason").asText());
        // Voltar com o 42 reativa o mesmo tamanho.
        body.put("active", true);
        body.put("sizes", List.of(Map.of("id", size(boot, 0), "label", "41"), Map.of("label", "42")));
        assertEquals(size(boot, 1), call(owner, put(PPE + "/items/" + id(boot)), body, 200).at("/sizes/1/id").asText());

        var move = new HashMap<String, Object>(Map.of("expectedVersion", 0, "name", "Central", "workId", work, "active", true));
        assertEquals("WAREHOUSE_IN_USE", call(owner, put(PPE + "/warehouses/" + warehouse), move, 409).path("reason").asText());
        move.put("workId", null);
        move.put("active", false);
        assertEquals("WAREHOUSE_HAS_STOCK", call(owner, put(PPE + "/warehouses/" + warehouse), move, 409).path("reason").asText());
        call(owner, put(PPE + "/warehouses/" + id(site)), Map.of("expectedVersion", 0, "name", "Obra", "workId", work, "active", false), 200);
        assertEquals("WAREHOUSE_INACTIVE", initialCount(owner, id(site), line(size(glove, 0), 1), 409).path("reason").asText());

        call(owner, put(PPE + "/items/" + id(boot) + "/minimum-stock"), Map.of("warehouseId", warehouse, "minimumQuantity", 6), 200);
        var low = call(owner, get(PPE + "/stock/below-minimum"), null, 200);
        assertEquals(5, low.at("/0/quantity").asInt());
        assertEquals(6, low.at("/0/minimumQuantity").asInt());
        call(owner, put(PPE + "/items/" + id(boot) + "/minimum-stock"), new HashMap<>(Map.of("warehouseId", warehouse)), 200);
        assertEquals(0, call(owner, get(PPE + "/stock/below-minimum"), null, 200).size());
        String audit = jdbc.queryForObject("select string_agg(entity_type || ':' || action || ':' || entity_display_name, ',') from audit_event where company_id = ? and module = 'PPE'",
                String.class, owner.company());
        assertTrue(audit.contains("Warehouse:CREATE:Almoxarifado"), audit);
        assertTrue(audit.contains("PpeItem:UPDATE:Cadastro de EPI"), audit);
        String history = call(actor(owner.company(), Map.of(AccessModule.AUDIT, List.of(AccessAction.READ))), get("/api/v1/company/audit-events").param("size", "50"), null, 200).toString();
        assertTrue(history.contains("\"Almoxarifado Central\""), history);
        assertTrue(history.contains("\"EPI " + boot.path("name").asText() + "\""), history);
    }

    @Test
    void refusesTwoDigitYearsInEveryDate() throws Exception {
        var owner = owner();
        String warehouse = warehouse(owner, null), size = size(item(owner, "Bota", true), 0), typo = "0026-12-20";
        var bought = purchase(warehouse, buy(size, 1, "10.00"));
        bought.put("boughtOn", typo);
        var certificate = new HashMap<>(buy(size, 1, "10.00"));
        certificate.put("caExpiresOn", typo);
        var maker = new HashMap<>(buy(size, 1, "10.00"));
        maker.put("manufacturerExpiresOn", typo);
        var due = purchase(warehouse, buy(size, 1, "10.00"));
        due.put("payment", Map.of("mode", "TO_PAY", "installments", List.of(Map.of("dueOn", typo, "amount", "10.00"))));
        var settled = purchase(warehouse, buy(size, 1, "10.00"));
        settled.put("payment", Map.of("mode", "PAID", "paidOn", typo, "paymentMethod", "PIX"));
        for (var body : List.of(bought, purchase(warehouse, certificate), purchase(warehouse, maker), due, settled)) {
            assertTrue(call(owner, post(PPE + "/purchases"), body, 400).path("detail").asText().startsWith("Confira o ano"));
        }
        assertEquals(0, count("ppe_purchase", owner));
        assertEquals(0, count("payable", owner));
    }

    // ---------- Estoque ----------

    @Test
    void initialCountHasNoValueAndCountsNeedReasonFreshBalanceAndNeverGoNegative() throws Exception {
        var owner = owner();
        String warehouse = warehouse(owner, null);
        var glove = item(owner, "Luva", true);
        var uniform = item(owner, "Camisa", false);
        assertEquals(400, code(owner, post(PPE + "/warehouses/" + warehouse + "/initial-counts"),
                Map.of("operationId", UUID.randomUUID(), "lines", List.of(Map.of("sizeId", size(glove, 0), "quantity", 1)))));
        assertEquals(400, code(owner, post(PPE + "/warehouses/" + warehouse + "/initial-counts"),
                Map.of("operationId", UUID.randomUUID(), "lines", List.of(Map.of("sizeId", size(uniform, 0), "quantity", 1, "caNumber", "1")))));
        var body = Map.of("operationId", UUID.randomUUID(), "lines", List.of(line(size(glove, 0), 10)));
        call(owner, post(PPE + "/warehouses/" + warehouse + "/initial-counts"), body, 204);
        call(owner, post(PPE + "/warehouses/" + warehouse + "/initial-counts"), body, 204);
        var row = call(owner, get(PPE + "/stock"), null, 200);
        assertEquals(1, row.path("totalItems").asInt());
        assertEquals(10, row.at("/items/0/quantity").asInt());
        assertFalse(row.at("/items/0/hasValue").asBoolean());
        assertTrue(row.at("/items/0/amount").isNull());
        var other = Map.of("operationId", body.get("operationId"), "lines", List.of(line(size(glove, 0), 11)));
        assertEquals("PPE_OPERATION_CONFLICT", call(owner, post(PPE + "/warehouses/" + warehouse + "/initial-counts"), other, 409).path("reason").asText());

        String lot = row.at("/items/0/lotId").asText();
        assertEquals(400, code(owner, post(PPE + "/warehouses/" + warehouse + "/counts"), count(lot, 10, 8, null)));
        call(owner, post(PPE + "/warehouses/" + warehouse + "/counts"), count(lot, 10, 10, null), 204);
        call(owner, post(PPE + "/warehouses/" + warehouse + "/counts"), count(lot, 10, 8, "Duas rasgadas"), 204);
        assertEquals("PPE_STOCK_CHANGED", call(owner, post(PPE + "/warehouses/" + warehouse + "/counts"), count(lot, 10, 9, "Atrasada"), 409).path("reason").asText());
        call(owner, post(PPE + "/warehouses/" + warehouse(owner, null) + "/counts"), count(lot, 0, 9, "Outro lugar"), 404);
        call(owner, post(PPE + "/warehouses/" + warehouse + "/counts"), count(lot, 8, 0, "Acabou"), 204);
        assertEquals(0, call(owner, get(PPE + "/stock"), null, 200).path("totalItems").asInt());
        assertEquals(1, call(owner, get(PPE + "/stock").param("includeEmpty", "true").param("search", "ca-10%"), null, 200).path("totalItems").asInt()
                + call(owner, get(PPE + "/stock").param("includeEmpty", "true").param("search", "LUVA"), null, 200).path("totalItems").asInt());
        var history = call(owner, get(PPE + "/stock/movements").param("lotId", lot), null, 200);
        assertEquals(3, history.path("totalItems").asInt());
        assertEquals("Acabou", history.at("/items/0/reason").asText());
        assertEquals(-8, history.at("/items/0/quantity").asInt());

        UUID movement = jdbc.queryForObject("select id from ppe_stock_movement where lot_id = ? limit 1", UUID.class, UUID.fromString(lot));
        assertThrows(DataAccessException.class, () -> jdbc.update("update ppe_stock_movement set quantity = 99 where id = ?", movement));
        assertThrows(DataAccessException.class, () -> jdbc.update("delete from ppe_stock_movement where id = ?", movement));
        assertThrows(DataAccessException.class, () -> jdbc.update("""
                insert into ppe_stock_movement select gen_random_uuid(), company_id, operation_id, 'ADJUSTMENT', warehouse_id, lot_id, cost_work_id, -1,
                    occurred_on, 'erro', recorded_by, recorded_at from ppe_stock_movement where id = ?""", movement));
    }

    @Test
    void simultaneousCountsOfTheSameLotApplyOnlyOnce() throws Exception {
        var owner = owner();
        String warehouse = warehouse(owner, null);
        initialCount(owner, warehouse, line(size(item(owner, "Luva", true), 0), 1), 204);
        String lot = call(owner, get(PPE + "/stock"), null, 200).at("/items/0/lotId").asText();
        var codes = together(4, index -> code(owner, post(PPE + "/warehouses/" + warehouse + "/counts"), count(lot, 1, 0, "Última " + index)));
        assertEquals(1, codes.stream().filter(status -> status == 204).count(), codes.toString());
        assertEquals(3, codes.stream().filter(status -> status == 409).count(), codes.toString());
        assertEquals(0, jdbc.queryForObject("select sum(quantity) from ppe_stock_movement where lot_id = ?", Integer.class, UUID.fromString(lot)));
    }

    // ---------- Compra e contas a pagar ----------

    @Test
    void paidPurchaseEntersStockAndPayablesOnceWithExactCents() throws Exception {
        var owner = owner();
        var work = work(owner);
        String warehouse = warehouse(owner, work);
        var boot = item(owner, "Bota", true, "41", "42");
        var body = purchase(warehouse, buy(size(boot, 0), 3, "100.00"), buy(size(boot, 1), 1, "50.00"));
        body.put("costWorkId", work);
        body.put("freightAmount", "20.00");
        body.put("discountAmount", "0.01");
        body.put("payment", paid());
        var created = call(owner, post(PPE + "/purchases"), body, 201);
        assertEquals("169.99", created.path("totalAmount").asText());
        assertEquals("PAID", created.path("paymentStatus").asText());
        assertEquals("113.33", created.at("/lots/0/totalCost").asText());
        assertEquals("56.66", created.at("/lots/1/totalCost").asText());
        assertEquals(id(created), id(call(owner, post(PPE + "/purchases"), body, 200)));
        assertEquals(1, count("payable", owner));
        assertEquals(1, count("payable_settlement", owner));
        assertEquals(4, jdbc.queryForObject("select sum(quantity) from ppe_stock_movement where company_id = ?", Integer.class, owner.company()));
        var payable = call(owner, get(PAYABLES + "/" + created.path("payableId").asText()), null, 200);
        assertEquals("WORK", payable.path("financialScope").asText());
        assertEquals(work.toString(), payable.at("/work/id").asText());
        assertEquals("169.99", payable.path("originalAmount").asText());
        assertEquals("PAID", payable.path("status").asText());
        var changed = new LinkedHashMap<>(body);
        changed.put("freightAmount", "21.00");
        assertEquals("PPE_OPERATION_CONFLICT", call(owner, post(PPE + "/purchases"), changed, 409).path("reason").asText());
        assertTrue(call(owner, post(PPE + "/purchases/" + id(created) + "/cancel"), Map.of("reason", "Errada"), 409).path("detail").asText().contains("Estorne"));
        assertFalse(call(owner, get(PPE + "/purchases/" + id(created)), null, 200).path("cancelled").asBoolean());
        var stock = call(owner, get(PPE + "/stock").param("itemId", id(boot)), null, 200);
        assertEquals("113.33", stock.at("/items/0/amount").asText());
        assertEquals("Obra teste", stock.at("/items/0/costWorkName").asText());
        String audit = jdbc.queryForObject("select string_agg(coalesce(after_data::text, '') || metadata::text, '') from audit_event where company_id = ? and module = 'PPE'",
                String.class, owner.company());
        assertFalse(audit.contains("169.99"), audit);
    }

    @Test
    void installmentsStayOpenForTheCompanyAndCancellingReleasesStockAndPayable() throws Exception {
        var owner = owner();
        String warehouse = warehouse(owner, work(owner));
        String size = size(item(owner, "Luva", true), 0);
        var body = purchase(warehouse, buy(size, 10, "100.00"));
        body.put("payment", toPay("50.00", "49.99"));
        call(owner, post(PPE + "/purchases"), body, 400);
        assertEquals(0, count("ppe_purchase", owner));
        assertEquals(0, count("ppe_lot", owner));
        body.put("payment", toPay("33.33", "66.67"));
        var created = call(owner, post(PPE + "/purchases"), body, 201);
        assertEquals("OPEN", created.path("paymentStatus").asText());
        // Dentro da obra, mas comprado para o estoque geral: o gasto é da empresa.
        assertEquals(List.of("COMPANY", "COMPANY"), jdbc.queryForList("select financial_scope from payable where company_id = ?", String.class, owner.company()));
        String purchase = PPE + "/purchases/" + id(created);
        assertEquals(400, code(owner, post(purchase + "/cancel"), Map.of("reason", " ")));
        var cancelled = call(owner, post(purchase + "/cancel"), Map.of("reason", "Lançada duas vezes"), 200);
        assertTrue(cancelled.path("cancelled").asBoolean());
        assertEquals("CANCELLED", cancelled.path("paymentStatus").asText());
        call(owner, post(purchase + "/cancel"), Map.of("reason", "Lançada duas vezes"), 200);
        assertEquals(List.of("CANCELLED", "CANCELLED"), jdbc.queryForList("select status from payable where company_id = ?", String.class, owner.company()));
        assertEquals(0, call(owner, get(PPE + "/stock"), null, 200).path("totalItems").asInt());
        String lot = cancelled.at("/lots/0/lotId").asText();
        call(owner, post(PPE + "/warehouses/" + warehouse + "/counts"), count(lot, 1, 2, "Reviver"), 409);
        assertThrows(DataAccessException.class, () -> jdbc.update("update ppe_purchase set total_amount = 1 where id = ?", UUID.fromString(id(created))));

        body.put("operationId", UUID.randomUUID());
        var used = call(owner, post(PPE + "/purchases"), body, 201);
        call(owner, post(PPE + "/warehouses/" + warehouse + "/counts"), count(used.at("/lots/0/lotId").asText(), 10, 9, "Rasgou"), 204);
        assertEquals("PPE_LOT_ALREADY_USED", call(owner, post(PPE + "/purchases/" + id(used) + "/cancel"), Map.of("reason", "x"), 409).path("reason").asText());
    }

    @Test
    void existingPayableIsLinkedWithoutAnotherExpenseAndNeverBeyondItsValue() throws Exception {
        var owner = owner();
        var work = work(owner);
        String warehouse = warehouse(owner, null);
        String size = size(item(owner, "Luva", true), 0);
        String company = payable(owner, null, "150.00");
        String site = payable(owner, work, "500.00");
        var body = purchase(warehouse, buy(size, 1, "100.00"));
        body.put("payment", Map.of("mode", "EXISTING", "payableId", site));
        assertEquals("PAYABLE_WORK_MISMATCH", call(owner, post(PPE + "/purchases"), body, 409).path("reason").asText());
        body.put("payment", Map.of("mode", "EXISTING", "payableId", payable(owner(), null, "500.00")));
        call(owner, post(PPE + "/purchases"), body, 404);
        body.put("payment", Map.of("mode", "EXISTING", "payableId", company));
        var first = call(owner, post(PPE + "/purchases"), body, 201);
        assertEquals("OPEN", first.path("paymentStatus").asText());
        assertEquals(company, first.path("payableId").asText());
        assertEquals(2, count("payable", owner));
        var second = purchase(warehouse, buy(size, 1, "50.01"));
        second.put("payment", Map.of("mode", "EXISTING", "payableId", company));
        assertEquals("PAYABLE_AMOUNT_EXCEEDED", call(owner, post(PPE + "/purchases"), second, 409).path("reason").asText());
        call(owner, post(PPE + "/purchases/" + id(first) + "/cancel"), Map.of("reason", "Conta errada"), 200);
        assertEquals("OPEN", jdbc.queryForObject("select status from payable where id = ?", String.class, UUID.fromString(company)));
        call(owner, post(PPE + "/purchases"), second, 201);

        var racing = together(3, index -> {
            var race = purchase(warehouse, buy(size, 1, "60.00"));
            race.put("payment", Map.of("mode", "EXISTING", "payableId", company));
            return code(owner, post(PPE + "/purchases"), race);
        });
        assertEquals(1, racing.stream().filter(status -> status == 201).count(), racing.toString());
    }

    @Test
    void approvalAndMissingFinanceAccessKeepStockButNotAnOfficialPayable() throws Exception {
        var owner = owner();
        String warehouse = warehouse(owner, null);
        String size = size(item(owner, "Luva", true), 0);
        var requester = actor(owner.company(), Map.of(AccessModule.PPE, List.of(ALL_PPE), AccessModule.PAYABLES, List.of(READ, REQUEST_CREATE, REQUEST_CANCEL)));
        var approver = actor(owner.company(), Map.of(AccessModule.PAYABLES, List.of(READ, APPROVE, REJECT)));
        var body = purchase(warehouse, buy(size, 2, "20.00"));
        body.put("payment", paid());
        var pending = call(requester, post(PPE + "/purchases"), body, 201);
        assertEquals("AWAITING_APPROVAL", pending.path("paymentStatus").asText());
        assertEquals(0, count("payable", owner));
        assertEquals(2, call(owner, get(PPE + "/stock"), null, 200).at("/items/0/quantity").asInt());
        assertEquals("PPE_PAYABLE_PENDING", call(owner, post(PPE + "/purchases/" + id(pending) + "/cancel"), Map.of("reason", "x"), 409).path("reason").asText());
        assertEquals("PPE_PAYMENT_ALREADY_SET", call(owner, post(PPE + "/purchases/" + id(pending) + "/payment"), toPay("20.00"), 409).path("reason").asText());
        call(approver, post("/api/v1/company/change-requests/" + request(owner) + "/approve"), Map.of(), 200);
        assertEquals("OPEN", call(owner, get(PPE + "/purchases/" + id(pending)), null, 200).path("paymentStatus").asText());

        body.put("operationId", UUID.randomUUID());
        var rejected = call(requester, post(PPE + "/purchases"), body, 201);
        call(approver, post("/api/v1/company/change-requests/" + request(owner) + "/reject"), Map.of("decisionReason", "Sem nota"), 200);
        assertEquals("REJECTED", call(owner, get(PPE + "/purchases/" + id(rejected)), null, 200).path("paymentStatus").asText());

        var storekeeper = actor(owner.company(), Map.of(AccessModule.PPE, List.of(READ, MANAGE_PPE_PURCHASES, ACCESS_ALL_WAREHOUSES)));
        var third = purchase(warehouse, buy(size, 1, "10.00"));
        third.put("payment", paid());
        call(storekeeper, post(PPE + "/purchases"), third, 403);
        assertEquals(2, count("ppe_purchase", owner));
        third.remove("payment");
        var waiting = call(storekeeper, post(PPE + "/purchases"), third, 201);
        assertEquals("AWAITING_FINANCE", waiting.path("paymentStatus").asText());
        assertTrue(waiting.path("totalAmount").isNull());
        assertTrue(waiting.at("/lots/0/totalCost").isNull());
        assertTrue(call(storekeeper, get(PPE + "/purchases"), null, 200).at("/items/0/totalAmount").isNull());
        assertTrue(call(storekeeper, get(PPE + "/stock"), null, 200).at("/items/0/amount").isNull());
        assertEquals(2, call(owner, get(PPE + "/purchases").param("awaitingPayment", "true"), null, 200).path("totalItems").asInt());
        call(storekeeper, post(PPE + "/purchases/" + id(waiting) + "/payment"), toPay("10.00"), 403);

        var choice = new LinkedHashMap<>(paid());
        choice.put("operationId", UUID.randomUUID());
        assertEquals("PAID", call(owner, post(PPE + "/purchases/" + id(waiting) + "/payment"), choice, 200).path("paymentStatus").asText());
        assertEquals("PAID", call(owner, post(PPE + "/purchases/" + id(waiting) + "/payment"), choice, 200).path("paymentStatus").asText());
        assertEquals("OPEN", call(owner, post(PPE + "/purchases/" + id(rejected) + "/payment"), toPay("20.00"), 200).path("paymentStatus").asText());
        assertEquals(3, count("payable", owner));
        assertEquals(0, call(owner, get(PPE + "/purchases").param("awaitingPayment", "true"), null, 200).path("totalItems").asInt());

        // Sem leitura do contas a pagar não há baixa: a conta fica em aberto para o financeiro.
        var creator = actor(owner.company(), Map.of(AccessModule.PPE, List.of(ALL_PPE), AccessModule.PAYABLES, List.of(CREATE_DIRECT)));
        var fourth = purchase(warehouse, buy(size, 1, "10.00"));
        fourth.put("payment", paid());
        assertEquals("OPEN", call(creator, post(PPE + "/purchases"), fourth, 201).path("paymentStatus").asText());
    }

    @Test
    void purchaseValidatesDatesSupplierCaAndBlocksExpiredLots() throws Exception {
        var owner = owner();
        String warehouse = warehouse(owner, null);
        String size = size(item(owner, "Luva", true), 0);
        var body = purchase(warehouse, buy(size, 1, "10.00"));
        for (var wrong : List.<Map.Entry<String, Object>>of(Map.entry("boughtOn", LocalDate.now().plusDays(3).toString()), Map.entry("supplierName", " "),
                Map.entry("discountAmount", "10.00"), Map.entry("freightAmount", "1.5"), Map.entry("freightAmount", 1), Map.entry("lines", List.of()),
                Map.entry("supplierId", UUID.randomUUID()), Map.entry("lines", List.of(Map.of("sizeId", size, "quantity", 1, "amount", "10.00", "caNumber", "1"))))) {
            var invalid = new LinkedHashMap<>(body);
            invalid.put(wrong.getKey(), wrong.getValue());
            assertEquals(400, code(owner, post(PPE + "/purchases"), invalid), wrong.toString());
        }
        var expired = new LinkedHashMap<>(buy(size, 1, "10.00"));
        expired.put("caExpiresOn", LocalDate.now().minusDays(40).toString());
        var old = new LinkedHashMap<>(buy(size, 1, "10.00"));
        old.put("manufacturerExpiresOn", LocalDate.now().minusDays(2).toString());
        body.put("lines", List.of(expired, old, buy(size, 1, "10.00")));
        call(owner, post(PPE + "/purchases"), body, 201);
        var blocks = new ArrayList<String>();
        call(owner, get(PPE + "/stock"), null, 200).path("items").forEach(row -> blocks.add(row.path("deliveryBlock").isNull() ? "-" : row.path("deliveryBlock").asText()));
        assertEquals(List.of("-", "CA_EXPIRED_AT_PURCHASE", "MANUFACTURER_EXPIRED"), blocks.stream().sorted().toList());
    }

    // ---------- Acesso ----------

    @Test
    void isolatesTenantsPermissionsAndGrantedWorks() throws Exception {
        var owner = owner();
        var mine = work(owner);
        var other = work(owner);
        String site = warehouse(owner, mine);
        String hidden = warehouse(owner, other);
        String depot = warehouse(owner, null);
        var glove = item(owner, "Luva", true);
        for (String place : List.of(site, hidden, depot)) initialCount(owner, place, line(size(glove, 0), 5), 204);
        call(owner, put(PPE + "/items/" + id(glove) + "/minimum-stock"), Map.of("warehouseId", hidden, "minimumQuantity", 9), 200);
        var foreman = actor(owner.company(), Map.of(AccessModule.PPE, List.of(READ, MANAGE_PPE_CATALOG, MANAGE_PPE_PURCHASES, ADJUST_PPE_STOCK)));
        assertEquals(0, call(foreman, get(PPE + "/warehouses"), null, 200).size());
        grant(owner, foreman, mine);
        var visible = call(foreman, get(PPE + "/warehouses"), null, 200);
        assertEquals(1, visible.size());
        assertEquals(site, visible.at("/0/id").asText());
        assertEquals(1, call(foreman, get(PPE + "/works"), null, 200).size());
        assertEquals(1, call(foreman, get(PPE + "/stock"), null, 200).path("totalItems").asInt());
        assertEquals(1, call(foreman, get(PPE + "/stock/movements"), null, 200).path("totalItems").asInt());
        assertEquals(0, call(foreman, get(PPE + "/stock/below-minimum"), null, 200).size());
        assertEquals(0, call(foreman, get(PPE + "/items"), null, 200).at("/items/0/minimums").size());
        call(foreman, get(PPE + "/stock").param("warehouseId", hidden), null, 200);
        for (String place : List.of(hidden, depot)) {
            initialCount(foreman, place, line(size(glove, 0), 1), 404);
            call(foreman, post(PPE + "/purchases"), purchase(place, buy(size(glove, 0), 1, "10.00")), 404);
        }
        var foreign = purchase(site, buy(size(glove, 0), 1, "10.00"));
        foreign.put("costWorkId", other);
        call(foreman, post(PPE + "/purchases"), foreign, 400);
        call(foreman, post(PPE + "/warehouses"), Map.of("name", "Novo depósito"), 400);
        call(foreman, post(PPE + "/warehouses"), Map.of("name", "Outra", "workId", other), 400);
        initialCount(foreman, site, line(size(glove, 0), 1), 204);

        var reader = actor(owner.company(), Map.of(AccessModule.PPE, List.of(READ, ACCESS_ALL_WAREHOUSES)));
        assertEquals(3, call(reader, get(PPE + "/warehouses"), null, 200).size());
        call(reader, post(PPE + "/warehouses"), Map.of("name", "X"), 403);
        call(reader, get(PPE + "/suppliers"), null, 403);
        initialCount(reader, depot, line(size(glove, 0), 1), 403);
        call(reader, post(PPE + "/purchases"), purchase(depot, buy(size(glove, 0), 1, "10.00")), 403);
        call(actor(owner.company(), Map.of()), get(PPE + "/stock"), null, 403);
        mvc.perform(get(PPE + "/stock")).andExpect(status().isUnauthorized());

        var stranger = owner();
        assertEquals(0, call(stranger, get(PPE + "/stock"), null, 200).path("totalItems").asInt());
        assertEquals(0, call(stranger, get(PPE + "/items"), null, 200).path("totalItems").asInt());
        initialCount(stranger, depot, line(size(glove, 0), 1), 404);
        initialCount(stranger, warehouse(stranger, null), line(size(glove, 0), 1), 404);
        String purchase = id(call(owner, post(PPE + "/purchases"), purchase(depot, buy(size(glove, 0), 1, "10.00")), 201));
        call(stranger, get(PPE + "/purchases/" + purchase), null, 404);
        call(stranger, post(PPE + "/purchases/" + purchase + "/cancel"), Map.of("reason", "x"), 404);
        call(foreman, get(PPE + "/purchases/" + purchase), null, 404);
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

    private String warehouse(Actor actor, UUID work) throws Exception {
        var body = new HashMap<String, Object>(Map.of("name", "Almoxarifado " + UUID.randomUUID()));
        if (work != null) body.put("workId", work);
        return id(call(actor, post(PPE + "/warehouses"), body, 201));
    }

    private JsonNode item(Actor actor, String name, boolean hasCa, String... sizes) throws Exception {
        return call(actor, post(PPE + "/items"), itemBody(name, hasCa, sizes), 201);
    }

    private static Map<String, Object> itemBody(String name, boolean hasCa, String... sizes) {
        return new LinkedHashMap<>(Map.of("name", name, "kind", "OTHER", "deliveryUnit", "PAIR", "hasCa", hasCa, "mustReturn", false,
                "sizes", java.util.Arrays.stream(sizes).map(size -> Map.of("label", size)).toList()));
    }

    private JsonNode initialCount(Actor actor, String warehouse, Map<String, Object> line, int expected) throws Exception {
        return call(actor, post(PPE + "/warehouses/" + warehouse + "/initial-counts"), Map.of("operationId", UUID.randomUUID(), "lines", List.of(line)), expected);
    }

    private static Map<String, Object> line(String size, int quantity) { return Map.of("sizeId", size, "quantity", quantity, "caNumber", "CA-100"); }

    private static Map<String, Object> count(String lot, int expected, int counted, String reason) {
        var body = new HashMap<String, Object>(Map.of("operationId", UUID.randomUUID(), "lines", List.of(Map.of("lotId", lot, "expectedQuantity", expected, "countedQuantity", counted))));
        body.put("reason", reason);
        return body;
    }

    private static Map<String, Object> purchase(String warehouse, Map<String, Object>... lines) {
        return new LinkedHashMap<>(Map.of("operationId", UUID.randomUUID(), "warehouseId", warehouse, "supplierName", "Loja fictícia", "boughtOn",
                LocalDate.now().minusDays(2).toString(), "boughtBy", "Pessoa fictícia", "freightAmount", "0.00", "discountAmount", "0.00", "lines", List.of(lines)));
    }

    private static Map<String, Object> buy(String size, int quantity, String amount) {
        return Map.of("sizeId", size, "quantity", quantity, "amount", amount, "caNumber", "CA-200", "caExpiresOn", LocalDate.now().plusYears(1).toString());
    }

    private static Map<String, Object> paid() { return Map.of("mode", "PAID", "paidOn", LocalDate.now().minusDays(1).toString(), "paymentMethod", "PIX"); }

    private static Map<String, Object> toPay(String... amounts) {
        return Map.of("mode", "TO_PAY", "installments", java.util.Arrays.stream(amounts).map(amount -> Map.of("dueOn", "2030-01-10", "amount", amount)).toList());
    }

    private String payable(Actor actor, UUID work, String amount) throws Exception {
        var body = new HashMap<String, Object>(Map.of("operationId", UUID.randomUUID(), "financialScope", work == null ? "COMPANY" : "WORK",
                "titles", List.of(Map.of("reference", "Nota", "originalAmount", amount, "dueOn", "2030-01-01"))));
        if (work != null) body.put("workId", work);
        return call(actor, post(PAYABLES), body, 201).at("/payables/0/id").asText();
    }

    private String request(Actor actor) {
        return jdbc.queryForObject("select id::text from change_request where company_id = ? and status = 'PENDING'", String.class, actor.company());
    }

    private int count(String table, Actor actor) { return jdbc.queryForObject("select count(*) from " + table + " where company_id = ?", Integer.class, actor.company()); }

    private static String id(JsonNode node) { return node.path("id").asText(); }

    private static String size(JsonNode item, int index) { return item.at("/sizes/" + index + "/id").asText(); }

    private static List<String> labels(JsonNode item) {
        var labels = new ArrayList<String>();
        item.path("sizes").forEach(size -> labels.add(size.path("label").asText()));
        return labels;
    }

    private UUID work(Actor actor) {
        var customer = customers.findByCompanyIdAndDocument(actor.company(), "12345678000195")
                .orElseGet(() -> customers.save(FinalCustomer.create(actor.company(), FinalCustomerType.LEGAL, "Cliente fictício", "12345678000195")));
        return works.save(Work.create(actor.company(), customer.getId(), "Obra teste", "OB-1", WorkExecutionLocationType.FINAL_CUSTOMER_LOCATION, null,
                WorkStatus.ACTIVE, null, null, null)).getId();
    }

    private void grant(Actor owner, Actor user, UUID work) {
        jdbc.update("insert into work_access_grant (id, company_id, work_id, user_id, operation, starts_at, granted_by_user_id, granted_at) values (gen_random_uuid(), ?, ?, ?, 'READ', now() - interval '1 day', ?, now())",
                owner.company(), work, user.user(), owner.user());
    }

    private Actor owner() {
        String suffix = UUID.randomUUID().toString();
        var company = companies.save(Company.create("Empresa " + suffix, null, Long.toUnsignedString(UUID.randomUUID().getLeastSignificantBits()),
                suffix + "@example.com", null, null, null));
        return actor(company.getId(), Map.of(AccessModule.PPE, List.of(ALL_PPE), AccessModule.PAYABLES, List.of(ALL_PAYABLES)));
    }

    private Actor actor(UUID company, Map<AccessModule, List<AccessAction>> grants) {
        var user = User.create(UUID.randomUUID() + "@example.com", UserType.COMPANY);
        user.activate("hash-de-teste", Instant.now());
        user = users.save(user);
        memberships.save(CompanyUser.create(user.getId(), company));
        var role = roles.save(Role.create(company, "Perfil " + UUID.randomUUID(), null));
        grants.forEach((module, actions) -> actions.forEach(action -> rolePermissions.save(RolePermission.create(role.getId(),
                permissions.findByModuleAndAction(module, action).orElseThrow().getId()))));
        userRoles.save(UserRole.create(user.getId(), role.getId(), company));
        return new Actor(company, user.getId());
    }

    private JsonNode call(Actor actor, MockHttpServletRequestBuilder request, Object body, int expected) throws Exception {
        var response = mvc.perform(prepare(actor, request, body)).andReturn().getResponse();
        String content = response.getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(expected, response.getStatus(), content);
        return json.readTree(content.isBlank() ? "{}" : content);
    }

    private int code(Actor actor, MockHttpServletRequestBuilder request, Object body) throws Exception {
        return mvc.perform(prepare(actor, request, body)).andReturn().getResponse().getStatus();
    }

    private MockHttpServletRequestBuilder prepare(Actor actor, MockHttpServletRequestBuilder request, Object body) {
        request.with(jwt().jwt(token -> token.subject(actor.user().toString())));
        if (body != null) request.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
        return request;
    }
}
