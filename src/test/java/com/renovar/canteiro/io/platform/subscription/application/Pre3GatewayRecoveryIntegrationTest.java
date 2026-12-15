package com.renovar.canteiro.io.platform.subscription.application;

import com.renovar.canteiro.io.AbstractPostgresIntegrationTest;
import com.renovar.canteiro.io.platform.catalog.domain.CatalogPriceQuote;
import com.renovar.canteiro.io.platform.catalog.domain.CatalogPricingSource;
import com.renovar.canteiro.io.platform.company.domain.Company;
import com.renovar.canteiro.io.platform.company.domain.CompanyRepository;
import com.renovar.canteiro.io.platform.subscription.domain.PaymentGatewayEvent;
import com.renovar.canteiro.io.platform.subscription.domain.PaymentGatewayEventRepository;
import com.renovar.canteiro.io.platform.subscription.domain.PaymentGatewayEventStatus;
import com.renovar.canteiro.io.platform.subscription.domain.PaymentGatewayProviderCode;
import com.renovar.canteiro.io.platform.subscription.domain.PlatformCharge;
import com.renovar.canteiro.io.platform.subscription.domain.PlatformChargeRepository;
import com.renovar.canteiro.io.platform.subscription.domain.PlatformChargeStatus;
import com.renovar.canteiro.io.platform.subscription.domain.Subscription;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionAccessLevel;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@TestPropertySource(properties = "subscription.payment-synchronization.enabled=false")
class Pre3GatewayRecoveryIntegrationTest extends AbstractPostgresIntegrationTest {

    @Autowired
    private CompanyRepository companies;
    @Autowired
    private SubscriptionRepository subscriptions;
    @Autowired
    private PlatformChargeRepository charges;
    @Autowired
    private PaymentReconciliationLifecycleService lifecycle;
    @Autowired
    private CompanySubscriptionAccessService access;
    @Autowired
    private Clock clock;

    @Autowired
    private PaymentGatewayEventRepository events;
    @Autowired
    private PaymentGatewayEventProcessingService processor;

    @Test
    void keepsAccessBlockedDuringOutageAndIgnoresDelayedOverdueAfterRecovery() {
        UUID companyId = companies.save(Company.create(
                "Reconciliação Sintética Ltda.", null, "QA-" + UUID.randomUUID().toString().substring(0, 12),
                "reconciliation-" + UUID.randomUUID() + "@example.com", null, null, null
        )).getId();
        LocalDate today = LocalDate.now(clock);
        BigDecimal amount = new BigDecimal("99.90");
        UUID subscriptionId = subscriptions.save(Subscription.create(companyId, new CatalogPriceQuote(
                Set.of(UUID.randomUUID()), amount, today, CatalogPricingSource.INDIVIDUAL_PLANS, null
        ))).getId();
        PlatformCharge charge = charges.save(PlatformCharge.create(
                companyId, subscriptionId, new PaymentGatewayProviderCode("QA_GATEWAY"), UUID.randomUUID().toString(),
                "cus_synthetic", "pay_" + UUID.randomUUID(), PaymentGatewayBillingMethod.PIX,
                amount, today.minusDays(12), PlatformChargeStatus.PENDING
        ));
        PaymentGateway gateway = mock(PaymentGateway.class);
        when(gateway.findChargeStatus(charge.getExternalChargeId()))
                .thenThrow(new PaymentGatewayException("Synthetic outage"))
                .thenReturn(PaymentGatewayChargeStatus.CONFIRMED);
        PaymentReconciliationService reconciliation = new PaymentReconciliationService(gateway, charges, lifecycle);

        assertEquals(SubscriptionAccessLevel.BLOCKED, access.resolveAccessLevel(companyId));
        assertEquals(0, reconciliation.reconcile(50));
        assertEquals(PlatformChargeStatus.PENDING, charges.findById(charge.getId()).orElseThrow().getStatus());
        assertEquals(SubscriptionAccessLevel.BLOCKED, access.resolveAccessLevel(companyId));
        assertEquals(1, reconciliation.reconcile(50));
        assertEquals(0, reconciliation.reconcile(50));

        PlatformCharge confirmed = charges.findById(charge.getId()).orElseThrow();
        assertEquals(PlatformChargeStatus.CONFIRMED, confirmed.getStatus());
        assertNotNull(confirmed.getLastGatewayEventAt());
        assertEquals(SubscriptionAccessLevel.FULL, access.resolveAccessLevel(companyId));

        var provider = new PaymentGatewayProviderCode("QA_GATEWAY");
        var webhook = new PaymentGatewayWebhook(UUID.randomUUID().toString(), charge.getExternalChargeId(),
                PaymentGatewayWebhookEventType.CHARGE_OVERDUE,
                confirmed.getLastGatewayEventAt().minusSeconds(600), Map.of());
        var delayed = events.save(PaymentGatewayEvent.receive(provider, webhook, clock.instant()));
        processor.process(delayed.getId());
        processor.process(delayed.getId());
        assertEquals(PaymentGatewayEventStatus.PROCESSED, events.findByProviderAndExternalEventId(
                provider, webhook.externalEventId()).orElseThrow().getStatus());
        var after = charges.findById(charge.getId()).orElseThrow();
        assertEquals(PlatformChargeStatus.CONFIRMED, after.getStatus());
        assertEquals(confirmed.getLastGatewayEventAt(), after.getLastGatewayEventAt());
        assertEquals(SubscriptionAccessLevel.FULL, access.resolveAccessLevel(companyId));
    }
}
