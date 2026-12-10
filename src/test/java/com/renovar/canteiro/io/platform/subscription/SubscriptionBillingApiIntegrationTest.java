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
import static org.junit.jupiter.api.Assertions.assertFalse;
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
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void subscriberSeesInvoicesEvenWhenBlockedAndPlatformRecordsManualPaymentWithProofAndReceipt() throws Exception {
        LocalDate today = LocalDate.now(clock);
        Company company = companies.save(Company.create("Construtora Assinante Ltda.", "Assinante", "12345678000195".substring(0, 6) + uniqueDigits(8),
                "assinante-" + UUID.randomUUID() + "@example.com", null, null, null));
        Subscription subscription = Subscription.create(company.getId(), new CatalogPriceQuote(Set.of(UUID.randomUUID()), new BigDecimal("99.90"),
                today.minusDays(30), CatalogPricingSource.INDIVIDUAL_PLANS, null));
        subscription.startTrial(today.minusDays(30));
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
        var cycle = new SubscriptionBillingCycleService(provider, billing, charges, transactions, audits, clock, PaymentGatewayBillingMethod.BANK_SLIP);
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
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("blocked")));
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
