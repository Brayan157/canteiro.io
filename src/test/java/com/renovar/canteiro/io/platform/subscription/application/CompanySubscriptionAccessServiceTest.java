package com.renovar.canteiro.io.platform.subscription.application;

import com.renovar.canteiro.io.platform.subscription.domain.PaymentGatewayProviderCode;
import com.renovar.canteiro.io.platform.subscription.domain.PlatformCharge;
import com.renovar.canteiro.io.platform.subscription.domain.PlatformChargeRepository;
import com.renovar.canteiro.io.platform.subscription.domain.PlatformChargeStatus;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionAccessLevel;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionBillingRepository;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionDataRetentionPolicy;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionDunningPolicy;
import com.renovar.canteiro.io.platform.subscription.domain.TrustUnlockRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CompanySubscriptionAccessServiceTest {

    private static final UUID COMPANY_ID = UUID.randomUUID();
    private static final UUID CHARGE_ID = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-08-22T12:00:00Z");

    @Mock
    private PlatformChargeRepository platformChargeRepository;
    @Mock
    private TrustUnlockRepository trustUnlockRepository;
    @Mock
    private SubscriptionBillingRepository billing;

    @Test
    void restoresRestrictionAsSoonAsNoTrustUnlockIsActive() {
        PlatformCharge charge = PlatformCharge.rehydrate(
                CHARGE_ID, COMPANY_ID, UUID.randomUUID(), new PaymentGatewayProviderCode("TEST_GATEWAY"),
                "charge-key", "cus_123", "pay_123", PaymentGatewayBillingMethod.PIX,
                new BigDecimal("99.90"), LocalDate.of(2026, 8, 12), PlatformChargeStatus.PENDING, null, null
        );
        when(platformChargeRepository.findOutstandingByCompanyId(COMPANY_ID)).thenReturn(List.of(charge));
        when(trustUnlockRepository.findActiveChargeIdsByCompanyId(COMPANY_ID, NOW)).thenReturn(Set.of(CHARGE_ID));

        assertEquals(SubscriptionAccessLevel.FULL, service().resolveAccessLevel(COMPANY_ID));

        when(trustUnlockRepository.findActiveChargeIdsByCompanyId(COMPANY_ID, NOW)).thenReturn(Set.of());

        assertEquals(SubscriptionAccessLevel.BLOCKED, service().resolveAccessLevel(COMPANY_ID));
    }

    @Test
    void endedSubscriptionStaysReadOnlyDuringRetentionAndIsBlockedOnTheDeletionDay() {
        LocalDate today = LocalDate.ofInstant(NOW, ZoneOffset.UTC);
        LocalDate endedOn = today.minusDays(89);
        when(billing.endedOn(COMPANY_ID, today)).thenReturn(Optional.of(endedOn));

        var access = service().resolveAccess(COMPANY_ID);

        assertEquals(SubscriptionAccessLevel.ENDED_READ_ONLY, access.level());
        assertEquals(today.plusDays(1), access.dataDeletionOn());

        when(billing.endedOn(COMPANY_ID, today)).thenReturn(Optional.of(today.minusDays(90)));

        var expired = service().resolveAccess(COMPANY_ID);

        assertEquals(SubscriptionAccessLevel.BLOCKED, expired.level());
        assertEquals(today, expired.dataDeletionOn());
    }

    @Test
    void endedSubscriptionIgnoresLatePaymentsAndDunning() {
        LocalDate today = LocalDate.ofInstant(NOW, ZoneOffset.UTC);
        when(billing.endedOn(COMPANY_ID, today)).thenReturn(Optional.of(today));

        assertEquals(SubscriptionAccessLevel.ENDED_READ_ONLY, service().resolveAccessLevel(COMPANY_ID));
        verifyNoInteractions(platformChargeRepository, trustUnlockRepository);
    }

    @Test
    void retentionShorterThanThirtyDaysIsRejected() {
        assertThrows(IllegalStateException.class, () -> new SubscriptionDataRetentionPolicy(10));
    }

    private CompanySubscriptionAccessService service() {
        return new CompanySubscriptionAccessService(
                platformChargeRepository,
                trustUnlockRepository,
                new SubscriptionDunningPolicy(),
                Clock.fixed(NOW, ZoneOffset.UTC), billing, new SubscriptionDataRetentionPolicy(90)
        );
    }
}
