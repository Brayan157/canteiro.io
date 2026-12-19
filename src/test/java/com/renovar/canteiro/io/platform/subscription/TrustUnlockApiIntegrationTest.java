package com.renovar.canteiro.io.platform.subscription;

import com.renovar.canteiro.io.AbstractPostgresIntegrationTest;
import com.renovar.canteiro.io.governance.domain.AuditActorType;
import com.renovar.canteiro.io.governance.domain.AuditEventRepository;
import com.renovar.canteiro.io.identity.application.PasswordHasher;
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
import com.renovar.canteiro.io.platform.subscription.application.PaymentGatewayEventProcessingService;
import com.renovar.canteiro.io.platform.subscription.application.PaymentGatewayEventService;
import com.renovar.canteiro.io.platform.subscription.application.PaymentGatewayWebhook;
import com.renovar.canteiro.io.platform.subscription.application.PaymentGatewayWebhookEventType;
import com.renovar.canteiro.io.platform.subscription.application.PlatformChargeService;
import com.renovar.canteiro.io.platform.subscription.application.SubscriptionDunningService;
import com.renovar.canteiro.io.platform.subscription.domain.CompanySubscriptionAccessRepository;
import com.renovar.canteiro.io.platform.subscription.domain.PaymentGatewayProviderCode;
import com.renovar.canteiro.io.platform.subscription.domain.PlatformCharge;
import com.renovar.canteiro.io.platform.subscription.domain.PlatformChargeRepository;
import com.renovar.canteiro.io.platform.subscription.domain.PlatformChargeStatus;
import com.renovar.canteiro.io.platform.subscription.domain.Subscription;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionAccessLevel;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionBillingRepository;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionRepository;
import com.renovar.canteiro.io.platform.subscription.domain.TrustUnlockRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.hamcrest.Matchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
class TrustUnlockApiIntegrationTest extends AbstractPostgresIntegrationTest {

    private static final PaymentGatewayProviderCode PROVIDER = new PaymentGatewayProviderCode("TEST_GATEWAY");
    private static final String PASSWORD = "Canteiro#2026Seguro";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PlatformUserRepository platformUserRepository;

    @Autowired
    private PasswordHasher passwordHasher;

    @Autowired
    private CompanyRepository companyRepository;

    @Autowired
    private SubscriptionRepository subscriptionRepository;

    @Autowired
    private PlatformChargeRepository platformChargeRepository;

    @Autowired
    private SubscriptionBillingRepository billing;

    @Autowired
    private SubscriptionDunningService subscriptionDunningService;

    @Autowired
    private CompanySubscriptionAccessRepository companySubscriptionAccessRepository;

    @Autowired
    private TrustUnlockRepository trustUnlockRepository;

    @Autowired
    private AuditEventRepository auditEventRepository;

    @Autowired
    private PaymentGatewayEventService paymentGatewayEventService;

