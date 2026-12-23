package com.renovar.canteiro.io.platform.subscription;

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
import com.renovar.canteiro.io.contracts.domain.Contract;
import com.renovar.canteiro.io.contracts.domain.ContractPricingMode;
import com.renovar.canteiro.io.contracts.domain.ContractRepository;
import com.renovar.canteiro.io.contracts.domain.ContractService;
import com.renovar.canteiro.io.contracts.domain.ContractServiceRepository;
import com.renovar.canteiro.io.contracts.domain.ContractServiceStatus;
import com.renovar.canteiro.io.contracts.domain.ContractStatus;
import com.renovar.canteiro.io.customers.domain.FinalCustomer;
import com.renovar.canteiro.io.customers.domain.FinalCustomerRepository;
import com.renovar.canteiro.io.customers.domain.FinalCustomerType;
import com.renovar.canteiro.io.identity.domain.CompanyUser;
import com.renovar.canteiro.io.identity.domain.CompanyUserRepository;
import com.renovar.canteiro.io.identity.domain.User;
import com.renovar.canteiro.io.identity.domain.UserRepository;
import com.renovar.canteiro.io.identity.domain.UserType;
import com.renovar.canteiro.io.platform.catalog.domain.CatalogPriceQuote;
import com.renovar.canteiro.io.platform.catalog.domain.CatalogPricingSource;
import com.renovar.canteiro.io.platform.company.domain.Company;
import com.renovar.canteiro.io.platform.company.domain.CompanyRepository;
import com.renovar.canteiro.io.platform.subscription.application.CompanyDataPurgeService;
import com.renovar.canteiro.io.platform.subscription.domain.Subscription;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionRepository;
import com.renovar.canteiro.io.receivables.domain.BillingAllocation;
import com.renovar.canteiro.io.receivables.domain.BillingAllocationRepository;
import com.renovar.canteiro.io.receivables.domain.BillingInstallment;
import com.renovar.canteiro.io.receivables.domain.BillingInstallmentRepository;
import com.renovar.canteiro.io.receivables.domain.Receivable;
import com.renovar.canteiro.io.receivables.domain.ReceivableRepository;
import com.renovar.canteiro.io.shared.domain.CurrencyCode;
import com.renovar.canteiro.io.shared.infrastructure.storage.StorageProvider;
import com.renovar.canteiro.io.works.domain.Work;
import com.renovar.canteiro.io.works.domain.WorkExecutionLocationType;
import com.renovar.canteiro.io.works.domain.WorkRepository;
import com.renovar.canteiro.io.works.domain.WorkStatus;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CompanyDataPurgeIntegrationTest extends AbstractPostgresIntegrationTest {

    @Autowired CompanyDataPurgeService purge;
    @Autowired CompanyRepository companies;
    @Autowired FinalCustomerRepository customers;
    @Autowired WorkRepository works;
    @Autowired ContractRepository contracts;
    @Autowired ContractServiceRepository services;
    @Autowired BillingInstallmentRepository installments;
    @Autowired BillingAllocationRepository allocations;
    @Autowired ReceivableRepository titles;
    @Autowired UserRepository users;
    @Autowired CompanyUserRepository memberships;
    @Autowired RoleRepository roles;
    @Autowired PermissionRepository permissions;
    @Autowired RolePermissionRepository rolePermissions;
    @Autowired UserRoleRepository userRoles;
    @Autowired SubscriptionRepository subscriptions;
    @Autowired TransactionTemplate transactions;
    @Autowired JdbcTemplate jdbc;
    @Autowired StorageProvider storage;
    @Autowired Clock clock;

    record Tenant(UUID company, UUID subscription, UUID user) { }

    @Test
    void endedCompanyLosesOperationalDataAndFilesWhileBillingAuditAndOtherTenantsStay() {
        LocalDate today = LocalDate.now(clock);
        Tenant ended = transactions.execute(status -> tenant());
        Tenant active = transactions.execute(status -> tenant());
        Tenant recent = transactions.execute(status -> tenant());
        terminate(ended, today.minusDays(90));
        terminate(recent, today.minusDays(89));
        for (Tenant t : List.of(ended, active)) {
            storage.store("companies/" + t.company() + "/employees/photo.jpg", bytes());
            storage.store(t.company() + "/private-contract-documents/doc.pdf", bytes());
            storage.store("invoices/" + t.company() + "/nf/anexo.pdf", bytes());
            storage.store("platform-charges/" + t.company() + "/comprovante.pdf", bytes());
        }
        UUID employeeEvent = audit(ended, "EMPLOYEES", "Employee", "{\"compensationAmount\": 5400.00}", "Maria da Silva");
        UUID chargeEvent = audit(ended, "PLATFORM", "PlatformCharge", "{\"amount\": 99.90}", "Mensalidade 11/2026");
        UUID otherEvent = audit(active, "EMPLOYEES", "Employee", "{\"compensationAmount\": 3100.00}", "João Souza");
        long auditBefore = count("select count(*) from audit_event where company_id = ?", ended.company());
        long activeRows = tenantRows(active.company());

        var result = purge.processDue();

        assertTrue(result.purged() >= 1);
        assertEquals(0, result.failed());
        for (String table : purge.deletionOrder()) {
            assertEquals(0, count("select count(*) from " + table + " where company_id = ?", ended.company()), table);
        }
        assertEquals(0, count("""
                select count(*) from role_permission rp join access_role r on r.id = rp.role_id where r.company_id = ?
                """, ended.company()));
        assertEquals(activeRows, tenantRows(active.company()));
        assertTrue(tenantRows(recent.company()) > 0, "Empresa ainda no prazo de consulta não pode perder dados");

        var user = jdbc.queryForMap("select email, status, display_name from app_user where id = ?", ended.user());
        assertEquals("removido-" + ended.user() + "@removido.invalid", user.get("email"));
        assertEquals("INACTIVE", user.get("status"));
        assertEquals(null, user.get("display_name"));
        assertEquals("ACTIVE", jdbc.queryForObject("select status from app_user where id = ?", String.class, active.user()));
        assertFalse(jdbc.queryForObject("select active from company where id = ?", Boolean.class, ended.company()));
        assertEquals(1, count("select count(*) from subscription where company_id = ?", ended.company()));
        assertEquals(1, count("select count(*) from company_user where company_id = ?", ended.company()));
        assertTrue(count("select count(*) from audit_event where company_id = ?", ended.company()) > auditBefore);
        assertEquals(1, count("""
                select count(*) from audit_event where company_id = ? and entity_type = 'CompanyDataPurge'
                """, ended.company()));
        var employee = jdbc.queryForMap("select * from audit_event where id = ?", employeeEvent);
        assertEquals(null, employee.get("after_data"));
        assertEquals(null, employee.get("entity_display_name"));
        assertEquals(null, employee.get("event_summary"));
        assertEquals(null, employee.get("actor_display_name"));
        assertEquals("{}", employee.get("metadata").toString());
        assertEquals(ended.user(), employee.get("actor_user_id"));
        assertEquals("UPDATE", employee.get("action"));
        var charge = jdbc.queryForMap("select * from audit_event where id = ?", chargeEvent);
        assertTrue(charge.get("after_data").toString().contains("99.90"), "Prova da cobrança do Canteiro fica");
        assertEquals("Mensalidade 11/2026", charge.get("entity_display_name"));
        assertEquals(null, charge.get("actor_display_name"), "Nome do usuário anonimizado sai");
        assertEquals("João Souza", jdbc.queryForObject("select entity_display_name from audit_event where id = ?", String.class, otherEvent));
        assertNotNull(jdbc.queryForObject("select files_deleted_at from company_data_purge where company_id = ?",
                Instant.class, ended.company()));

        assertThrows(RuntimeException.class, () -> storage.load("companies/" + ended.company() + "/employees/photo.jpg"));
        assertThrows(RuntimeException.class, () -> storage.load(ended.company() + "/private-contract-documents/doc.pdf"));
        assertThrows(RuntimeException.class, () -> storage.load("invoices/" + ended.company() + "/nf/anexo.pdf"));
        assertEquals(4, storage.load("platform-charges/" + ended.company() + "/comprovante.pdf").length);
        assertEquals(4, storage.load("companies/" + active.company() + "/employees/photo.jpg").length);
        assertEquals(4, storage.load("invoices/" + active.company() + "/nf/anexo.pdf").length);

        assertEquals(0, purge.processDue().purged(), "A mesma empresa não é apagada duas vezes");
        // Fora da transação de exclusão, os gatilhos de imutabilidade continuam valendo.
        assertThrows(RuntimeException.class, () -> jdbc.update("delete from receivable where company_id = ?", active.company()));
        assertThrows(RuntimeException.class, () -> jdbc.update("update audit_event set after_data = null where id = ?", otherEvent));
        // Mesmo dentro da exclusão, a auditoria só pode ser esvaziada: nunca apagada nem reescrita.
        for (String forbidden : List.of("delete from audit_event where id = ?",
                "update audit_event set action = 'DEACTIVATE' where id = ?",
                "update audit_event set occurred_at = now() - interval '1 day' where id = ?",
                "update audit_event set entity_display_name = 'Outro nome' where id = ?")) {
            assertThrows(RuntimeException.class, () -> transactions.executeWithoutResult(status -> {
                jdbc.queryForObject("select set_config('canteiro.tenant_purge', 'on', true)", String.class);
                jdbc.update(forbidden, otherEvent);
            }), forbidden);
        }
        assertEquals("João Souza", jdbc.queryForObject("select entity_display_name from audit_event where id = ?", String.class, otherEvent));
    }

    @Test
    void loginAddressesOfAnErasedCompanyStayForSixMonthsAndThenLeave() {
        LocalDate today = LocalDate.now(clock);
        Tenant ended = transactions.execute(status -> tenant());
        Tenant active = transactions.execute(status -> tenant());
        terminate(ended, today.minusDays(90));
        Instant now = clock.instant();
        Instant sixMonthsAgo = now.atZone(java.time.ZoneOffset.UTC).minusMonths(6).toInstant();
        UUID recentLogin = access(ended, "LOGIN", sixMonthsAgo.plusSeconds(3600));
        UUID oldLogin = access(ended, "LOGIN", sixMonthsAgo.minusSeconds(3600));
        UUID recentFailure = access(ended, "LOGIN_FAILED", now.minusSeconds(60));
        UUID otherCompanyOldLogin = access(active, "LOGIN", sixMonthsAgo.minusSeconds(3600));

        assertEquals(0, purge.processDue().failed());

        assertEquals("203.0.113.7", address(recentLogin));
        assertEquals(null, jdbc.queryForObject("select actor_display_name from audit_event where id = ?", String.class, recentLogin));
        assertEquals(null, address(oldLogin));
        assertEquals(null, address(recentFailure));
        assertEquals("203.0.113.7", address(otherCompanyOldLogin), "Empresa ativa não muda");

        // Entrada que venceu o prazo depois da exclusão sai no ciclo seguinte.
        UUID expiredLater = access(ended, "LOGIN", sixMonthsAgo.minusSeconds(60));
        assertEquals(0, purge.processDue().failed());
        assertEquals(null, address(expiredLater));
        assertEquals("203.0.113.7", address(recentLogin));
        assertEquals("203.0.113.7", address(otherCompanyOldLogin));
    }

    private String address(UUID event) {
        return jdbc.queryForObject("select metadata ->> 'ip' from audit_event where id = ?", String.class, event);
    }

    private UUID access(Tenant tenant, String action, Instant occurredAt) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                insert into audit_event(id, company_id, actor_user_id, actor_type, module, action, entity_type, entity_id,
                    metadata, occurred_at, actor_display_name)
                values (?, ?, ?, 'COMPANY_USER', 'SECURITY', ?, 'UserSession', ?, '{"ip": "203.0.113.7"}'::jsonb, ?, 'Ana Gestora')
                """, id, tenant.company(), tenant.user(), action, tenant.user(), java.sql.Timestamp.from(occurredAt));
        return id;
    }

    private UUID audit(Tenant tenant, String module, String entityType, String afterData, String displayName) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                insert into audit_event(id, company_id, actor_user_id, actor_type, module, action, entity_type, entity_id,
                    after_data, metadata, occurred_at, actor_display_name, entity_display_name, event_summary)
                values (?, ?, ?, 'COMPANY_USER', ?, 'UPDATE', ?, ?, ?::jsonb, '{"ip": "x"}'::jsonb, now(), 'Ana Gestora', ?, ?)
                """, id, tenant.company(), tenant.user(), module, entityType, UUID.randomUUID(), afterData, displayName,
                displayName + " alterado");
        return id;
    }

    @Test
    void deletionOrderCoversTheCompanyDataAndNeverTheCanteiroBillingTables() {
        List<String> order = purge.deletionOrder();
        assertTrue(order.containsAll(Set.of("employee", "employee_aso_attachment", "final_customer", "obra", "contract",
                "invoice", "receivable", "receivable_settlement", "payable", "measurement", "work_diary", "access_role",
                "change_request", "user_role")), order.toString());
        assertTrue(order.stream().noneMatch(t -> t.startsWith("platform_") || t.startsWith("subscription")
                || t.equals("audit_event") || t.equals("company_user")), order.toString());
        assertTrue(order.indexOf("receivable") < order.indexOf("contract"));
        assertTrue(order.indexOf("contract") < order.indexOf("obra"));
        assertTrue(order.indexOf("obra") < order.indexOf("final_customer"));
        // Toda tabela nova com company_id precisa ser classificada: apagada ou mantida de propósito.
        List<String> companyTables = jdbc.queryForList("""
                select table_name from information_schema.columns where table_schema = current_schema()
                  and column_name = 'company_id'
                  and table_name in (select table_name from information_schema.tables
                                     where table_schema = current_schema() and table_type = 'BASE TABLE')
                """, String.class);
        for (String table : companyTables) {
            assertTrue(order.contains(table) ^ CompanyDataPurgeService.RETAINED_TABLES.contains(table), table);
        }
    }

    @Test
    void storageRefusesFoldersThatAreNotACompanyFolder() {
        for (String prefix : List.of("", "/", "companies/", "companies", "../" + UUID.randomUUID() + "/",
                "/companies/" + UUID.randomUUID() + "/", "companies/" + UUID.randomUUID())) {
            assertThrows(IllegalArgumentException.class, () -> storage.deleteByPrefix(prefix), prefix);
        }
    }

    private Tenant tenant() {
        String unique = UUID.randomUUID().toString();
        var company = companies.save(Company.create("Empresa exclusão", null,
                Long.toUnsignedString(UUID.randomUUID().getLeastSignificantBits()), unique + "@example.test", null, null, null));
        var customer = customers.save(FinalCustomer.create(company.getId(), FinalCustomerType.LEGAL, "Cliente", "12345678000195"));
        var work = works.save(Work.create(company.getId(), customer.getId(), "Obra", null,
                WorkExecutionLocationType.FINAL_CUSTOMER_LOCATION, null, WorkStatus.ACTIVE, null, null, null));
        var contract = contracts.save(Contract.create(company.getId(), work.getId(), "CT", ContractPricingMode.FIXED, null,
                "Contrato", ContractStatus.ACTIVE, null, null, null, CurrencyCode.BRL));
        var service = services.save(ContractService.create(company.getId(), contract.getId(), "Serviço", null,
                ContractServiceStatus.ACTIVE, BigDecimal.ONE, BigDecimal.TEN));
        var installment = installments.save(BillingInstallment.createApproved(company.getId(), contract.getId(), "P-1",
                null, null, LocalDate.of(2026, 11, 1)));
        titles.save(Receivable.create(company.getId(), contract.getId(), installment.getId(), UUID.randomUUID(), "P-1", null,
                LocalDate.of(2026, 10, 1), LocalDate.of(2026, 11, 1), BigDecimal.TEN));
        allocations.save(BillingAllocation.createService(company.getId(), installment.getId(), contract.getId(),
                service.getId(), BigDecimal.TEN).activate());

        User user = User.create(unique + "-user@example.test", UserType.COMPANY);
        user.activate("synthetic-hash", Instant.parse("2026-10-01T00:00:00Z"));
        user = users.save(user);
        memberships.save(CompanyUser.create(user.getId(), company.getId()));
        var role = roles.save(Role.create(company.getId(), "Papel " + unique, null));
        userRoles.save(UserRole.create(user.getId(), role.getId(), company.getId()));
        rolePermissions.save(RolePermission.create(role.getId(),
                permissions.findByModuleAndAction(AccessModule.BILLING, AccessAction.READ).orElseThrow().getId()));

        ppeStock(company.getId(), work.getId(), user.getId());

        LocalDate today = LocalDate.now(clock);
        var subscription = Subscription.create(company.getId(), new CatalogPriceQuote(Set.of(UUID.randomUUID()),
                new BigDecimal("99.90"), today.minusDays(200), CatalogPricingSource.INDIVIDUAL_PLANS, null));
        subscription.startTrial(today.minusDays(200));
        subscription.advanceTrial(today.minusDays(170));
        return new Tenant(company.getId(), subscriptions.save(subscription).getId(), user.getId());
    }

    /** Histórico de EPI não aceita exclusão comum; só a limpeza da empresa encerrada passa. */
    private void ppeStock(UUID company, UUID work, UUID user) {
        UUID warehouse = UUID.randomUUID(), item = UUID.randomUUID(), size = UUID.randomUUID(), purchase = UUID.randomUUID(), lot = UUID.randomUUID();
        jdbc.update("insert into warehouse(id, company_id, name, work_id, created_at) values (?, ?, 'Depósito', ?, now())", warehouse, company, work);
        jdbc.update("""
                insert into ppe_item(id, company_id, name, kind, delivery_unit, has_ca, must_return, created_at)
                values (?, ?, 'Luva', 'UPPER_LIMBS', 'PAIR', true, false, now())
                """, item, company);
        jdbc.update("insert into ppe_item_size(id, company_id, item_id, position) values (?, ?, ?, 0)", size, company, item);
        jdbc.update("insert into ppe_minimum_stock(company_id, warehouse_id, item_id, minimum_quantity) values (?, ?, ?, 5)", company, warehouse, item);
        jdbc.update("""
                insert into ppe_purchase(id, company_id, operation_id, payload_hash, warehouse_id, supplier_name, bought_on, bought_by,
                    items_amount, freight_amount, discount_amount, total_amount, recorded_by, recorded_at)
                values (?, ?, ?, 'hash', ?, 'Loja', current_date, 'Pessoa', 10, 0, 0, 10, ?, now())
                """, purchase, company, UUID.randomUUID(), warehouse, user);
        jdbc.update("""
                insert into ppe_purchase_payment(company_id, purchase_id, sequence, mode, payable_operation_id, recorded_by, recorded_at)
                values (?, ?, 1, 'TO_PAY', ?, ?, now())
                """, company, purchase, UUID.randomUUID(), user);
        jdbc.update("""
                insert into ppe_lot(id, company_id, size_id, purchase_id, entered_on, quantity, items_amount, total_cost, created_at)
                values (?, ?, ?, ?, current_date, 2, 10, 10, now())
                """, lot, company, size, purchase);
        jdbc.update("""
                insert into ppe_stock_movement(id, company_id, operation_id, kind, warehouse_id, lot_id, quantity, occurred_on, recorded_by, recorded_at)
                values (?, ?, ?, 'PURCHASE', ?, ?, 2, current_date, ?, now())
                """, UUID.randomUUID(), company, UUID.randomUUID(), warehouse, lot, user);
        jdbc.update("insert into ppe_stock_operation(company_id, operation_id, payload_hash, recorded_at) values (?, ?, 'hash', now())", company, UUID.randomUUID());
        UUID person = UUID.randomUUID(), handover = UUID.randomUUID(), delivered = UUID.randomUUID(), after = UUID.randomUUID();
        jdbc.update("insert into ppe_external_person(id, company_id, name, work_id, created_at) values (?, ?, 'Diarista', ?, now())", person, company, work);
        for (UUID act : List.of(handover, after)) {
            jdbc.update("""
                    insert into ppe_handover(id, company_id, operation_id, external_person_id, warehouse_id, work_id, occurred_on, recorded_by, recorded_at)
                    values (?, ?, ?, ?, ?, ?, current_date, ?, now())
                    """, act, company, UUID.randomUUID(), person, warehouse, work, user);
        }
        jdbc.update("insert into ppe_handover_item(id, company_id, handover_id, position, size_id, lot_id, quantity) values (?, ?, ?, 0, ?, ?, 1)",
                delivered, company, handover, size, lot);
        jdbc.update("""
                insert into ppe_handover_return(id, company_id, handover_id, item_id, quantity, reason, destination)
                values (?, ?, ?, ?, 1, 'WEAR', 'DISCARDED')
                """, UUID.randomUUID(), company, after, delivered);
        jdbc.update("""
                insert into ppe_signature(id, company_id, handover_id, sequence, method, content_type, size_bytes, sha256, encrypted, collected_by, collected_at)
                values (?, ?, ?, 1, 'DRAWN', 'image/png', 10, 'hash', false, ?, now())
                """, UUID.randomUUID(), company, handover, user);
        jdbc.update("""
                insert into ppe_item_photo(item_id, company_id, file_id, content_type, size_bytes, sha256, uploaded_by, uploaded_at)
                values (?, ?, ?, 'image/png', 10, 'hash', ?, now())
                """, item, company, UUID.randomUUID(), user);
    }

    private void terminate(Tenant tenant, LocalDate endedOn) {
        UUID request = UUID.randomUUID();
        jdbc.update("""
                insert into subscription_service_request(id,subscription_id,company_id,requested_by,requested_at,
                    request_type,period_start,period_end_exclusive,effective_on,plan_names,plan_ids,feature_ids,
                    previous_amount,prorated_amount)
                values(?,?,?,?,now(),'CANCEL',?,?,?,'{}','{}','{}',99.90,0)
                """, request, tenant.subscription(), tenant.company(), tenant.user(), endedOn.minusMonths(1), endedOn, endedOn);
        jdbc.update("insert into subscription_termination(request_id, recorded_at) values (?, now())", request);
    }

    private long tenantRows(UUID company) {
        long total = 0;
        for (String table : purge.deletionOrder()) {
            total += count("select count(*) from " + table + " where company_id = ?", company);
        }
        return total;
    }

    private long count(String sql, UUID company) {
        return jdbc.queryForObject(sql, Long.class, company);
    }

    private static byte[] bytes() {
        return "dado".getBytes(StandardCharsets.UTF_8);
    }
}
