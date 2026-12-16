package com.renovar.canteiro.io.receivables;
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
import com.renovar.canteiro.io.platform.company.domain.Company;
import com.renovar.canteiro.io.platform.company.domain.CompanyRepository;
import com.renovar.canteiro.io.receivables.domain.BillingAllocation;
import com.renovar.canteiro.io.receivables.domain.BillingAllocationRepository;
import com.renovar.canteiro.io.receivables.domain.BillingInstallment;
import com.renovar.canteiro.io.receivables.domain.BillingInstallmentRepository;
import com.renovar.canteiro.io.receivables.domain.Receivable;
import com.renovar.canteiro.io.receivables.domain.ReceivableRepository;
import com.renovar.canteiro.io.shared.domain.CurrencyCode;
import com.renovar.canteiro.io.works.domain.Work;
import com.renovar.canteiro.io.works.domain.WorkExecutionLocationType;
import com.renovar.canteiro.io.works.domain.WorkRepository;
import com.renovar.canteiro.io.works.domain.WorkStatus;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.renovar.canteiro.io.receivables.domain.ContractBillingReportRepository;

@AutoConfigureMockMvc
class FinancialVolumeIntegrationTest extends AbstractPostgresIntegrationTest {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(FinancialVolumeIntegrationTest.class);
    private static final String BILLING = "/api/v1/company/billing-control/contracts";
    @Autowired private MockMvc mvc;
    @Autowired private CompanyRepository companies;
    @Autowired private FinalCustomerRepository customers;
    @Autowired private WorkRepository works;
    @Autowired private ContractRepository contracts;
    @Autowired private ContractServiceRepository services;
    @Autowired private BillingInstallmentRepository installments;
    @Autowired private BillingAllocationRepository allocations;
    @Autowired private ReceivableRepository titles;
    @Autowired private UserRepository users;
    @Autowired private CompanyUserRepository memberships;
    @Autowired private RoleRepository roles;
    @Autowired private PermissionRepository permissions;
    @Autowired private RolePermissionRepository rolePermissions;
    @Autowired private UserRoleRepository userRoles;
    @Autowired private PlatformTransactionManager transactionManager;
    private final ObjectMapper json = new ObjectMapper();
    @Autowired private com.renovar.canteiro.io.receivables.application.ContractBillingPdfGenerator generator;
    @Autowired private ContractBillingReportRepository report;

    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named = "PRE1_VOLUME", matches = "true")
    void compareFinancialReads() throws Throwable {
        var tx = new TransactionTemplate(transactionManager);
        var f = tx.execute(status -> fixture(CurrencyCode.BRL, AccessAction.READ));
        var other = tx.execute(status -> fixture(CurrencyCode.USD, AccessAction.READ));
        grantBilling(f.userId(), f.companyId());
        call(f.userId(), get(BILLING + "/" + other.contractId()), null, 404);
        var total = new BigDecimal("2000.00");
        var data = new com.renovar.canteiro.io.receivables.application.ContractBillingPdfGenerator.Data(
                f.companyId(), f.contractId(), "Synthetic", "123", null, "Client", "Work", "Contract",
                "ACTIVE", CurrencyCode.BRL, Instant.now(),
                new com.renovar.canteiro.io.contracts.domain.ContractNetAmount(total, BigDecimal.ZERO, total),
                BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, "1");
        for (int i = 0; i < 4; i++) {
            measureDue(f, "due");
            measure("detail", () -> {
                var detail = call(f.userId(), get(BILLING + "/" + f.contractId()), null, 200);
                assertEquals(2000, detail.get("allocations").size());
                assertEquals("BRL", detail.get("currency").asText());
                assertEquals("0.00", detail.get("receivedAmount").asText());
                for (var line : detail.get("allocations")) {
                    assertEquals("OPEN", line.get("receivableFinancialStatus").asText());
                    assertEquals("0.00", line.get("registeredInvoiceAmount").asText());
                }
                assertEquals("2000.00", detail.get("activeAllocatedAmount").asText());
                assertEquals("0.00", detail.get("availableAmount").asText());
            });
            measure("pdf", () -> tx.executeWithoutResult(status -> {
                try {
                    var result = generator.write(data, report, java.io.OutputStream.nullOutputStream());
                    assertEquals(1, result.serviceRows());
                    assertTrue(result.pages() > 10);
                } catch (java.io.IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            }));
        }
        tx.executeWithoutResult(status -> {
            try {
                assertEquals(0, report.writeOpenCharges(f.companyId(), other.contractId(),
                        row -> org.junit.jupiter.api.Assertions.fail("Foreign charge")));
                var references = new java.util.HashSet<String>();
                long count = report.writeOpenCharges(f.companyId(), f.contractId(), row -> {
                    assertTrue(references.add(row.reference()));
                    assertEquals(new BigDecimal("1.00"), row.outstanding());
                    assertEquals(0L, row.invoiceCount());
                });
                assertEquals(2000, count);
                assertEquals(2000, references.size());
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
    }

    @Autowired private org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Autowired private org.testcontainers.postgresql.PostgreSQLContainer postgres;

    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named = "PRE1_DUE", matches = "true")
    void compareDueStatistics() throws Throwable {
        try (var connection = jdbc.getDataSource().getConnection()) {
            assertEquals(postgres.getJdbcUrl().split("[?]")[0], connection.getMetaData().getURL().split("[?]")[0]);
        }
        var tx = new TransactionTemplate(transactionManager);
        var f = tx.execute(status -> fixture(CurrencyCode.BRL, AccessAction.READ));
        tx.execute(status -> fixture(CurrencyCode.USD, AccessAction.READ));
        grantBilling(f.userId(), f.companyId());
        var warmup = call(f.userId(), get("/api/v1/company/cash-flow/due"), null, 200);
        var through = LocalDate.parse(warmup.get("dueThrough").asText());
        for (String phase : java.util.List.of("loaded", "analyzed")) {
            if (phase.equals("analyzed")) {
                jdbc.execute("ANALYZE receivable, billing_installment, contract, obra, final_customer, "
                        + "receivable_settlement, tax_obligation, receivable_credit");
            }
            explainDue(phase, f.companyId(), through);
            for (int i = 0; i < 6; i++) measureDue(f, phase);
        }
    }

    private void explainDue(String phase, UUID company, LocalDate through) {
        String from = (String) org.springframework.test.util.ReflectionTestUtils.getField(
                com.renovar.canteiro.io.receivables.infrastructure.persistence.JpaReceivableRepository.class, "READ_FROM");
        String query = "select r.id, c.currency, r.due_on, r.original_amount, withholding.amount, cash.amount, credit.amount, r.status "
                + from.replace(":company", "?") + " and r.due_on<=? and r.status not in ('CANCELLED','RENEGOTIATED')";
        LOG.info("PRE1 plan {}", phase);
        jdbc.queryForList("EXPLAIN (ANALYZE, BUFFERS, TIMING OFF) " + query, String.class, company, through)
                .forEach(line -> LOG.info("{}", line.replace(company.toString(), "<tenant>")));
    }

    private void measureDue(Fixture f, String label) throws Throwable {
        measure(label, () -> {
            var due = call(f.userId(), get("/api/v1/company/cash-flow/due"), null, 200);
            var brl = due.get("totalsByCurrency").get(0);
            assertEquals("BRL", brl.get("currency").asText());
            var overdue = brl.get("receivables").get("overdue");
            assertEquals("2000.00", overdue.get("amount").asText());
            assertEquals(2000, overdue.get("titleCount").asInt());
        });
    }

    private void measure(String label, org.junit.jupiter.api.function.Executable action) throws Throwable {
        var bean = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        long bytes = bean.getCurrentThreadAllocatedBytes();
        long start = System.nanoTime();
        action.execute();
        LOG.info("PRE1 {} {} ms {} KiB", label, (System.nanoTime() - start) / 1000000,
                (bean.getCurrentThreadAllocatedBytes() - bytes) / 1024);
    }
    private JsonNode call(UUID actor, MockHttpServletRequestBuilder request, Object body, int expected) throws Exception {
        request.with(jwt().jwt(token -> token.subject(actor.toString())));
        if (body != null) request.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
        var response = mvc.perform(request).andExpect(status().is(expected));
        if (expected >= 400) response.andExpect(content().contentTypeCompatibleWith("application/problem+json")).andExpect(jsonPath("$.correlationId").isNotEmpty());
        return json.readTree(response.andReturn().getResponse().getContentAsString());
    }
    private Receivable title(UUID company, UUID contract, String reference, String amount) {
        var installment = installments.save(BillingInstallment.createApproved(company, contract, reference, null, null, LocalDate.of(2026, 11, 1)));
        return titles.save(Receivable.create(company, contract, installment.getId(), UUID.randomUUID(), reference, null,
                LocalDate.of(2026, 10, 1), LocalDate.of(2026, 11, 1), new BigDecimal(amount)));
    }
    private UUID actor(UUID company, AccessAction... receiptActions) {
        User user = User.create(UUID.randomUUID() + "@example.test", UserType.COMPANY);
        user.activate("synthetic-hash", Instant.parse("2026-10-01T00:00:00Z")); user = users.save(user);
        memberships.save(CompanyUser.create(user.getId(), company));
        var role = roles.save(Role.create(company, "R-" + UUID.randomUUID(), null));
        userRoles.save(UserRole.create(user.getId(), role.getId(), company));
        for (AccessAction action : receiptActions) rolePermissions.save(RolePermission.create(role.getId(), permissions.findByModuleAndAction(AccessModule.RECEIVABLES, action).orElseThrow().getId()));
        return user.getId();
    }
    private void grantBilling(UUID actor, UUID company) {
        var role = userRoles.findByUserIdAndCompanyId(actor, company).getFirst();
        rolePermissions.save(RolePermission.create(role.getRoleId(), permissions.findByModuleAndAction(AccessModule.BILLING, AccessAction.READ).orElseThrow().getId()));
    }
    private Fixture fixture(CurrencyCode currency, AccessAction... receiptActions) {
        String unique = UUID.randomUUID().toString();
        var company = companies.save(Company.create("Synthetic company", null, Long.toUnsignedString(UUID.randomUUID().getLeastSignificantBits()), unique + "@example.test", null, null, null));
        var customer = customers.save(FinalCustomer.create(company.getId(), FinalCustomerType.LEGAL, "Synthetic customer", "12345678000195"));
        var work = works.save(Work.create(company.getId(), customer.getId(), "Work", null, WorkExecutionLocationType.FINAL_CUSTOMER_LOCATION, null, WorkStatus.ACTIVE, null, null, null));
        var contract = contracts.save(Contract.create(company.getId(), work.getId(), "CONTRACT", ContractPricingMode.FIXED, null, "Contract", ContractStatus.ACTIVE, null, null, null, currency));
        int count = currency == CurrencyCode.BRL ? 2000 : 1;
        var service = services.save(ContractService.create(company.getId(), contract.getId(), "Service", null,
                ContractServiceStatus.ACTIVE, BigDecimal.ONE, BigDecimal.valueOf(count)));
        for (int i = 0; i < count; i++) {
            var title = title(company.getId(), contract.getId(), "PARCEL-" + i, "1.00");
            allocations.save(BillingAllocation.createService(company.getId(), title.getBillingInstallmentId(),
                    contract.getId(), service.getId(), BigDecimal.ONE).activate());
        }
        return new Fixture(company.getId(), actor(company.getId(), receiptActions), contract.getId());
    }

    private record Fixture(UUID companyId, UUID userId, UUID contractId) {}
}
