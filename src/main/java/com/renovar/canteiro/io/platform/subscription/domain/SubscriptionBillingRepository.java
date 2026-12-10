package com.renovar.canteiro.io.platform.subscription.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Leituras e registros da cobrança mensal dos assinantes que não cabem no agregado da cobrança. */
public interface SubscriptionBillingRepository {

    List<BillableSubscription> billableSubscriptions();

    Optional<LocalDate> latestChargeDueDate(UUID subscriptionId);

    /** Último mês já cobrado pelo ciclo automático (pela chave "subscription-cycle-{id}-AAAA-MM"). */
    Optional<java.time.YearMonth> latestBilledCycle(UUID subscriptionId);

    Optional<String> gatewayCustomer(UUID companyId, String provider);

    void saveGatewayCustomer(UUID companyId, String provider, String externalCustomerId);

    Optional<CompanyProfile> companyProfile(UUID companyId);

    void savePaymentLink(UUID chargeId, String paymentUrl);

    Map<UUID, String> paymentLinks(Collection<UUID> chargeIds);

    void insertManualPayment(ManualPayment payment);

    Map<UUID, ManualPayment> manualPayments(Collection<UUID> chargeIds);

    Optional<SubscriptionOverview> currentSubscription(UUID companyId);

    List<CompanyCharge> chargesByCompany(UUID companyId, int limit);

    List<DelinquentCharge> unpaidChargesDueBefore(LocalDate today);

    record BillableSubscription(UUID id, UUID companyId, BigDecimal quotedAmount, LocalDate trialEndsOn, LocalDate pricingEffectiveDate) { }

    record CompanyProfile(UUID companyId, String corporateName, String tradeName, String document, String email, String phone) { }

    record ManualPayment(UUID id, UUID chargeId, UUID companyId, LocalDate receivedOn, BigDecimal amount, String paymentMethod,
                         String note, String proofFilename, String proofContentType, Integer proofSize, String proofSha256,
                         String proofStorageKey, UUID recordedByUserId, boolean gatewaySynced, Instant createdAt) {
        public boolean hasProof() { return proofStorageKey != null; }
    }

    record SubscriptionOverview(UUID id, UUID companyId, SubscriptionStatus status, BigDecimal quotedAmount, LocalDate trialStartedOn,
                                LocalDate trialEndsOn, List<String> plans, SubscriptionAccessLevel accessLevel) { }

    record CompanyCharge(UUID id, UUID subscriptionId, String billingMethod, BigDecimal amount, LocalDate dueDate,
                         PlatformChargeStatus status, Instant lastGatewayEventAt, Instant updatedAt) { }

    record DelinquentCharge(UUID chargeId, UUID companyId, String companyName, String companyDocument, String companyEmail,
                            LocalDate dueDate, BigDecimal amount, PlatformChargeStatus status, SubscriptionAccessLevel accessLevel,
                            Instant trustUnlockExpiresAt) { }
}
