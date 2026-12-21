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
import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.identity.application.PasswordHasher;
import com.renovar.canteiro.io.identity.domain.CompanyUser;
import com.renovar.canteiro.io.identity.domain.CompanyUserRepository;
import com.renovar.canteiro.io.identity.domain.PlatformUser;
import com.renovar.canteiro.io.identity.domain.PlatformUserRepository;
import com.renovar.canteiro.io.identity.domain.PlatformUserRole;
import com.renovar.canteiro.io.identity.domain.User;
import com.renovar.canteiro.io.identity.domain.UserRepository;
import com.renovar.canteiro.io.identity.domain.UserType;
import com.renovar.canteiro.io.platform.catalog.domain.CatalogPriceQuote;
import com.renovar.canteiro.io.platform.catalog.domain.CatalogPricingSource;
import com.renovar.canteiro.io.platform.company.domain.Company;
import com.renovar.canteiro.io.platform.company.domain.CompanyRepository;
import com.renovar.canteiro.io.platform.subscription.application.PaymentGateway;
import com.renovar.canteiro.io.platform.subscription.application.PaymentGatewayBillingMethod;
import com.renovar.canteiro.io.platform.subscription.application.PaymentGatewayChargeRequest;
import com.renovar.canteiro.io.platform.subscription.application.PaymentGatewayChargeResult;
import com.renovar.canteiro.io.platform.subscription.application.PaymentGatewayChargeStatus;
import com.renovar.canteiro.io.platform.subscription.application.PaymentGatewayCustomerResult;
import com.renovar.canteiro.io.platform.subscription.application.SubscriptionBillingCycleService;
import com.renovar.canteiro.io.platform.subscription.application.SubscriptionDunningService;
import com.renovar.canteiro.io.platform.subscription.application.SubscriptionTrialService;
import com.renovar.canteiro.io.platform.subscription.domain.PaymentGatewayProviderCode;
import com.renovar.canteiro.io.platform.subscription.domain.PlatformCharge;
import com.renovar.canteiro.io.platform.subscription.domain.PlatformChargeRepository;
import com.renovar.canteiro.io.platform.subscription.domain.PlatformChargeStatus;
import com.renovar.canteiro.io.platform.subscription.domain.Subscription;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionBillingRepository;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionRepository;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionStatus;
import com.renovar.canteiro.io.shared.infrastructure.pdf.ReceiptPdf;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
class SubscriptionBillingApiIntegrationTest extends AbstractPostgresIntegrationTest {
    private static final PaymentGatewayProviderCode CYCLE_PROVIDER = new PaymentGatewayProviderCode("CYCLE_TEST");
    private static final PaymentGatewayProviderCode OTHER_PROVIDER = new PaymentGatewayProviderCode("TEST_GATEWAY");
    private static final ZoneId BRAZIL = ZoneId.of("America/Sao_Paulo");

