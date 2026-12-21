package com.renovar.canteiro.io.platform.subscription.application;

import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.platform.subscription.domain.PaymentGatewayProviderCode;
import com.renovar.canteiro.io.platform.subscription.domain.PlatformCharge;
import com.renovar.canteiro.io.platform.subscription.domain.PlatformChargeRepository;
import com.renovar.canteiro.io.platform.subscription.domain.PlatformChargeStatus;
import com.renovar.canteiro.io.platform.subscription.domain.Subscription;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionBillingRepository;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionRepository;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SubscriptionUpgradeChargeServiceTest {
    private final UUID company = UUID.randomUUID();
    private final UUID subscription = UUID.randomUUID();
    private final UUID request = UUID.randomUUID();
    private final UUID id = UUID.randomUUID();
    private final PaymentGateway gateway = mock(PaymentGateway.class);
    private final PaymentGatewayProviderCode provider = new PaymentGatewayProviderCode("TEST");
    private final PlatformChargeRepository charges = mock(PlatformChargeRepository.class);
    private final SubscriptionRepository subscriptions = mock(SubscriptionRepository.class);
    private final SubscriptionBillingRepository billing = mock(SubscriptionBillingRepository.class);
    private final BigDecimal amount = new BigDecimal("21.50");
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-14T12:00:00Z"), ZoneOffset.UTC);
    private final LocalDate today = LocalDate.now(clock);
    private final LocalDate end = LocalDate.of(2027, 1, 1);
    private final String renewal = "subscription-cycle-" + subscription + "-2027-01";
    private final String upgrade = "subscription-upgrade-" + request;
    private SubscriptionUpgradeChargeService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setup() {
        ObjectProvider<PaymentGateway> gateways = mock(ObjectProvider.class);
        when(gateways.getIfAvailable()).thenReturn(gateway);
        when(gateway.providerCode()).thenReturn(provider);
        var current = mock(Subscription.class);
        when(current.getCompanyId()).thenReturn(company);
        when(subscriptions.findById(subscription)).thenReturn(Optional.of(current));
        service = new SubscriptionUpgradeChargeService(gateways, charges, billing, subscriptions,
                mock(AuditEventRecorder.class), clock);
    }

    private PlatformCharge saved(String key, PlatformChargeStatus status) {
        return PlatformCharge.rehydrate(id, company, subscription, provider, key, "customer", "payment",
                PaymentGatewayBillingMethod.CUSTOMER_CHOICE, amount, key.equals(renewal) ? end : today.plusDays(3),
                status, clock.instant(), clock.instant(), null);
    }

    @Test
    void billsDifferenceOnceAndPreservesPaymentLink() {
        var posted = saved(upgrade, PlatformChargeStatus.PENDING);
        when(billing.gatewayCustomer(company, provider.value())).thenReturn(Optional.of("customer"));
        var command = new PaymentGatewayChargeRequest(subscription, "customer", amount, today.plusDays(3),
                PaymentGatewayBillingMethod.CUSTOMER_CHOICE, upgrade);
        when(gateway.createCharge(command)).thenReturn(new PaymentGatewayChargeResult("payment",
                PaymentGatewayChargeStatus.PENDING, "https://example.test/payment"));
        when(charges.save(any())).thenReturn(posted);
        assertEquals(id, service.charge(company, subscription, request, amount, today));
        when(charges.findByProviderAndIdempotencyKey(provider, upgrade)).thenReturn(Optional.of(posted));
        assertEquals(id, service.charge(company, subscription, request, amount, today));
        assertThrows(ApiException.class, () -> service.charge(company, subscription, request, BigDecimal.ONE, today));
        verify(gateway).createCharge(command);
        verify(billing).savePaymentLink(id, "https://example.test/payment");
    }

    @Test
    void refusesNonPositiveAndCrossCompanyCharges() {
        assertThrows(ApiException.class, () -> service.charge(company, subscription, request, BigDecimal.ZERO, today));
        assertThrows(ApiException.class, () -> service.charge(UUID.randomUUID(), subscription, request, amount, today));
        verify(gateway, never()).createCharge(any());
    }

    @Test
    void cancelsOnlyTheExpectedPendingRenewal() {
        var pending = saved(renewal, PlatformChargeStatus.PENDING);
        when(charges.findByIdForUpdate(id)).thenReturn(Optional.of(pending));
        when(gateway.cancelPendingRenewal("payment", renewal)).thenReturn(true);
        service.cancelRenewal(company, subscription, id, end);
        verify(charges).save(pending);
        assertEquals(PlatformChargeStatus.CANCELLED, pending.getStatus());
    }

    @Test
    void refusesPaidOtherPeriodOtherCompanyAndUpgrade() {
        when(charges.findByIdForUpdate(id)).thenReturn(Optional.of(saved(renewal, PlatformChargeStatus.CONFIRMED)));
        assertThrows(ApiException.class, () -> service.cancelRenewal(company, subscription, id, end));
        when(charges.findByIdForUpdate(id)).thenReturn(Optional.of(saved(renewal, PlatformChargeStatus.PENDING)));
        assertThrows(ApiException.class, () -> service.cancelRenewal(company, subscription, id, end.minusMonths(1)));
        assertThrows(ApiException.class, () -> service.cancelRenewal(UUID.randomUUID(), subscription, id, end));
        when(charges.findByIdForUpdate(id)).thenReturn(Optional.of(saved(upgrade, PlatformChargeStatus.PENDING)));
        assertThrows(ApiException.class, () -> service.cancelRenewal(company, subscription, id, end));
        verify(gateway, never()).cancelPendingRenewal(any(), any());
    }
}