    @Autowired
    private PaymentGatewayEventProcessingService paymentGatewayEventProcessingService;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Test
    void ownerFiltersOfficialChargesAndSeesProcessedPaymentOnce() throws Exception {
        User owner = createPlatformUser(PlatformUserRole.PLATFORM_OWNER);
        PlatformCharge overdue = chargeViaSyntheticGateway(LocalDate.now(ZoneOffset.UTC).minusDays(12));
        PlatformCharge pending = chargeDueOn(LocalDate.now(ZoneOffset.UTC).plusDays(2));
        String ledger = "/api/v1/platform/subscriptions/charge-ledger";

        mockMvc.perform(get(ledger).with(jwt().jwt(token -> token.subject(owner.getId().toString())))
                        .param("page", "0").param("size", "1").param("sort", "dueDate,desc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.size").value(1));

        mockMvc.perform(get(ledger).with(jwt().jwt(token -> token.subject(owner.getId().toString())))
                        .param("companyId", overdue.getCompanyId().toString()).param("status", "OVERDUE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(1))
                .andExpect(jsonPath("$.items[0].id").value(overdue.getId().toString()))
                .andExpect(jsonPath("$.items[0].status").value("OVERDUE"))
                .andExpect(jsonPath("$.items[0].accessLevel").value("BLOCKED"));

        mockMvc.perform(get(ledger).with(jwt().jwt(token -> token.subject(owner.getId().toString())))
                        .param("companyId", pending.getCompanyId().toString()).param("status", "PENDING"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(1))
                .andExpect(jsonPath("$.items[0].id").value(pending.getId().toString()));

        subscriptionDunningService.evaluateCompany(overdue.getCompanyId());
        mockMvc.perform(get(ledger + "/{chargeId}/notices", overdue.getId())
                        .with(jwt().jwt(token -> token.subject(owner.getId().toString()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].status").value("PENDING_DELIVERY"))
                .andExpect(jsonPath("$[0].deliveryAttempts").value(0))
                .andExpect(jsonPath("$[0].recipientEmail").doesNotExist());

        Instant occurredAt = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        PaymentGatewayWebhook confirmation = new PaymentGatewayWebhook(
                "evt-" + UUID.randomUUID(), overdue.getExternalChargeId(),
                PaymentGatewayWebhookEventType.CHARGE_CONFIRMED, occurredAt, Map.of()
        );
        var event = paymentGatewayEventService.receiveVerifiedWebhook(PROVIDER, confirmation, occurredAt);
        paymentGatewayEventProcessingService.process(event.getId());
        var replay = paymentGatewayEventService.receiveVerifiedWebhook(PROVIDER, confirmation, occurredAt);
        assertEquals(event.getId(), replay.getId());
        paymentGatewayEventProcessingService.process(replay.getId());

        mockMvc.perform(get(ledger).with(jwt().jwt(token -> token.subject(owner.getId().toString())))
                        .param("companyId", overdue.getCompanyId().toString()).param("status", "CONFIRMED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(1))
                .andExpect(jsonPath("$.items[0].currency").value("BRL"))
                .andExpect(jsonPath("$.items[0].confirmationObservedAt").value(occurredAt.toString()));

        mockMvc.perform(get(ledger + "/{chargeId}", overdue.getId())
                        .with(jwt().jwt(token -> token.subject(owner.getId().toString()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.subscriptionId").value(overdue.getSubscriptionId().toString()))
                .andExpect(jsonPath("$.company.id").value(overdue.getCompanyId().toString()))
                .andExpect(jsonPath("$.accessLevel").value("FULL"));

        mockMvc.perform(get(ledger + "/{chargeId}", UUID.randomUUID())
                        .with(jwt().jwt(token -> token.subject(owner.getId().toString()))))
                .andExpect(status().isNotFound());
    }

    @Test
    void supportCannotReadChargeLedger() throws Exception {
        User support = createPlatformUser(PlatformUserRole.PLATFORM_SUPPORT);
        mockMvc.perform(get("/api/v1/platform/subscriptions/charge-ledger")
                        .with(jwt().jwt(token -> token.subject(support.getId().toString()))))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/platform/subscriptions/charge-ledger/{chargeId}", UUID.randomUUID())
                        .with(jwt().jwt(token -> token.subject(support.getId().toString()))))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/platform/subscriptions/charge-ledger/{chargeId}/notices", UUID.randomUUID())
                        .with(jwt().jwt(token -> token.subject(support.getId().toString()))))
                .andExpect(status().isForbidden());
    }

    @Test
    void ownerGrantsTrustUnlockRestoresAccessAndRecordsItsAuthor() throws Exception {
        User owner = createPlatformUser(PlatformUserRole.PLATFORM_OWNER);
        PlatformCharge charge = overdueCharge();
        subscriptionDunningService.evaluateCompany(charge.getCompanyId());
        assertEquals(SubscriptionAccessLevel.BLOCKED, companySubscriptionAccessRepository
                .findByCompanyId(charge.getCompanyId())
                .orElseThrow()
                .getAccessLevel());
        Instant expiresAt = Instant.now().plusSeconds(86_400);

        mockMvc.perform(post("/api/v1/platform/subscriptions/charges/{chargeId}/trust-unlocks", charge.getId())
                        .with(jwt().jwt(token -> token.subject(owner.getId().toString())))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{" + "\"reason\":\"Customer committed to paying this week\","
                                + "\"expiresAt\":\"" + expiresAt + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.companyId").value(charge.getCompanyId().toString()))
                .andExpect(jsonPath("$.chargeId").value(charge.getId().toString()))
                .andExpect(jsonPath("$.grantedByUserId").value(owner.getId().toString()));

        assertEquals(1, trustUnlockRepository.countByChargeId(charge.getId()));
        assertEquals(SubscriptionAccessLevel.FULL, companySubscriptionAccessRepository
                .findByCompanyId(charge.getCompanyId())
                .orElseThrow()
                .getAccessLevel());
        assertTrue(auditEventRepository.findByCompanyId(charge.getCompanyId(), PageRequest.of(0, 20))
                .getContent()
                .stream()
                .anyMatch(event -> event.getEntityType().equals("TrustUnlock")
                        && event.getActorType() == AuditActorType.PLATFORM_USER
                        && event.getActorUserId().equals(owner.getId())));
    }

    @Test
    void rejectsTheThirdTrustUnlockForTheSameCharge() throws Exception {
        User owner = createPlatformUser(PlatformUserRole.PLATFORM_OWNER);
        PlatformCharge charge = overdueCharge();

        grant(owner, charge, "First agreement", Instant.now().plusSeconds(86_400)).andExpect(status().isCreated());
        grant(owner, charge, "Second agreement", Instant.now().plusSeconds(172_800)).andExpect(status().isCreated());
        grant(owner, charge, "Third agreement", Instant.now().plusSeconds(259_200))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BUSINESS_RULE_VIOLATION"));

        assertEquals(2, trustUnlockRepository.countByChargeId(charge.getId()));
    }

    @Test
    void platformSupportCannotGrantTrustUnlock() throws Exception {
        User support = createPlatformUser(PlatformUserRole.PLATFORM_SUPPORT);
        PlatformCharge charge = overdueCharge();

        grant(support, charge, "Support cannot grant this", Instant.now().plusSeconds(86_400))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));

        assertEquals(0, trustUnlockRepository.countByChargeId(charge.getId()));
    }

    @Test
    void ownerListsOverdueChargesEligibleForTrustUnlock() throws Exception {
        User owner = createPlatformUser(PlatformUserRole.PLATFORM_OWNER);
        PlatformCharge charge = overdueCharge();
        grant(owner, charge, "Payment promised", Instant.now().plusSeconds(86_400)).andExpect(status().isCreated());

        String item = "$.items[?(@.id == '" + charge.getId() + "')]";
        mockMvc.perform(get("/api/v1/platform/subscriptions/charges")
                        .with(jwt().jwt(token -> token.subject(owner.getId().toString())))
                        .param("eligibleForTrustUnlock", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath(item + ".company.id", contains(charge.getCompanyId().toString())))
                .andExpect(jsonPath(item + ".amount", contains("99.90")))
                .andExpect(jsonPath(item + ".trustUnlocksUsed", contains(1)))
                .andExpect(jsonPath(item + ".trustUnlockLimit", contains(2)))
                .andExpect(jsonPath(item + ".remainingTrustUnlocks", contains(1)))
                .andExpect(jsonPath(item + ".activeTrustUnlock.expiresAt").exists());
    }

    @Test
    void platformSupportCannotListOverdueCharges() throws Exception {
        User support = createPlatformUser(PlatformUserRole.PLATFORM_SUPPORT);

        mockMvc.perform(get("/api/v1/platform/subscriptions/charges")
                        .with(jwt().jwt(token -> token.subject(support.getId().toString()))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
    }

    private org.springframework.test.web.servlet.ResultActions grant(
            User user,
            PlatformCharge charge,
            String reason,
            Instant expiresAt
    ) throws Exception {
        return mockMvc.perform(post("/api/v1/platform/subscriptions/charges/{chargeId}/trust-unlocks", charge.getId())
                .with(jwt().jwt(token -> token.subject(user.getId().toString())))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{" + "\"reason\":\"" + reason + "\",\"expiresAt\":\"" + expiresAt + "\"}"));
    }

    private User createPlatformUser(PlatformUserRole globalRole) {
        User user = User.create("operator-" + UUID.randomUUID() + "@example.com", UserType.PLATFORM);
        user.activate(passwordHasher.hash(PASSWORD), Instant.now());
        User persistedUser = userRepository.save(user);
        platformUserRepository.save(PlatformUser.create(persistedUser.getId(), globalRole));
        return persistedUser;
    }

    private PlatformCharge overdueCharge() {
        return chargeDueOn(LocalDate.now(ZoneOffset.UTC).minusDays(12));
    }

    private PlatformCharge chargeDueOn(LocalDate dueDate) {
        Subscription subscription = createSubscription();
        return platformChargeRepository.save(PlatformCharge.create(
                subscription.getCompanyId(), subscription.getId(), PROVIDER, "trust-key-" + UUID.randomUUID(),
                "cus_123", "pay_" + UUID.randomUUID(), PaymentGatewayBillingMethod.PIX,
                new BigDecimal("99.90"), dueDate, PlatformChargeStatus.PENDING
        ));
    }

    private PlatformCharge chargeViaSyntheticGateway(LocalDate dueDate) {
        Subscription subscription = createSubscription();
        PaymentGateway gateway = mock(PaymentGateway.class);
        PaymentGatewayChargeRequest request = new PaymentGatewayChargeRequest(
                subscription.getId(), "cus_synthetic", new BigDecimal("99.90"), dueDate,
                PaymentGatewayBillingMethod.PIX, "charge-qa-" + UUID.randomUUID()
        );
        when(gateway.providerCode()).thenReturn(PROVIDER);
        when(gateway.createCharge(request)).thenReturn(new PaymentGatewayChargeResult(
                "pay_" + UUID.randomUUID(), PaymentGatewayChargeStatus.PENDING
        ));
        PlatformChargeService service = new PlatformChargeService(gateway, subscriptionRepository, platformChargeRepository, billing);
        PlatformCharge charge = transactionTemplate.execute(tx -> service.createCharge(request));
        PlatformCharge replay = transactionTemplate.execute(tx -> service.createCharge(request));
        assertEquals(charge.getId(), replay.getId());
        verify(gateway).createCharge(request);
        return charge;
    }

    private Subscription createSubscription() {
        Company company = companyRepository.save(Company.create(
                "Construtora Trust Ltda.", null, "DOC-" + UUID.randomUUID().toString().substring(0, 16),
                "trust-" + UUID.randomUUID() + "@example.com", null, null, null
        ));
        return subscriptionRepository.save(Subscription.create(
                company.getId(),
                new CatalogPriceQuote(
                        Set.of(UUID.randomUUID()), new BigDecimal("99.90"), LocalDate.now(ZoneOffset.UTC),
                        CatalogPricingSource.INDIVIDUAL_PLANS, null
                )
        ));
    }

    @Test
    void ownerReviewsUnmatchedEventsAndRetriesLinkedFailuresWithoutLeakingPayload() throws Exception {
        var owner = createPlatformUser(PlatformUserRole.PLATFORM_OWNER);
        var support = createPlatformUser(PlatformUserRole.PLATFORM_SUPPORT);
        String path = "/api/v1/platform/subscriptions/gateway-events";
        var now = Instant.now();
        var event = paymentGatewayEventService.receiveVerifiedWebhook(PROVIDER, new PaymentGatewayWebhook(
                "evt-" + UUID.randomUUID(), "unknown-" + UUID.randomUUID(),
                PaymentGatewayWebhookEventType.CHARGE_CONFIRMED, now, Map.of("private", "ignored")), now);
        paymentGatewayEventProcessingService.process(event.getId());
        var asOwner = jwt().jwt(token -> token.subject(owner.getId().toString()));
        var asSupport = jwt().jwt(token -> token.subject(support.getId().toString()));
        mockMvc.perform(get(path).with(asSupport)).andExpect(status().isForbidden());
        mockMvc.perform(post(path + "/{id}/reprocess", event.getId()).with(asSupport)).andExpect(status().isForbidden());
        mockMvc.perform(get(path).with(asOwner)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(event.getId().toString()))
                .andExpect(jsonPath("$.items[0].attributes").doesNotExist());
        mockMvc.perform(post(path + "/{id}/reprocess", event.getId()).with(asOwner))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.chargeId").doesNotExist());
        var charge = chargeDueOn(LocalDate.now(ZoneOffset.UTC).plusDays(2));
        var linked = paymentGatewayEventService.receiveVerifiedWebhook(PROVIDER, new PaymentGatewayWebhook(
                "evt-" + UUID.randomUUID(), charge.getExternalChargeId(),
                PaymentGatewayWebhookEventType.CHARGE_CONFIRMED, now, Map.of()), now);
        paymentGatewayEventProcessingService.markFailed(linked.getId(), "temporary");
        for (int attempt = 0; attempt < 2; attempt++) {
            mockMvc.perform(post(path + "/{id}/reprocess", linked.getId()).with(asOwner))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PROCESSED"))
                    .andExpect(jsonPath("$.chargeId").value(charge.getId().toString()));
        }
        assertEquals(PlatformChargeStatus.CONFIRMED, platformChargeRepository.findById(charge.getId()).orElseThrow().getStatus());
    }

}