    @Autowired MockMvc mvc;
    @Autowired CompanyRepository companies;
    @Autowired SubscriptionRepository subscriptions;
    @Autowired PlatformChargeRepository charges;
    @Autowired SubscriptionBillingRepository billing;
    @Autowired SubscriptionDunningService dunning;
    @Autowired UserRepository users;
    @Autowired PlatformUserRepository platformUsers;
    @Autowired CompanyUserRepository memberships;
    @Autowired RoleRepository roles;
    @Autowired PermissionRepository permissions;
    @Autowired RolePermissionRepository rolePermissions;
    @Autowired UserRoleRepository userRoles;
    @Autowired PasswordHasher hasher;
    @Autowired TransactionTemplate transactions;
    @Autowired AuditEventRecorder audits;
    @Autowired JdbcTemplate jdbc;
    @Autowired Clock clock;
    @Autowired SubscriptionTrialService trials;
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void subscriberSeesInvoicesEvenWhenBlockedAndPlatformRecordsManualPaymentWithProofAndReceipt() throws Exception {
        when(selfGateway.providerCode()).thenReturn(CYCLE_PROVIDER);
        LocalDate today = LocalDate.now(clock);
        Company company = companies.save(Company.create("Construtora Assinante Ltda.", "Assinante", "12345678000195".substring(0, 6) + uniqueDigits(8),
                "assinante-" + UUID.randomUUID() + "@example.com", null, null, null));
        Subscription subscription = Subscription.create(company.getId(), new CatalogPriceQuote(Set.of(UUID.randomUUID()), new BigDecimal("99.90"),
                today.minusDays(30), CatalogPricingSource.INDIVIDUAL_PLANS, null));
        subscription.startTrial(today.minusDays(Subscription.TRIAL_DAYS));
        subscription.advanceTrial(today);
        subscription = subscriptions.save(subscription);
        assertEquals(SubscriptionStatus.AWAITING_PAYMENT, subscription.getStatus());
        UUID companyUser = companyUser(company.getId(), AccessModule.COMPANY, AccessAction.READ);
        UUID noPermission = companyUser(company.getId(), AccessModule.CUSTOMERS, AccessAction.READ);
        UUID owner = platformUser(PlatformUserRole.PLATFORM_OWNER);

        // (a) mensalidade gerada no gateway, com link de pagamento, uma vez por mês
        PaymentGateway gateway = mock(PaymentGateway.class);
        when(gateway.providerCode()).thenReturn(CYCLE_PROVIDER);
        when(gateway.createCustomer(any())).thenAnswer(call -> new PaymentGatewayCustomerResult("cus_" + UUID.randomUUID()));
        when(gateway.createCharge(any(PaymentGatewayChargeRequest.class))).thenAnswer(call -> new PaymentGatewayChargeResult(
                "pay_" + UUID.randomUUID(), PaymentGatewayChargeStatus.PENDING, "https://sandbox.asaas.com/i/" + UUID.randomUUID()));
        @SuppressWarnings("unchecked") ObjectProvider<PaymentGateway> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(gateway);
        var cycle = new SubscriptionBillingCycleService(provider, billing, charges, transactions, audits, clock, trials, PaymentGatewayBillingMethod.BANK_SLIP);
        cycle.generateDueCharges();
        cycle.generateDueCharges();
        var cycleCharges = jdbc.queryForList("select id, due_date, amount, idempotency_key from platform_charge where subscription_id=?", subscription.getId());
        assertEquals(1, cycleCharges.size());
        assertEquals(today.plusDays(3), ((java.sql.Date) cycleCharges.getFirst().get("due_date")).toLocalDate());
        assertTrue(((String) cycleCharges.getFirst().get("idempotency_key")).endsWith(java.time.YearMonth.from(today).toString()));
        assertTrue(billing.gatewayCustomer(company.getId(), "CYCLE_TEST").isPresent());
        UUID cycleChargeId = (UUID) cycleCharges.getFirst().get("id");
        assertEquals(1, jdbc.queryForObject("select count(*) from audit_event where company_id=? and entity_type='PlatformCharge' and actor_type='SYSTEM'",
                Integer.class, company.getId()));

        // (b) o assinante vê plano e fatura com link
        call(noPermission, get("/api/v1/company/subscription"), 403);
        var overview = call(companyUser, get("/api/v1/company/subscription"), 200);
        assertEquals("99.90", overview.at("/subscription/monthlyAmount").asText());
        assertEquals("FULL", overview.path("accessLevel").asText());
        assertEquals(cycleChargeId.toString(), overview.at("/charges/0/id").asText());
        assertTrue(overview.at("/charges/0/paymentUrl").asText().startsWith("https://sandbox.asaas.com/i/"));
        assertFalse(overview.at("/charges/0/receiptAvailable").asBoolean());
        assertEquals("PLATFORM_RECEIPT_ONLY_FOR_PAID", call(companyUser, get("/api/v1/company/subscription/charges/" + cycleChargeId + "/receipt"), 409).path("reason").asText());

        // empresa bloqueada por fatura vencida continua vendo as faturas
        PlatformCharge overdue = charges.save(PlatformCharge.create(company.getId(), subscription.getId(), OTHER_PROVIDER, "overdue-" + UUID.randomUUID(),
                "cus_old", "pay_" + UUID.randomUUID(), PaymentGatewayBillingMethod.PIX, new BigDecimal("99.90"), today.minusDays(40), PlatformChargeStatus.PENDING));
        dunning.evaluateCompany(company.getId());
        mvc.perform(get("/api/v1/company/bank-accounts").with(jwt().jwt(t -> t.subject(companyUser.toString()))))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("bloqueado por fatura vencida")));
        var blocked = call(companyUser, get("/api/v1/company/subscription"), 200);
        assertEquals("BLOCKED", blocked.path("accessLevel").asText());
        assertEquals("OVERDUE", blocked.at("/charges/1/status").asText());

        // (e) painel de inadimplência só para o dono da plataforma
        call(platformUser(PlatformUserRole.PLATFORM_SUPPORT), get("/api/v1/platform/subscriptions/delinquency"), 403);
        JsonNode debtor = debtor(call(owner, get("/api/v1/platform/subscriptions/delinquency"), 200), company.getId());
        assertEquals("99.90", debtor.path("outstandingAmount").asText());
        assertEquals(40, debtor.path("maxDaysOverdue").asInt());
        assertEquals("99.90", debtor.at("/aging/from31To60").asText());
        assertEquals("BLOCKED", debtor.path("accessLevel").asText());

        // (c) pagamento feito fora do gateway, com comprovante
        String manualPath = "/api/v1/platform/subscriptions/charges/" + overdue.getId() + "/manual-payments";
        byte[] proof = ReceiptPdf.render(new ReceiptPdf.Document("Comprovante", null, null, "Pix recebido", List.of(), null));
        LocalDate paidOn = LocalDate.now(clock.withZone(BRAZIL)).minusDays(1);
        upload(owner, manualPath, paidOn, "50.00", proof, 400);
        upload(platformUser(PlatformUserRole.PLATFORM_SUPPORT), manualPath, paidOn, "99.90", proof, 403);
        var payment = json.readTree(upload(owner, manualPath, paidOn, "99.90", proof, 201));
        assertTrue(payment.path("hasProof").asBoolean());
        assertFalse(payment.path("gatewaySynced").asBoolean());
        assertEquals(PlatformChargeStatus.CONFIRMED, charges.findById(overdue.getId()).orElseThrow().getStatus());
        assertEquals("PLATFORM_CHARGE_NOT_PAYABLE", json.readTree(upload(owner, manualPath, paidOn, "99.90", proof, 409)).path("reason").asText());
        byte[] downloaded = mvc.perform(get("/api/v1/platform/subscriptions/charges/" + overdue.getId() + "/manual-payment/proof")
                .with(jwt().jwt(t -> t.subject(owner.toString())))).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        assertTrue(Arrays.equals(proof, downloaded));
        assertEquals(1, jdbc.queryForObject("select count(*) from audit_event where company_id=? and entity_type='PlatformCharge' and action='UPDATE' and actor_type='PLATFORM_USER'",
                Integer.class, company.getId()));
        var released = call(companyUser, get("/api/v1/company/subscription"), 200);
        assertEquals("FULL", released.path("accessLevel").asText());
        assertTrue(released.at("/charges/1/paidManually").asBoolean());
        assertEquals(paidOn.toString(), released.at("/charges/1/paidOn").asText());
        assertTrue(debtor(call(owner, get("/api/v1/platform/subscriptions/delinquency"), 200), company.getId()) == null);

        // (d) recibo da fatura paga
        byte[] receipt = mvc.perform(get("/api/v1/company/subscription/charges/" + overdue.getId() + "/receipt")
                        .with(jwt().jwt(t -> t.subject(companyUser.toString()))))
                .andExpect(status().isOk()).andExpect(content().contentType("application/pdf")).andReturn().getResponse().getContentAsByteArray();
        String text;
        try (var document = org.apache.pdfbox.Loader.loadPDF(receipt)) { text = new org.apache.pdfbox.text.PDFTextStripper().getText(document).replaceAll("\\s+", " "); }
        assertTrue(text.contains("Recebemos de Construtora Assinante Ltda."), text);
        assertTrue(text.contains("noventa e nove reais e noventa centavos"), text);
        assertTrue(text.contains("Pix"), text);
        mvc.perform(get("/api/v1/platform/subscriptions/charges/" + overdue.getId() + "/receipt").with(jwt().jwt(t -> t.subject(owner.toString()))))
                .andExpect(status().isOk());
        assertEquals(1, jdbc.queryForObject("select count(*) from audit_event where company_id=? and entity_type='PlatformCharge' and action='EXPORT'",
                Integer.class, company.getId()));
        call(companyUser, get("/api/v1/company/subscription/charges/" + UUID.randomUUID() + "/receipt"), 404);
    }

    @Test
    void trialUpgradeAndCancellationPreserveDatesHistoryAndOwnerAccess() throws Exception {
        UUID first = servicePlan("Base", "99.90");
        UUID second = servicePlan("Plus", "110.00");
        UUID bundle = UUID.randomUUID();
        jdbc.update("insert into plan_bundle(id,code,name) values (?,?,'Pacote')", bundle, "B" + uniqueDigits(12));
        for (var plan : List.of(first, second)) {
            jdbc.update("insert into plan_bundle_item(id,plan_bundle_id,plan_id) values (?,?,?)", UUID.randomUUID(), bundle, plan);
        }
        jdbc.update("insert into plan_bundle_price(id,plan_bundle_id,amount,valid_from) values (?,?,149.90,current_date-1)",
                UUID.randomUUID(), bundle);
        var a = subscriber(first, false);
        var b = subscriber(first, false);
        UUID staff = companyUser(a.company(), AccessModule.COMPANY, AccessAction.READ);
        String company = "/api/v1/company/subscription/requests";
        var history = call(a.owner(),get(company),200);
        assertTrue(history.path("canManage").asBoolean());
        assertTrue(history.path("canCancel").asBoolean());
        String end = history.path("periodEndExclusive").asText();
        assertEquals(LocalDate.now(clock).plusDays(14).toString(),end);
        assertFalse(call(staff,get(company),200).path("canManage").asBoolean());
        String change = upgrade(a,offer(history,second));
        call(staff,postJson(company,change),403);
        call(b.owner(),postJson(company,change),404);
        call(a.owner(),postJson(company,change.replace("true","false")),400);
        var created = call(a.owner(),postJson(company,change),200);
        assertEquals("110.00", created.path("monthlyAmount").asText());
        assertEquals("0.00",created.path("proratedAmount").asText());
        assertTrue(created.path("chargeId").isNull());
        call(a.owner(),postJson(company,change),409);
        assertTrue(call(staff,get(company),200).path("requests").isEmpty());
        assertTrue(call(b.owner(),get(company),200).path("requests").isEmpty());
        var updated = call(a.owner(),get(company),200);
        assertEquals(end,updated.path("periodEndExclusive").asText());
        assertTrue(offer(updated,first)==null);
        var pack = call(a.owner(),postJson(company,upgrade(a,offer(updated,bundle))),200);
        assertEquals(2,pack.path("plans").size());
        String cancel = cancel(a,end);
        call(a.owner(),postJson(company,cancel.replace(end,"2020-01-01")),409);
        var cancellation = call(a.owner(),postJson(company,cancel),200);
        assertEquals(end,cancellation.path("effectiveOn").asText());
        assertTrue(cancellation.path("monthlyAmount").isNull());
        assertTrue(cancellation.path("plans").isEmpty());
        call(a.owner(),postJson(company,cancel),409);
        var platformView = call(platformUser(PlatformUserRole.PLATFORM_OWNER),get("/api/v1/platform/companies/"+a.company()),200);
        var changes = platformView.at("/subscriptions/0/changes");
        assertEquals(3,changes.size());
        assertEquals("CANCEL",changes.path(0).path("type").asText());
        assertEquals(end,changes.path(0).path("effectiveOn").asText());
        assertTrue(changes.path(0).path("monthlyAmount").isNull());
        assertEquals("CHANGE_PLAN",changes.path(1).path("type").asText());
        assertEquals("149.90",changes.path(1).path("monthlyAmount").asText());
        assertEquals("0.00",changes.path(2).path("proratedAmount").asText());
        assertTrue(call(platformUser(PlatformUserRole.PLATFORM_OWNER),get("/api/v1/platform/companies/"+b.company()),200)
                .at("/subscriptions/0/changes").isEmpty());
        var overview = call(a.owner(),get("/api/v1/company/subscription"),200);
        assertEquals("149.90",overview.at("/subscription/monthlyAmount").asText());
        assertEquals("FULL",overview.path("accessLevel").asText());
        assertTrue(overview.path("charges").isEmpty());
        assertEquals(3,jdbc.queryForObject("""
                select count(*) from audit_event where company_id=? and entity_type='SubscriptionServiceRequest'
                """, Integer.class,a.company()));
        charges.save(PlatformCharge.create(b.company(), b.subscription(), OTHER_PROVIDER, "late-" + UUID.randomUUID(),
                "cus_old", "pay_" + UUID.randomUUID(), PaymentGatewayBillingMethod.PIX, new BigDecimal("99.90"),
                LocalDate.now(clock).minusDays(30), PlatformChargeStatus.PENDING));
        assertFalse(call(b.owner(),get(company),200).path("canManage").asBoolean());
        call(b.owner(),postJson(company,cancel(b,end)),403);
    }

    @org.springframework.test.context.bean.override.mockito.MockitoBean PaymentGateway selfGateway;

    @Test
    void paidUpgradeChargesOnlyTheRemainingCalendarDaysAndPreventsFeatureLoss() throws Exception {
        var first = servicePlan("Origem","99.90");
        var plus = servicePlan("Superior","199.90");
        var missing = servicePlan("Sem módulos","299.90");
        UUID feature=UUID.randomUUID();
        jdbc.update("insert into plan_feature(id,code,feature_type,name) values (?,?,'MODULE','Financeiro')",
                feature,"F"+uniqueDigits(12));
        for (UUID plan:List.of(first,plus)) jdbc.update(
                "insert into plan_feature_assignment(id,plan_id,plan_feature_id) values (?,?,?)",UUID.randomUUID(),plan,feature);
        var a = subscriber(first,true);
        LocalDate today = LocalDate.now(clock);
        LocalDate start = today.minusDays(7);
        String path = "/api/v1/company/subscription/requests";
        assertFalse(call(a.owner(),get(path),200).path("canManage").asBoolean());
        cycle(a,start,PlatformChargeStatus.CONFIRMED);
        var history = call(a.owner(),get(path),200);
        assertTrue(offer(history,missing)==null);
        var upgrade = offer(history,plus);
        LocalDate end = start.plusMonths(1);
        var amount = new BigDecimal("100.00").multiply(BigDecimal.valueOf(java.time.temporal.ChronoUnit.DAYS.between(today,end)))
                .divide(BigDecimal.valueOf(java.time.temporal.ChronoUnit.DAYS.between(start,end)),2,java.math.RoundingMode.HALF_UP);
        assertEquals(amount.toPlainString(),upgrade.path("proratedAmount").asText());
        when(selfGateway.providerCode()).thenReturn(CYCLE_PROVIDER);
        when(selfGateway.createCustomer(any())).thenAnswer(call -> new PaymentGatewayCustomerResult("cus_" + UUID.randomUUID()));
        when(selfGateway.createCharge(any(PaymentGatewayChargeRequest.class))).thenAnswer(call -> new PaymentGatewayChargeResult(
                "pay_" + UUID.randomUUID(), PaymentGatewayChargeStatus.PENDING, "https://sandbox.asaas.com/i/" + UUID.randomUUID()));
        String body=upgrade(a,upgrade);
        JsonNode result;
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var barrier = new java.util.concurrent.CyclicBarrier(2);
            java.util.concurrent.Callable<org.springframework.mock.web.MockHttpServletResponse> send = () -> {
                barrier.await(10, java.util.concurrent.TimeUnit.SECONDS);
                return mvc.perform(postJson(path,body).with(jwt().jwt(t -> t.subject(a.owner().toString()))))
                        .andReturn().getResponse();
            };
            var runs = pool.invokeAll(List.of(send, send));
            var responses = List.of(runs.get(0).get(), runs.get(1).get());
            assertEquals(List.of(200,409), responses.stream().map(r -> r.getStatus()).sorted().toList());
            result = json.readTree(responses.stream().filter(r -> r.getStatus()==200).findFirst()
                    .orElseThrow().getContentAsString());
        }
        assertEquals(amount.toPlainString(),result.path("proratedAmount").asText());
        assertFalse(result.path("chargeId").isNull());
        call(a.owner(),postJson(path,body),409);
        org.mockito.Mockito.verify(selfGateway,org.mockito.Mockito.times(1)).createCharge(any(PaymentGatewayChargeRequest.class));
        assertEquals(1,jdbc.queryForObject("select count(*) from platform_charge where company_id=? and idempotency_key like 'subscription-upgrade-%'",Integer.class,a.company()));
        var afterUpgrade = call(a.owner(),get("/api/v1/company/subscription"),200);
        assertEquals("199.90",afterUpgrade.at("/subscription/monthlyAmount").asText());
        // A troca de plano escolhida pelo assinante não mexe na garantia de 12 meses do preço.
        assertEquals(start.plusMonths(Subscription.PRICE_GUARANTEE_MONTHS).minusDays(1).toString(),
                afterUpgrade.at("/subscription/priceGuaranteedUntil").asText());
        assertThrows(org.springframework.dao.DataAccessException.class, () -> jdbc.update(
                "update subscription set price_guaranteed_until = price_guaranteed_until + 30 where id = ?", a.subscription()));
        cycle(a,end,PlatformChargeStatus.PENDING);
        assertFalse(call(a.owner(),get(path),200).path("canManage").asBoolean());
        assertTrue(call(a.owner(),get(path),200).path("canCancel").asBoolean());
        call(a.owner(),postJson(path,cancel(a,end.toString())),409);
        when(selfGateway.cancelPendingRenewal(any(),any())).thenReturn(true);
        call(a.owner(),postJson(path,cancel(a,end.toString())),200);
        assertEquals(end.toString(),call(a.owner(),get(path),200).path("cancelOn").asText());
    }

    @Test
    void monthlyToAnnualStartsAtTheEndOfThePaidMonthWithoutCreditAndReplacesTheIssuedRenewal() throws Exception {
        var base = servicePlan("Mensal", "100.00", "1000.00");
        var plus = servicePlan("Superior anual", "150.00", "1500.00");
        var monthlyOnly = servicePlan("Sem anual", "180.00");
        var a = subscriber(base, true);
        LocalDate today = LocalDate.now(clock);
        LocalDate start = today.minusDays(7);
        LocalDate end = start.plusMonths(1);
        String path = "/api/v1/company/subscription/requests";
        cycle(a, start, PlatformChargeStatus.CONFIRMED);

        var history = call(a.owner(), get(path), 200);
        assertEquals("MONTHLY", history.path("billingPeriod").asText());
        var annual = offer(history, base, "CHANGE_PERIOD");
        assertEquals("ANNUAL", annual.path("billingPeriod").asText());
        assertEquals("1000.00", annual.path("annualAmount").asText());
        assertEquals("0.00", annual.path("proratedAmount").asText());
        assertEquals(end.toString(), annual.path("startsOn").asText());
        assertEquals("ANNUAL", offer(history, plus, "CHANGE_PERIOD").path("billingPeriod").asText());
        assertEquals("MONTHLY", offer(history, plus, "CHANGE_PLAN").path("billingPeriod").asText());
        assertTrue(offer(history, monthlyOnly, "CHANGE_PERIOD") == null);
        assertFalse(offer(history, monthlyOnly, "CHANGE_PLAN") == null);

        // A mensalidade seguinte já emitida dá lugar ao anual: upgrade imediato some, o anual continua disponível.
        cycle(a, end, PlatformChargeStatus.PENDING);
        history = call(a.owner(), get(path), 200);
        assertTrue(offer(history, plus, "CHANGE_PLAN") == null);
        annual = offer(history, base, "CHANGE_PERIOD");
        assertEquals(end.toString(), annual.path("startsOn").asText());
        String body = change(a, annual, "CHANGE_PERIOD");
        call(a.owner(), postJson(path, change(a, annual, "CHANGE_PLAN")), 409);
        when(selfGateway.providerCode()).thenReturn(CYCLE_PROVIDER);
        when(selfGateway.cancelPendingRenewal(any(), any())).thenReturn(true);
        var created = call(a.owner(), postJson(path, body), 200);
        assertEquals("CHANGE_PERIOD", created.path("type").asText());
        assertEquals(end.toString(), created.path("effectiveOn").asText());
        assertEquals("ANNUAL", created.path("billingPeriod").asText());
        assertEquals("1000.00", created.path("annualAmount").asText());
        assertEquals("0.00", created.path("proratedAmount").asText());
        assertTrue(created.path("chargeId").isNull());
        org.mockito.Mockito.verify(selfGateway).cancelPendingRenewal(any(),
                org.mockito.ArgumentMatchers.eq("subscription-cycle-" + a.subscription() + "-" + java.time.YearMonth.from(end)));
        assertEquals("CANCELLED", jdbc.queryForObject("select status from platform_charge where idempotency_key=?", String.class,
                "subscription-cycle-" + a.subscription() + "-" + java.time.YearMonth.from(end)));
        call(a.owner(), postJson(path, body), 409);

        var scheduled = call(a.owner(), get(path), 200);
        assertEquals("MONTHLY", scheduled.path("billingPeriod").asText());
        assertEquals("ANNUAL", scheduled.path("scheduledBillingPeriod").asText());
        assertEquals(end.toString(), scheduled.path("scheduledChangeOn").asText());
        assertEquals(end.toString(), scheduled.path("periodEndExclusive").asText());
        assertFalse(scheduled.path("canManage").asBoolean());
        assertTrue(scheduled.path("offers").isEmpty());
        assertTrue(scheduled.path("canCancel").asBoolean());
        var overview = call(a.owner(), get("/api/v1/company/subscription"), 200);
        assertEquals("MONTHLY", overview.at("/subscription/billingPeriod").asText());
        assertTrue(overview.at("/subscription/annualAmount").isNull());

        // Sem crédito: a primeira anuidade sai no fim do mês já pago, pelo valor anual cheio, uma única vez.
        var gateway = cycleGateway();
        cycleService(gateway, today).generateDueCharges();
        cycleService(gateway, end.minusDays(5)).generateDueCharges();
        cycleService(gateway, end.minusDays(4)).generateDueCharges();
        var annualCharges = jdbc.queryForList("select amount,due_date from platform_charge where idempotency_key=?",
                "subscription-annual-" + a.subscription() + "-" + java.time.YearMonth.from(end));
        assertEquals(1, annualCharges.size());
        assertEquals(0, new BigDecimal("1000.00").compareTo((BigDecimal) annualCharges.getFirst().get("amount")));
        assertEquals(end, ((java.sql.Date) annualCharges.getFirst().get("due_date")).toLocalDate());
        assertEquals(1, jdbc.queryForObject("select count(*) from platform_charge where subscription_id=? and status<>'CANCELLED'"
                + " and idempotency_key not like 'subscription-cycle-%-" + java.time.YearMonth.from(start) + "'", Integer.class, a.subscription()));
        var platformView = call(platformUser(PlatformUserRole.PLATFORM_OWNER), get("/api/v1/platform/companies/" + a.company()), 200);
        assertEquals("CHANGE_PERIOD", platformView.at("/subscriptions/0/changes/0/type").asText());
        assertEquals("ANNUAL", platformView.at("/subscriptions/0/changes/0/billingPeriod").asText());
        assertEquals("1000.00", platformView.at("/subscriptions/0/changes/0/annualAmount").asText());
        assertEquals("MONTHLY", platformView.at("/subscriptions/0/billingPeriod").asText());
    }

    @Test
    void upgradesAnnualPlanForRemainingDaysOnly() throws Exception {
        var base = servicePlan("Anual", "100.00", "1000.00");
        var plus = servicePlan("Maior", "200.00", "2000.00");
        var a = subscriber(base, true);
        var year = annualCycle(a, base, PlatformChargeStatus.CONFIRMED);
        String path = "/api/v1/company/subscription/requests";
        var upgrade = offer(call(a.owner(), get(path), 200), plus, "CHANGE_PLAN");
        var days = java.time.temporal.ChronoUnit.DAYS;
        var expected = BigDecimal.valueOf(1000 * days.between(LocalDate.now(clock), year.end()))
                .divide(BigDecimal.valueOf(days.between(year.start(), year.end())), 2, java.math.RoundingMode.HALF_UP);
        assertEquals(expected.toPlainString(), upgrade.path("proratedAmount").asText());
        when(selfGateway.providerCode()).thenReturn(CYCLE_PROVIDER);
        when(selfGateway.createCustomer(any())).thenAnswer(call -> new PaymentGatewayCustomerResult("cus_" + UUID.randomUUID()));
        when(selfGateway.createCharge(any(PaymentGatewayChargeRequest.class))).thenAnswer(call -> new PaymentGatewayChargeResult(
                "pay_" + UUID.randomUUID(), PaymentGatewayChargeStatus.PENDING, "https://sandbox.asaas.com/i/" + UUID.randomUUID()));
        var created = call(a.owner(), postJson(path, change(a, upgrade, "CHANGE_PLAN")), 200);
        assertEquals("ANNUAL", created.path("billingPeriod").asText());
        var after = call(a.owner(), get(path), 200);
        assertEquals(year.end().toString(), after.path("periodEndExclusive").asText());
        assertTrue(offer(after, base, "CHANGE_PLAN") == null);
    }

    @Test
    void rejectsAStaleSeatQuoteAndNeverOffersLessCapacityEvenForHigherPrices() throws Exception {
        String path = "/api/v1/company/subscription/requests";
        var base = servicePlan("Base", "99.90", "999.00");
        var higher = servicePlan("Mais", "179.90", "1799.00");
        var limits = java.util.Arrays.asList(2, 5, 10, 20, null);
        for (Integer cap : limits) {
            jdbc.update("update plan set user_limit=? where id=?", cap, base);
            for (boolean annual : List.of(false, true)) {
                var a = subscriber(base, annual);
                if (annual) annualCycle(a, base, PlatformChargeStatus.CONFIRMED);
                for (Integer next : limits) {
                    if (java.util.Objects.equals(cap, next)) continue;
                    jdbc.update("update plan set user_limit=? where id=?", next, higher);
                    var option = offer(call(a.owner(), get(path), 200), higher, "CHANGE_PLAN");
                    assertEquals(next == null || (cap != null && next > cap), option != null);
                }
            }
        }
        jdbc.update("update plan set user_limit=2 where id=?", base);
        jdbc.update("update plan set user_limit=10 where id=?", higher);
        var customer = subscriber(base, false);
        var old = offer(call(customer.owner(), get(path), 200), higher, "CHANGE_PLAN");
        jdbc.update("update plan set user_limit=5 where id=?", higher);
        call(customer.owner(), postJson(path, change(customer, old, "CHANGE_PLAN")), 409);
    }

    @Test
    void annualToMonthlyIsScheduledAfterTheWholeYearAndBillsMonthlyOnlyFromThen() throws Exception {
        var base = servicePlan("Anual", "100.00", "1000.00");
        var plus = servicePlan("Maior", "200.00", "2000.00");
        var a = subscriber(base, true);
        var annual = annualCycle(a, base, PlatformChargeStatus.CONFIRMED);
        String path = "/api/v1/company/subscription/requests";

        var history = call(a.owner(), get(path), 200);
        assertEquals("ANNUAL", history.path("billingPeriod").asText());
        assertEquals(annual.start().toString(), history.path("periodStart").asText());
        assertEquals(annual.end().toString(), history.path("periodEndExclusive").asText());
        assertTrue(history.path("canManage").asBoolean());
        assertEquals("ANNUAL", offer(history, plus, "CHANGE_PLAN").path("billingPeriod").asText());
        var monthly = offer(history, base, "CHANGE_PERIOD");
        assertEquals("MONTHLY", monthly.path("billingPeriod").asText());
        assertEquals("100.00", monthly.path("monthlyAmount").asText());
        assertTrue(monthly.path("annualAmount").isNull());
        assertEquals(annual.end().toString(), monthly.path("startsOn").asText());
        var overview = call(a.owner(), get("/api/v1/company/subscription"), 200);
        assertEquals("ANNUAL", overview.at("/subscription/billingPeriod").asText());
        assertEquals("1000.00", overview.at("/subscription/annualAmount").asText());

        var created = call(a.owner(), postJson(path, change(a, monthly, "CHANGE_PERIOD")), 200);
        assertEquals(annual.end().toString(), created.path("effectiveOn").asText());
        assertEquals("MONTHLY", created.path("billingPeriod").asText());
        var scheduled = call(a.owner(), get(path), 200);
        assertEquals("ANNUAL", scheduled.path("billingPeriod").asText());
        assertEquals("MONTHLY", scheduled.path("scheduledBillingPeriod").asText());
        assertEquals(annual.end().toString(), scheduled.path("scheduledChangeOn").asText());
        assertEquals(annual.end().toString(), scheduled.path("periodEndExclusive").asText());

        // O ano é consumido inteiro: nada é cobrado antes do fim, e a mensalidade começa no dia seguinte ao último dia do anual.
        var gateway = cycleGateway();
        cycleService(gateway, LocalDate.now(clock)).generateDueCharges();
        cycleService(gateway, annual.end().minusMonths(1)).generateDueCharges();
        assertEquals(0, jdbc.queryForObject("select count(*) from platform_charge where subscription_id=? and due_date>=?",
                Integer.class, a.subscription(), LocalDate.now(clock)));
        cycleService(gateway, annual.end().minusDays(5)).generateDueCharges();
        var monthlyCharge = jdbc.queryForMap("select amount,due_date from platform_charge where idempotency_key=?",
                "subscription-cycle-" + a.subscription() + "-" + java.time.YearMonth.from(annual.end()));
        assertEquals(0, new BigDecimal("100.00").compareTo((BigDecimal) monthlyCharge.get("amount")));
        assertEquals(annual.end(), ((java.sql.Date) monthlyCharge.get("due_date")).toLocalDate());
    }

    @Test
    void cancellationDuringTheAnnualKeepsAccessUntilTheEndOfTheYear() throws Exception {
        var base = servicePlan("Anual cancelado", "100.00", "1000.00");
        var a = subscriber(base, true);
        var annual = annualCycle(a, base, PlatformChargeStatus.CONFIRMED);
        String path = "/api/v1/company/subscription/requests";
        LocalDate monthlyEnd = annual.start().plusMonths(3);
        call(a.owner(), postJson(path, cancel(a, monthlyEnd.toString())), 409);

        // A renovação anual já emitida é cancelada no gateway pela chave anual.
        String renewal = "subscription-annual-" + a.subscription() + "-" + java.time.YearMonth.from(annual.end());
        charges.save(PlatformCharge.create(a.company(), a.subscription(), CYCLE_PROVIDER, renewal, "cus_fixture",
                "pay_" + UUID.randomUUID(), PaymentGatewayBillingMethod.PIX, new BigDecimal("1000.00"), annual.end(),
                PlatformChargeStatus.PENDING));
        assertEquals(annual.end().toString(), call(a.owner(), get(path), 200).path("periodEndExclusive").asText());
        when(selfGateway.providerCode()).thenReturn(CYCLE_PROVIDER);
        when(selfGateway.cancelPendingRenewal(any(), any())).thenReturn(true);
        var cancellation = call(a.owner(), postJson(path, cancel(a, annual.end().toString())), 200);
        assertEquals(annual.end().toString(), cancellation.path("effectiveOn").asText());
        org.mockito.Mockito.verify(selfGateway).cancelPendingRenewal(any(), org.mockito.ArgumentMatchers.eq(renewal));
        var history = call(a.owner(), get(path), 200);
        assertEquals(annual.end().toString(), history.path("cancelOn").asText());
        assertFalse(history.path("canCancel").asBoolean());
        assertFalse(history.path("canManage").asBoolean());
        assertFalse(billing.hasEnded(a.company(), annual.end().minusDays(1)));
        assertTrue(billing.hasEnded(a.company(), annual.end()));
        assertEquals("FULL", call(a.owner(), get("/api/v1/company/subscription"), 200).path("accessLevel").asText());
        cycleService(cycleGateway(), annual.end().minusDays(5)).generateDueCharges();
        assertEquals(0, jdbc.queryForObject("select count(*) from platform_charge where subscription_id=? and status<>'CANCELLED'"
                + " and due_date>=?", Integer.class, a.subscription(), annual.end()));
    }

    private record AnnualCycle(LocalDate start, LocalDate end, String key) {}

    /** Anual em curso desde dois ciclos atrás, já pago, com a troca de periodicidade que o originou. */
    private AnnualCycle annualCycle(Subscriber a, UUID plan, PlatformChargeStatus status) {
        LocalDate today = LocalDate.now(clock);
        LocalDate anchor = subscriptions.findById(a.subscription()).orElseThrow().getTrialEndsOn();
        var month = java.time.YearMonth.from(today);
        if (today.isBefore(due(anchor, month))) month = month.minusMonths(1);
        var first = month.minusMonths(2);
        LocalDate start = due(anchor, first);
        LocalDate end = due(anchor, first.plusMonths(12));
        cycle(a, due(anchor, first.minusMonths(1)), PlatformChargeStatus.CONFIRMED);
        String key = "subscription-annual-" + a.subscription() + "-" + first;
        charges.save(PlatformCharge.create(a.company(), a.subscription(), CYCLE_PROVIDER, key, "cus_fixture",
                "pay_" + UUID.randomUUID(), PaymentGatewayBillingMethod.PIX, new BigDecimal("1000.00"), start, status));
        jdbc.update("""
                insert into subscription_service_request(id,subscription_id,company_id,requested_by,requested_at,request_type,
                    period_start,period_end_exclusive,effective_on,plan_id,offer_name,plan_names,plan_ids,feature_ids,
                    previous_amount,monthly_amount,prorated_amount,billing_period,annual_amount)
                select ?,?,?,?,now(),'CHANGE_PERIOD',?,?,?,p.id,p.name,array[p.name],array[p.id],'{}'::uuid[],99.90,100.00,0,
                    'ANNUAL',1000.00
                from plan p where p.id=?
                """, UUID.randomUUID(), a.subscription(), a.company(), a.owner(), start.minusMonths(1), start, start, plan);
        return new AnnualCycle(start, end, key);
    }

    private static LocalDate due(LocalDate anchor, java.time.YearMonth cycle) {
        return cycle.atDay(Math.min(anchor.getDayOfMonth(), cycle.lengthOfMonth()));
    }

    private PaymentGateway cycleGateway() {
        PaymentGateway gateway = mock(PaymentGateway.class);
        when(gateway.providerCode()).thenReturn(CYCLE_PROVIDER);
        when(gateway.createCustomer(any())).thenAnswer(call -> new PaymentGatewayCustomerResult("cus_" + UUID.randomUUID()));
        when(gateway.createCharge(any(PaymentGatewayChargeRequest.class))).thenAnswer(call -> new PaymentGatewayChargeResult(
                "pay_" + UUID.randomUUID(), PaymentGatewayChargeStatus.PENDING, null));
        return gateway;
    }

    @Autowired org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate namedJdbc;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactionManager;

    @Test
    void platformSchedulesTheTablePriceAfterTheGuaranteeWithNoticeAcknowledgementAndNewCycleAmount() throws Exception {
        var plan = servicePlan("Profissional", "297.00");
        var a = subscriber(plan, true);
        UUID owner = platformUser(PlatformUserRole.PLATFORM_OWNER);
        UUID support = platformUser(PlatformUserRole.PLATFORM_SUPPORT);
        call(support, get("/api/v1/platform/subscriptions/price-review"), 403);
        var row = reviewRow(owner, a.subscription());
        assertEquals("99.90", row.path("currentAmount").asText());
        assertEquals("297.00", row.path("tableAmount").asText());
        assertTrue(row.path("block").isNull());
        LocalDate guarantee = LocalDate.parse(row.path("priceGuaranteedUntil").asText());
        // A garantia de 12 meses vale mais que os 60 dias de aviso: o reajuste começa no dia seguinte a ela.
        assertEquals(guarantee.plusDays(1).toString(), row.path("earliestEffectiveOn").asText());
        String path = "/api/v1/platform/subscriptions/" + a.subscription() + "/price-adjustments";
        assertEquals("PRICE_ADJUSTMENT_TABLE_CHANGED", call(owner, postJson(path, "{\"expectedNewAmount\":\"250.00\"}"), 409).path("reason").asText());
        var scheduled = call(owner, postJson(path, "{\"expectedNewAmount\":\"297.00\"}"), 200);
        assertEquals("ALREADY_SCHEDULED", scheduled.path("block").asText());
        var pending = scheduled.path("pendingAdjustment");
        LocalDate effective = LocalDate.parse(pending.path("effectiveOn").asText());
        assertEquals(guarantee.plusDays(1), effective);
        assertEquals("PRICE_ADJUSTMENT_ALREADY_SCHEDULED", call(owner, postJson(path, "{\"expectedNewAmount\":\"297.00\"}"), 409).path("reason").asText());
        assertThrows(org.springframework.dao.DataAccessException.class, () -> jdbc.update(
                "update subscription_price_adjustment set effective_on = effective_on - 30 where subscription_id = ?", a.subscription()));

        // Aviso na tela do assinante, com confirmação de leitura registrada
        var overview = call(a.owner(), get("/api/v1/company/subscription"), 200);
        assertEquals("99.90", overview.at("/subscription/monthlyAmount").asText());
        assertEquals("297.00", overview.at("/scheduledPriceChange/newAmount").asText());
        assertEquals(effective.toString(), overview.at("/scheduledPriceChange/effectiveOn").asText());
        assertFalse(overview.at("/scheduledPriceChange/acknowledged").asBoolean());
        assertTrue(overview.at("/scheduledPriceChange/canAcknowledge").asBoolean());
        String ack = "/api/v1/company/subscription/price-adjustments/" + pending.path("id").asText() + "/acknowledgement";
        call(companyUser(a.company(), AccessModule.COMPANY, AccessAction.READ), postJson(ack, ""), 403);
        assertTrue(call(a.owner(), postJson(ack, ""), 200).path("acknowledged").asBoolean());
        assertTrue(call(a.owner(), get("/api/v1/company/subscription"), 200).at("/scheduledPriceChange/acknowledged").asBoolean());
        assertFalse(reviewRow(owner, a.subscription()).at("/pendingAdjustment/acknowledgedAt").isNull());

        // E-mails: aviso agora, lembrete só a partir de 7 dias antes, nada repetido
        var port = mock(com.renovar.canteiro.io.notifications.application.NotificationPort.class);
        var sent = org.mockito.ArgumentCaptor.forClass(com.renovar.canteiro.io.notifications.domain.EmailNotification.class);
        notices(port, LocalDate.now(clock)).deliverPending();
        notices(port, LocalDate.now(clock)).deliverPending();
        notices(port, effective.minusDays(8)).deliverPending();
        notices(port, effective.minusDays(7)).deliverPending();
        notices(port, effective.minusDays(6)).deliverPending();
        org.mockito.Mockito.verify(port, org.mockito.Mockito.atLeast(0)).send(sent.capture());
        var mine = sent.getAllValues().stream().filter(mail -> mail.recipient().equals(companyEmail(a.company()))).toList();
        assertEquals(2, mine.size());
        assertTrue(mine.get(0).content().contains("R$ 99,90 para R$ 297,00"));
        assertTrue(mine.get(0).content().contains("sem multa ate " + effective.minusDays(1).format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy"))));
        assertTrue(mine.get(1).subject().contains("lembrete"));

        // A fatura do mês anterior ao reajuste mantém o valor; a primeira com vencimento na data já vem com o novo
        PaymentGateway gateway = mock(PaymentGateway.class);
        when(gateway.providerCode()).thenReturn(CYCLE_PROVIDER);
        when(gateway.createCustomer(any())).thenAnswer(call -> new PaymentGatewayCustomerResult("cus_" + UUID.randomUUID()));
        when(gateway.createCharge(any(PaymentGatewayChargeRequest.class))).thenAnswer(call -> new PaymentGatewayChargeResult(
                "pay_" + UUID.randomUUID(), PaymentGatewayChargeStatus.PENDING, "https://sandbox.asaas.com/i/" + UUID.randomUUID()));
        cycleService(gateway, effective.minusMonths(1)).generateDueCharges();
        cycleService(gateway, effective).generateDueCharges();
        var amounts = jdbc.queryForList("select amount from platform_charge where subscription_id = ? order by due_date", BigDecimal.class, a.subscription());
        assertEquals(List.of(new BigDecimal("99.90"), new BigDecimal("297.00")), amounts);
        assertEquals("297.00", billing.termsOn(a.company(), a.subscription(), effective).monthlyAmount().toPlainString());
        assertEquals("99.90", billing.termsOn(a.company(), a.subscription(), effective.minusDays(1)).monthlyAmount().toPlainString());
    }

    @Test
    void cancelledAdjustmentKeepsThePriceAndTellsTheSubscriber() throws Exception {
        var plan = servicePlan("Profissional", "297.00");
        var a = subscriber(plan, true);
        UUID owner = platformUser(PlatformUserRole.PLATFORM_OWNER);
        var pending = call(owner, postJson("/api/v1/platform/subscriptions/" + a.subscription() + "/price-adjustments",
                "{\"expectedNewAmount\":\"297.00\"}"), 200).path("pendingAdjustment");
        LocalDate effective = LocalDate.parse(pending.path("effectiveOn").asText());
        var port = mock(com.renovar.canteiro.io.notifications.application.NotificationPort.class);
        notices(port, LocalDate.now(clock)).deliverPending();
        String cancel = "/api/v1/platform/subscriptions/price-adjustments/" + pending.path("id").asText() + "/cancellation";
        call(owner, postJson(cancel, "{\"reason\":\"\"}"), 400);
        assertFalse(call(owner, postJson(cancel, "{\"reason\":\"Mantido o preço de fundador.\"}"), 200).path("cancelledAt").isNull());
        assertEquals("PRICE_ADJUSTMENT_ALREADY_CANCELLED", call(owner, postJson(cancel, "{\"reason\":\"de novo\"}"), 409).path("reason").asText());
        notices(port, LocalDate.now(clock)).deliverPending();
        notices(port, effective.minusDays(3)).deliverPending();
        var sent = org.mockito.ArgumentCaptor.forClass(com.renovar.canteiro.io.notifications.domain.EmailNotification.class);
        org.mockito.Mockito.verify(port, org.mockito.Mockito.atLeast(0)).send(sent.capture());
        var mine = sent.getAllValues().stream().filter(mail -> mail.recipient().equals(companyEmail(a.company()))).toList();
        assertEquals(2, mine.size());
        assertTrue(mine.get(1).subject().contains("cancelado"));
        assertTrue(call(a.owner(), get("/api/v1/company/subscription"), 200).path("scheduledPriceChange").isNull());
        assertEquals("99.90", billing.termsOn(a.company(), a.subscription(), effective.plusMonths(1)).monthlyAmount().toPlainString());
        assertTrue(reviewRow(owner, a.subscription()).path("block").isNull());
    }

    @Test
    void guaranteeEndingSoonStillGivesSixtyDaysOfNoticeAndTablePriceIsNotAdjustable() throws Exception {
        var plan = servicePlan("Profissional", "297.00");
        var company = companies.save(Company.create("Antiga Ltda.", "Antiga", uniqueDigits(14), UUID.randomUUID() + "@example.test", null, null, null));
        var sub = Subscription.create(company.getId(), new CatalogPriceQuote(Set.of(plan), new BigDecimal("197.00"),
                LocalDate.now(clock).minusDays(400), CatalogPricingSource.INDIVIDUAL_PLANS, null));
        sub.startTrial(LocalDate.now(clock).minusDays(370));
        sub.advanceTrial(LocalDate.now(clock));
        sub = subscriptions.save(sub);
        jdbc.update("insert into subscription_item(id,subscription_id,plan_id,plan_code,plan_name) select ?,?,id,code,name from plan where id=?",
                UUID.randomUUID(), sub.getId(), plan);
        UUID owner = platformUser(PlatformUserRole.PLATFORM_OWNER);
        var row = reviewRow(owner, sub.getId());
        assertTrue(row.path("guaranteeEndsSoon").asBoolean());
        var effective = LocalDate.parse(row.path("earliestEffectiveOn").asText());
        assertTrue(effective.isAfter(LocalDate.parse(row.path("priceGuaranteedUntil").asText())));
        assertTrue(!effective.isBefore(LocalDate.now(clock).plusDays(59)));

        var atTable = subscriber(servicePlan("Básico", "99.90"), true);
        assertEquals("AT_TABLE_PRICE", reviewRow(owner, atTable.subscription()).path("block").asText());
        assertEquals("PRICE_ADJUSTMENT_AT_TABLE_PRICE", call(owner, postJson("/api/v1/platform/subscriptions/" + atTable.subscription()
                + "/price-adjustments", "{\"expectedNewAmount\":\"99.90\"}"), 409).path("reason").asText());
    }

    @Test
    void subscriberWhoCancelsBeforeTheDateIsNeverChargedTheNewPrice() throws Exception {
        var plan = servicePlan("Profissional", "297.00");
        var b = subscriber(plan, false);
        UUID owner = platformUser(PlatformUserRole.PLATFORM_OWNER);
        var pending = call(owner, postJson("/api/v1/platform/subscriptions/" + b.subscription() + "/price-adjustments",
                "{\"expectedNewAmount\":\"297.00\"}"), 200).path("pendingAdjustment");
        LocalDate effective = LocalDate.parse(pending.path("effectiveOn").asText());
        var port = mock(com.renovar.canteiro.io.notifications.application.NotificationPort.class);
        notices(port, LocalDate.now(clock)).deliverPending();
        String requests = "/api/v1/company/subscription/requests";
        String end = call(b.owner(), get(requests), 200).path("periodEndExclusive").asText();
        call(b.owner(), postJson(requests, cancel(b, end)), 200);
        // Cancelou: o aviso sai da tela, não há lembrete e a plataforma vê o motivo
        assertTrue(call(b.owner(), get("/api/v1/company/subscription"), 200).path("scheduledPriceChange").isNull());
        assertEquals("CANCELLATION_REQUESTED", reviewRow(owner, b.subscription()).path("block").asText());
        notices(port, effective.minusDays(5)).deliverPending();
        var sent = org.mockito.ArgumentCaptor.forClass(com.renovar.canteiro.io.notifications.domain.EmailNotification.class);
        org.mockito.Mockito.verify(port, org.mockito.Mockito.atLeast(0)).send(sent.capture());
        assertEquals(1, sent.getAllValues().stream().filter(mail -> mail.recipient().equals(companyEmail(b.company()))).count());
        // Nenhuma fatura com o preço novo na data do reajuste
        PaymentGateway gateway = mock(PaymentGateway.class);
        when(gateway.providerCode()).thenReturn(CYCLE_PROVIDER);
        when(gateway.createCustomer(any())).thenAnswer(call -> new PaymentGatewayCustomerResult("cus_" + UUID.randomUUID()));
        when(gateway.createCharge(any(PaymentGatewayChargeRequest.class))).thenAnswer(call -> new PaymentGatewayChargeResult(
                "pay_" + UUID.randomUUID(), PaymentGatewayChargeStatus.PENDING, "https://sandbox.asaas.com/i/" + UUID.randomUUID()));
        cycleService(gateway, effective).generateDueCharges();
        assertEquals(0, jdbc.queryForObject("select count(*) from platform_charge where subscription_id = ? and amount = 297.00",
                Integer.class, b.subscription()));
    }

    @Test
    void inTheLastSevenDaysTheNoticeComesBackAsAReminderEvenIfAlreadyRead() throws Exception {
        var plan = servicePlan("Profissional", "297.00");
        var a = subscriber(plan, true);
        UUID owner = platformUser(PlatformUserRole.PLATFORM_OWNER);
        LocalDate today = LocalDate.now(java.time.ZoneId.of("America/Sao_Paulo"));
        UUID id = UUID.randomUUID();
        // Agendado há 55 dias (60 de aviso), primeiro aviso já lido; faltam 5 dias para valer.
        jdbc.update("""
                insert into subscription_price_adjustment(id, subscription_id, company_id, scheduled_by, scheduled_at, billing_period,
                    previous_amount, new_monthly_amount, effective_on, notice_sent_at, acknowledged_at, acknowledged_by)
                values (?, ?, ?, ?, now() - interval '55 days', 'MONTHLY', 99.90, 297.00, ?, now() - interval '55 days',
                    now() - interval '50 days', ?)
                """, id, a.subscription(), a.company(), owner, today.plusDays(5), a.owner());
        var change = call(a.owner(), get("/api/v1/company/subscription"), 200).path("scheduledPriceChange");
        assertTrue(change.path("reminder").asBoolean());
        assertFalse(change.path("acknowledged").asBoolean());
        String ack = "/api/v1/company/subscription/price-adjustments/" + id + "/acknowledgement";
        var read = call(a.owner(), postJson(ack, ""), 200);
        assertTrue(read.path("acknowledged").asBoolean());
        assertTrue(read.path("reminder").asBoolean());
        assertTrue(call(a.owner(), get("/api/v1/company/subscription"), 200).at("/scheduledPriceChange/acknowledged").asBoolean());
        assertEquals(a.owner(), jdbc.queryForObject("select reminder_acknowledged_by from subscription_price_adjustment where id = ?", UUID.class, id));
        assertFalse(reviewRow(platformUser(PlatformUserRole.PLATFORM_OWNER), a.subscription()).at("/pendingAdjustment/reminderAcknowledgedAt").isNull());
        // Idempotente e imutável depois de registrado
        call(a.owner(), postJson(ack, ""), 200);
        assertThrows(org.springframework.dao.DataAccessException.class, () -> jdbc.update(
                "update subscription_price_adjustment set reminder_acknowledged_at = now() where id = ?", id));
    }

    @Test
    void courtesyCancelsOpenInvoicesRestoresAccessAndIsNeverChargedUntilTheOwnerConverts() throws Exception {
        var plan = servicePlan("Cortesia Mensal", "297.00");
        var a = subscriber(plan, true);
        UUID owner = platformUser(PlatformUserRole.PLATFORM_OWNER);
        LocalDate today = LocalDate.now(BRAZIL);
        String courtesy = "/api/v1/platform/companies/" + a.company() + "/courtesy";
        String conversion = courtesy + "/conversion";
        String overviewPath = "/api/v1/company/subscription";
        String requests = overviewPath + "/requests";
        // Fatura vencida há 40 dias: a empresa está bloqueada.
        var overdue = charges.save(PlatformCharge.create(a.company(), a.subscription(), CYCLE_PROVIDER,
                "subscription-cycle-" + a.subscription() + "-" + java.time.YearMonth.from(today.minusDays(40)), "cus_fixture",
                "pay_" + UUID.randomUUID(), PaymentGatewayBillingMethod.PIX, new BigDecimal("99.90"), today.minusDays(40),
                PlatformChargeStatus.PENDING));
        dunning.evaluateCompany(a.company());
        assertEquals("BLOCKED", call(a.owner(), get(overviewPath), 200).path("accessLevel").asText());

        // Só o dono da plataforma, com motivo, e sem cancelar no gateway nada muda
        call(platformUser(PlatformUserRole.PLATFORM_SUPPORT), postJson(courtesy, "{\"reason\":\"Família\"}"), 403);
        call(a.owner(), postJson(courtesy, "{\"reason\":\"Família\"}"), 403);
        call(owner, postJson(courtesy, "{\"reason\":\"  \"}"), 400);
        call(owner, postJson("/api/v1/platform/companies/" + UUID.randomUUID() + "/courtesy", "{\"reason\":\"Família\"}"), 404);
        assertEquals("COURTESY_NOT_ACTIVE", call(owner, postJson(conversion, conversion(plan, "MONTHLY", "150.00", today.plusDays(20))), 409)
                .path("reason").asText());
        when(selfGateway.providerCode()).thenReturn(CYCLE_PROVIDER);
        assertEquals("OPEN_CHARGE_NOT_CANCELLED", call(owner, postJson(courtesy, "{\"reason\":\"Família\"}"), 409).path("reason").asText());
        assertEquals("PENDING", jdbc.queryForObject("select status from platform_charge where id=?", String.class, overdue.getId())
                .replace("OVERDUE", "PENDING"));
        when(selfGateway.cancelUnpaidCharge(any(), any())).thenReturn(true);
        var granted = call(owner, postJson(courtesy, "{\"reason\":\"Empresa da família\"}"), 200);
        assertTrue(granted.path("endedAt").isNull());
        assertEquals("COURTESY_ALREADY_ACTIVE", call(owner, postJson(courtesy, "{\"reason\":\"de novo\"}"), 409).path("reason").asText());

        // Acesso completo na hora, fatura cancelada no histórico, sem teste, sem troca e sem cancelamento pela empresa
        var overview = call(a.owner(), get(overviewPath), 200);
        assertEquals("FULL", overview.path("accessLevel").asText());
        assertTrue(overview.at("/subscription/courtesy").asBoolean());
        assertTrue(overview.at("/subscription/trialEndsOn").isNull());
        assertTrue(overview.at("/subscription/firstChargeOn").isNull());
        assertEquals("CANCELLED", overview.at("/charges/0/status").asText());
        var management = call(a.owner(), get(requests), 200);
        assertFalse(management.path("canManage").asBoolean());
        assertFalse(management.path("canCancel").asBoolean());
        assertEquals(0, management.path("offers").size());
        call(a.owner(), postJson(requests, cancel(a, today.plusDays(10).toString())), 409);
        assertNull(debtor(call(owner, get("/api/v1/platform/subscriptions/delinquency"), 200), a.company()));
        for (var row : call(owner, get("/api/v1/platform/subscriptions/price-review"), 200))
            assertFalse(row.path("companyId").asText().equals(a.company().toString()));
        var details = call(owner, get("/api/v1/platform/companies/" + a.company()), 200);
        assertEquals("Empresa da família", details.at("/subscriptions/0/courtesy/reason").asText());

        // Um ano de cortesia não gera nenhuma fatura
        for (int month = 0; month <= 12; month++) cycleService(cycleGateway(), today.plusMonths(month)).generateDueCharges();
        assertEquals(1, jdbc.queryForObject("select count(*) from platform_charge where company_id=?", Integer.class, a.company()));

        // Passagem para pagante: valida data, valor e plano
        call(owner, postJson(conversion, conversion(plan, "MONTHLY", "150.00", today.plusDays(4))), 400);
        call(owner, postJson(conversion, conversion(plan, "MONTHLY", "0", today.plusDays(20))), 400);
        call(owner, postJson(conversion, conversion(plan, "MONTHLY", "150.001", today.plusDays(20))), 400);
        assertEquals("COURTESY_PLAN_NOT_IN_CATALOG", call(owner, postJson(conversion,
                conversion(UUID.randomUUID(), "MONTHLY", "150.00", today.plusDays(20))), 409).path("reason").asText());
        LocalDate first = today.plusDays(40);
        var converted = call(owner, postJson(conversion, conversion(plan, "MONTHLY", "150.00", first)), 200);
        assertEquals("150.00", converted.path("agreedAmount").asText());
        assertEquals(first.toString(), converted.path("firstChargeOn").asText());
        assertFalse(converted.path("endedAt").isNull());
        call(owner, postJson(conversion, conversion(plan, "MONTHLY", "150.00", first)), 409);

        var paid = call(a.owner(), get(overviewPath), 200);
        assertFalse(paid.at("/subscription/courtesy").asBoolean());
        assertEquals("150.00", paid.at("/subscription/monthlyAmount").asText());
        assertEquals(first.toString(), paid.at("/subscription/firstChargeOn").asText());
        assertTrue(paid.at("/subscription/trialEndsOn").isNull());
        assertEquals("Cortesia Mensal", paid.at("/subscription/plans/0").asText());
        assertEquals(first.plusMonths(12).minusDays(1).toString(), paid.at("/subscription/priceGuaranteedUntil").asText());
        assertFalse(paid.at("/subscription/id").asText().equals(a.subscription().toString()));
        // Antes da primeira cobrança a empresa pode cancelar sem pagar nada
        var free = call(a.owner(), get(requests), 200);
        assertTrue(free.path("canCancel").asBoolean());
        assertEquals(first.toString(), free.path("periodEndExclusive").asText());

        // E-mail com plano, valor e data, uma única vez
        var port = mock(com.renovar.canteiro.io.notifications.application.NotificationPort.class);
        courtesyNotices(port).deliverPending();
        courtesyNotices(port).deliverPending();
        var sent = org.mockito.ArgumentCaptor.forClass(com.renovar.canteiro.io.notifications.domain.EmailNotification.class);
        org.mockito.Mockito.verify(port, org.mockito.Mockito.atLeast(0)).send(sent.capture());
        var mine = sent.getAllValues().stream().filter(mail -> mail.recipient().equals(companyEmail(a.company()))).toList();
        assertEquals(1, mine.size());
        assertTrue(mine.getFirst().content().contains("Plano: Cortesia Mensal"));
        assertTrue(mine.getFirst().content().contains("R$ 150,00 por mes"));
        assertTrue(mine.getFirst().content().contains(first.format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy"))));

        // Nada antes da antecedência; a primeira fatura vence na data combinada e a seguinte, um mês depois
        cycleService(cycleGateway(), first.minusDays(11)).generateDueCharges();
        assertEquals(1, jdbc.queryForObject("select count(*) from platform_charge where company_id=?", Integer.class, a.company()));
        cycleService(cycleGateway(), first.minusDays(10)).generateDueCharges();
        cycleService(cycleGateway(), first.minusDays(9)).generateDueCharges();
        cycleService(cycleGateway(), first.plusMonths(1).minusDays(5)).generateDueCharges();
        var billed = jdbc.queryForList("select due_date, amount from platform_charge where company_id=? and status<>'CANCELLED' order by due_date", a.company());
        assertEquals(2, billed.size());
        assertEquals(first, ((java.sql.Date) billed.get(0).get("due_date")).toLocalDate());
        assertEquals(first.plusMonths(1), ((java.sql.Date) billed.get(1).get("due_date")).toLocalDate());
        assertEquals(new BigDecimal("150.00"), billed.get(0).get("amount"));
        assertEquals(new BigDecimal("150.00"), billed.get(1).get("amount"));

        // Histórico imutável e auditado
        assertThrows(org.springframework.dao.DataAccessException.class, () -> jdbc.update(
                "update subscription_courtesy set monthly_amount = 1 where company_id = ?", a.company()));
        assertThrows(org.springframework.dao.DataAccessException.class, () -> jdbc.update(
                "delete from subscription_courtesy where company_id = ?", a.company()));
        assertEquals(2, jdbc.queryForObject("select count(*) from audit_event where company_id=? and entity_type='SubscriptionCourtesy' and actor_type='PLATFORM_USER'",
                Integer.class, a.company()));
    }

    @Test
    void courtesyDuringTheTrialConvertsToTheAgreedAnnualAmountAndCanBeGrantedAgain() throws Exception {
        var plan = servicePlan("Cortesia Anual", "297.00", "2970.00");
        var b = subscriber(plan, false);
        UUID owner = platformUser(PlatformUserRole.PLATFORM_OWNER);
        LocalDate today = LocalDate.now(BRAZIL);
        String courtesy = "/api/v1/platform/companies/" + b.company() + "/courtesy";
        when(selfGateway.providerCode()).thenReturn(CYCLE_PROVIDER);
        when(selfGateway.cancelUnpaidCharge(any(), any())).thenReturn(true);
        call(owner, postJson(courtesy, "{\"reason\":\"Empresa de teste\"}"), 200);
        LocalDate first = today.plusDays(5);
        call(owner, postJson(courtesy + "/conversion", conversion(plan, "ANNUAL", "1800.00", first)), 200);
        var overview = call(b.owner(), get("/api/v1/company/subscription"), 200);
        assertEquals("ANNUAL", overview.at("/subscription/billingPeriod").asText());
        assertEquals("1800.00", overview.at("/subscription/annualAmount").asText());
        var details = call(owner, get("/api/v1/platform/companies/" + b.company()), 200);
        assertEquals(2, details.path("subscriptions").size());
        assertTrue(details.at("/subscriptions/0/fromCourtesy").asBoolean());
        assertEquals("ANNUAL", details.at("/subscriptions/0/billingPeriod").asText());
        assertEquals("1800.00", details.at("/subscriptions/0/annualAmount").asText());
        assertEquals("1800.00", details.at("/subscriptions/1/courtesy/agreedAmount").asText());

        // Mesmo com a menor antecedência a fatura anual vence na data combinada, e nunca pela assinatura antiga
        cycleService(cycleGateway(), today.plusDays(1)).generateDueCharges();
        cycleService(cycleGateway(), today.plusDays(20)).generateDueCharges();
        var billed = jdbc.queryForList("select subscription_id, due_date, amount, idempotency_key from platform_charge where company_id=?", b.company());
        assertEquals(1, billed.size());
        assertEquals(first, ((java.sql.Date) billed.getFirst().get("due_date")).toLocalDate());
        assertEquals(new BigDecimal("1800.00"), billed.getFirst().get("amount"));
        assertTrue(((String) billed.getFirst().get("idempotency_key")).startsWith("subscription-annual-"));
        assertFalse(billed.getFirst().get("subscription_id").equals(b.subscription()));

        // Antes de pagar, a empresa pode voltar para a cortesia: a fatura aberta é cancelada
        call(owner, postJson(courtesy, "{\"reason\":\"Voltou a ser cortesia\"}"), 200);
        assertEquals("CANCELLED", jdbc.queryForObject("select status from platform_charge where company_id=?", String.class, b.company()));
        assertTrue(call(b.owner(), get("/api/v1/company/subscription"), 200).at("/subscription/courtesy").asBoolean());
        cycleService(cycleGateway(), today.plusDays(60)).generateDueCharges();
        assertEquals(1, jdbc.queryForObject("select count(*) from platform_charge where company_id=?", Integer.class, b.company()));
    }

    @Test
    void companyThatLeftTheCourtesyCancelsBeforeTheFirstDueDateWithoutPaying() throws Exception {
        var plan = servicePlan("Cortesia Cancelada", "297.00");
        var c = subscriber(plan, false);
        UUID owner = platformUser(PlatformUserRole.PLATFORM_OWNER);
        LocalDate today = LocalDate.now(BRAZIL);
        LocalDate first = today.plusDays(8);
        String courtesy = "/api/v1/platform/companies/" + c.company() + "/courtesy";
        String requests = "/api/v1/company/subscription/requests";
        when(selfGateway.providerCode()).thenReturn(CYCLE_PROVIDER);
        when(selfGateway.cancelUnpaidCharge(any(), any())).thenReturn(true);
        when(selfGateway.cancelPendingRenewal(any(), any())).thenReturn(true);
        call(owner, postJson(courtesy, "{\"reason\":\"Parceiro\"}"), 200);
        call(owner, postJson(courtesy + "/conversion", conversion(plan, "MONTHLY", "150.00", first)), 200);
        // A primeira fatura já saiu, mas ainda não venceu
        cycleService(cycleGateway(), today).generateDueCharges();
        assertEquals(1, jdbc.queryForObject("select count(*) from platform_charge where company_id=? and status='PENDING'", Integer.class, c.company()));
        assertTrue(call(c.owner(), get(requests), 200).path("canCancel").asBoolean());
        var paidSubscription = new Subscriber(c.company(), UUID.fromString(
                call(c.owner(), get("/api/v1/company/subscription"), 200).at("/subscription/id").asText()), c.owner());
        call(c.owner(), postJson(requests, cancel(paidSubscription, first.toString())), 200);
        assertEquals(first.toString(), call(c.owner(), get(requests), 200).path("cancelOn").asText());
        assertEquals("CANCELLED", jdbc.queryForObject("select status from platform_charge where company_id=?", String.class, c.company()));
        cycleService(cycleGateway(), first.plusDays(40)).generateDueCharges();
        assertEquals(1, jdbc.queryForObject("select count(*) from platform_charge where company_id=?", Integer.class, c.company()));
        assertEquals("COURTESY_CANCELLATION_REQUESTED", call(owner, postJson(courtesy, "{\"reason\":\"Voltou\"}"), 409).path("reason").asText());
    }

    private static String conversion(UUID plan, String period, String amount, LocalDate first) {
        return """
                {"planId":"%s","billingPeriod":"%s","amount":"%s","firstChargeOn":"%s"}
                """.formatted(plan, period, amount, first);
    }

    private com.renovar.canteiro.io.platform.subscription.application.SubscriptionCourtesyNoticeService courtesyNotices(
            com.renovar.canteiro.io.notifications.application.NotificationPort port) {
        return new com.renovar.canteiro.io.platform.subscription.application.SubscriptionCourtesyNoticeService(namedJdbc, port,
                transactionManager, clock);
    }

    private JsonNode reviewRow(UUID owner, UUID subscription) throws Exception {
        for (var row : call(owner, get("/api/v1/platform/subscriptions/price-review"), 200))
            if (row.path("subscriptionId").asText().equals(subscription.toString())) return row;
        throw new AssertionError("Assinatura fora da revisão de preços.");
    }

    private com.renovar.canteiro.io.platform.subscription.application.SubscriptionPriceAdjustmentNoticeService notices(
            com.renovar.canteiro.io.notifications.application.NotificationPort port, LocalDate on) {
        var fixed = Clock.fixed(on.atStartOfDay(java.time.ZoneOffset.UTC).toInstant().plusSeconds(54000), java.time.ZoneOffset.UTC);
        return new com.renovar.canteiro.io.platform.subscription.application.SubscriptionPriceAdjustmentNoticeService(namedJdbc, port,
                transactionManager, fixed);
    }

    private String companyEmail(UUID company) {
        return jdbc.queryForObject("select email from company where id = ?", String.class, company);
    }

    private SubscriptionBillingCycleService cycleService(PaymentGateway gateway, LocalDate on) {
        @SuppressWarnings("unchecked") ObjectProvider<PaymentGateway> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(gateway);
        var fixed = Clock.fixed(on.atStartOfDay(java.time.ZoneOffset.UTC).toInstant().plusSeconds(43200), java.time.ZoneOffset.UTC);
        return new SubscriptionBillingCycleService(provider, billing, charges, transactions, audits, fixed, trials,
                PaymentGatewayBillingMethod.BANK_SLIP);
    }

    private JsonNode offer(JsonNode history, UUID target, String type) {
        for (var offer : history.path("offers")) {
            if (type.equals(offer.path("requestType").asText()) && (target.toString().equals(offer.path("planId").asText())
                    || target.toString().equals(offer.path("bundleId").asText()))) return offer;
        }
        return null;
    }

    private String change(Subscriber a, JsonNode offer, String type) {
        return """
                {"subscriptionId":"%s","type":"%s","quoteId":"%s","confirmed":true}
                """.formatted(a.subscription(), type, offer.path("quoteId").asText());
    }

    private void cycle(Subscriber a,LocalDate due,PlatformChargeStatus status) {
        charges.save(PlatformCharge.create(a.company(),a.subscription(),CYCLE_PROVIDER,
                "subscription-cycle-"+a.subscription()+"-"+java.time.YearMonth.from(due),
                "cus_fixture","pay_"+UUID.randomUUID(),PaymentGatewayBillingMethod.PIX,new BigDecimal("99.90"),due,status));
    }

    private JsonNode offer(JsonNode history,UUID target) {
        for (var offer:history.path("offers")) {
            if (target.toString().equals(offer.path("planId").asText()) ||
                    target.toString().equals(offer.path("bundleId").asText())) return offer;
        }
        return null;
    }

    private String upgrade(Subscriber a,JsonNode offer) {
        return """
                {"subscriptionId":"%s","type":"CHANGE_PLAN","quoteId":"%s","confirmed":true}
                """.formatted(a.subscription(),offer.path("quoteId").asText());
    }

    private String cancel(Subscriber a,String end) {
        return """
                {"subscriptionId":"%s","type":"CANCEL","periodEndExclusive":"%s","confirmed":true}
                """.formatted(a.subscription(),end);
    }

    @Test
    void subscriptionRequestOpenApi() throws Exception {
        var body = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        var paths = json.readTree(body).path("paths");
        assertTrue(paths.path("/api/v1/company/subscription/requests").path("post").path("responses").has("200"));
        assertFalse(paths.has("/api/v1/platform/subscriptions/requests/{id}/response"));
        if (System.getenv("SUBSCRIPTION_EXPORT") != null) {
            java.nio.file.Files.writeString(java.nio.file.Path.of("build/subscription-self/openapi.json"),body);
        }
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder postJson(String url,String body) {
        return org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(url).contentType("application/json").content(body);
    }

    @Test
    void annualOnboardingChargesTheReviewedSnapshotOnlyOncePerYear() throws Exception {
        UUID plan = servicePlan("Inicial anual", "120.00", "1199.90");
        String path = "/api/v1/onboarding/companies";
        String body = """
                {"corporateName":"Teste", "document":"%s","email":"empresa%s@example.org",
                 "ownerEmail":"dono%s@example.org","planIds":["%s"],"billingPeriod":"ANNUAL","expectedAmount":%%s}
                """.formatted(uniqueDigits(14), uniqueDigits(12), uniqueDigits(12), plan);
        assertEquals(409, mvc.perform(postJson(path, body.formatted("120"))).andReturn().getResponse().getStatus());
        var response = mvc.perform(postJson(path, body.formatted("1199.90"))).andReturn().getResponse();
        assertEquals(201, response.getStatus());
        var payload = json.readTree(response.getContentAsString());
        assertEquals("ANNUAL", payload.path("billingPeriod").asText());
        assertEquals(0, new BigDecimal("1199.90").compareTo(payload.path("quotedAmount").decimalValue()));
        UUID company = UUID.fromString(payload.path("companyId").asText());
        var subscription = subscriptions.findByCompanyId(company).getFirst();
        UUID id = subscription.getId();
        assertEquals(new BigDecimal("120.00"), subscription.getQuotedAmount());
        assertEquals(new BigDecimal("1199.90"), subscription.getInitialAnnualAmount());
        assertEquals(0, jdbc.queryForObject("select count(*) from platform_charge where subscription_id=?", Integer.class, id));
        jdbc.update("update plan_price set annual_amount=1300 where plan_id=?", plan);
        subscription.startTrial(LocalDate.now(clock).minusDays(Subscription.TRIAL_DAYS));
        subscriptions.save(subscription);
        var due = subscription.getTrialEndsOn();
        var gateway = cycleGateway();
        cycleService(gateway, due).generateDueCharges();
        cycleService(gateway, due.plusMonths(1)).generateDueCharges();
        assertEquals(new BigDecimal("1199.90"), jdbc.queryForObject(
                "select amount from platform_charge where subscription_id=?", BigDecimal.class, id));
        assertEquals(java.time.YearMonth.from(due.plusYears(1)), billing.nextCycleAfterBilled(id).orElseThrow());
    }

    @Test
    void courtesyOnboardingRequiresOwnerAndStartsWithoutPayment() throws Exception {
        UUID plan = servicePlan("Convite", "120.00");
        String path = "/api/v1/platform/companies/courtesy";
        String body = """
                {"corporateName":"Teste", "document":"%s","email":"empresa%s@example.org",
                 "ownerEmail":"dono%s@example.org","planIds":["%s"],"reason":"Piloto"}
                """.formatted(uniqueDigits(14), uniqueDigits(12), uniqueDigits(12), plan);
        call(platformUser(PlatformUserRole.PLATFORM_SUPPORT), postJson(path, body), 403);
        var response = call(platformUser(PlatformUserRole.PLATFORM_OWNER), postJson(path, body), 201);
        UUID company = UUID.fromString(response.path("companyId").asText());
        assertEquals(1, jdbc.queryForObject("select count(*) from subscription_courtesy where company_id=? and ended_at is null", Integer.class, company));
        assertEquals(0, jdbc.queryForObject("select count(*) from platform_charge where company_id=?", Integer.class, company));
    }

    private record Subscriber(UUID company,UUID subscription,UUID owner) {}

    @Test
    void licenseSnapshotReservesPendingInvitesAndReleasesInactiveUsers() {
        UUID plan = servicePlan("Licenças", "99.90");
        jdbc.update("update plan set user_limit=2 where id=?", plan);
        Subscriber subscriber = subscriber(plan, false);
        jdbc.update("update plan set user_limit=null where id=?", plan);
        UUID first = invitation(subscriber.company());
        assertEquals(2, jdbc.queryForObject("select used_users from company_licenses where company_id=?",
                Integer.class, subscriber.company()));
        assertThrows(org.springframework.dao.DataAccessException.class, () -> invitation(subscriber.company()));
        jdbc.update("update app_user set status='INACTIVE', password_hash='test-fixture',password_changed_at=now() where id=?", first);
        invitation(subscriber.company());
        assertThrows(org.springframework.dao.DataAccessException.class,
                () -> jdbc.update("update app_user set status='PENDING_ACTIVATION' where id=?", first));
        Subscriber unlimited = subscriber(plan, false);
        invitation(unlimited.company());
        invitation(unlimited.company());
    }

    private UUID invitation(UUID company) {
        UUID user = UUID.randomUUID();
        jdbc.update("insert into app_user(id,email,user_type,status) values (?,?,'COMPANY','PENDING_ACTIVATION')",
                user, user + "@example.test");
        jdbc.update("insert into company_user(id,user_id,company_id) values (?,?,?)", UUID.randomUUID(), user, company);
        return user;
    }

    private Subscriber subscriber(UUID plan, boolean paid) {
        var company = companies.save(Company.create("Assinante Ltda.", "Teste", uniqueDigits(14),
                UUID.randomUUID()+"@example.test",null,null,null));
        var sub = Subscription.create(company.getId(),new CatalogPriceQuote(Set.of(plan),new BigDecimal("99.90"),
                LocalDate.now(clock),CatalogPricingSource.INDIVIDUAL_PLANS,null));
        sub.startTrial(LocalDate.now(clock).minusDays(paid ? Subscription.TRIAL_DAYS + 7 : 0));
        if (paid) sub.advanceTrial(LocalDate.now(clock));
        sub = subscriptions.save(sub);
        jdbc.update("""
                insert into subscription_item(id,subscription_id,plan_id,plan_code,plan_name)
                select ?,?,id,code,name from plan where id=?
                """, UUID.randomUUID(),sub.getId(),plan);
        var user = User.create(UUID.randomUUID()+"@example.test", UserType.COMPANY);
        user.activate(hasher.hash("Synthetic#Only2026"), Instant.now());
        user = users.save(user);
        memberships.save(CompanyUser.createInitialOwner(user.getId(),company.getId()));
        var role = roles.save(Role.createInitialOwnerRole(company.getId(),"Company Administrator",null));
        userRoles.save(UserRole.create(user.getId(),role.getId(),company.getId()));
        return new Subscriber(company.getId(),sub.getId(),user.getId());
    }


    private UUID servicePlan(String name,String amount) {
        return servicePlan(name, amount, null);
    }

    private UUID servicePlan(String name,String amount,String annualAmount) {
        UUID id=UUID.randomUUID();
        jdbc.update("insert into plan(id,code,name) values (?,?,?)",id,"P"+uniqueDigits(12),name);
        jdbc.update("insert into plan_price(id,plan_id,amount,annual_amount,valid_from) values (?,?,?,?,current_date-1)",
                UUID.randomUUID(),id,new BigDecimal(amount),annualAmount == null ? null : new BigDecimal(annualAmount));
        return id;
    }

    private JsonNode debtor(JsonNode report, UUID companyId) {
        for (JsonNode item : report.path("items")) if (item.path("companyId").asText().equals(companyId.toString())) return item;
        return null;
    }

    private String upload(UUID user, String path, LocalDate paidOn, String amount, byte[] proof, int expected) throws Exception {
        return mvc.perform(multipart(path).file(new MockMultipartFile("file", "comprovante.pdf", "application/pdf", proof))
                        .param("receivedOn", paidOn.toString()).param("amount", amount).param("paymentMethod", "PIX").param("note", "Pix direto na conta")
                        .with(jwt().jwt(t -> t.subject(user.toString()))))
                .andExpect(status().is(expected)).andReturn().getResponse().getContentAsString();
    }

    private JsonNode call(UUID user, org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request, int expected) throws Exception {
        String body = mvc.perform(request.with(jwt().jwt(t -> t.subject(user.toString())))).andExpect(status().is(expected))
                .andReturn().getResponse().getContentAsString();
        return body.isBlank() ? json.createObjectNode() : json.readTree(body);
    }

    private UUID companyUser(UUID companyId, AccessModule module, AccessAction action) {
        String suffix = UUID.randomUUID().toString();
        User user = User.create(suffix + "@example.test", UserType.COMPANY);
        user.activate(hasher.hash("Canteiro#2026Seguro"), Instant.now());
        user = users.save(user);
        memberships.save(CompanyUser.create(user.getId(), companyId));
        Role role = roles.save(Role.create(companyId, suffix, null));
        userRoles.save(UserRole.create(user.getId(), role.getId(), companyId));
        rolePermissions.save(RolePermission.create(role.getId(), permissions.findByModuleAndAction(module, action).orElseThrow().getId()));
        return user.getId();
    }

    private UUID platformUser(PlatformUserRole role) {
        User user = User.create("operator-" + UUID.randomUUID() + "@example.com", UserType.PLATFORM);
        user.activate(hasher.hash("Canteiro#2026Seguro"), Instant.now());
        User saved = users.save(user);
        platformUsers.save(PlatformUser.create(saved.getId(), role));
        return saved.getId();
    }

    private static String uniqueDigits(int length) {
        String digits = Long.toUnsignedString(UUID.randomUUID().getLeastSignificantBits()) + "00000000000000000000";
        return digits.substring(0, length);
    }
}
