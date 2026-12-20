package com.renovar.canteiro.io.platform.subscription.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Leituras e registros da cobrança mensal ou anual dos assinantes que não cabem no agregado da cobrança. */
public interface SubscriptionBillingRepository {

    List<BillableSubscription> billableSubscriptions();

    /** Locks the company before loading the current price and renewal decision. */
    Optional<BillableSubscription> lockBillable(UUID companyId, UUID subscriptionId);

    boolean lockAndCheckCancellation(UUID companyId, UUID subscriptionId);

    /** Data de término (exclusiva) do cancelamento já em vigor na assinatura mais recente. */
    Optional<LocalDate> endedOn(UUID companyId, LocalDate today);

    default boolean hasEnded(UUID companyId, LocalDate today) {
        return endedOn(companyId, today).isPresent();
    }

    record Cancellation(UUID requestId, UUID companyId, UUID subscriptionId, LocalDate effectiveOn) { }

    List<Cancellation> pendingTerminations(LocalDate today);

    boolean recordTermination(Cancellation cancellation, Instant now);

    Optional<LocalDate> latestChargeDueDate(UUID subscriptionId);

    /**
     * Mês em que começa o ciclo seguinte ao último já emitido, mensal ou anual (pelas chaves de {@link SubscriptionCycleKey}).
     * Cobranças canceladas continuam contando, como antes do anual.
     */
    Optional<java.time.YearMonth> nextCycleAfterBilled(UUID subscriptionId);

    /** Existe cobrança de ciclo não cancelada, mensal ou anual, começando neste mês. */
    boolean hasActiveCycleCharge(UUID subscriptionId, java.time.YearMonth start);

    /** Data de início da última troca de periodicidade registrada pelo assinante. */
    Optional<LocalDate> latestPeriodChange(UUID companyId, UUID subscriptionId);

    /** Condições comerciais em vigor na data: a última troca de plano ou de periodicidade já iniciada, ou a contratação. */
    Terms termsOn(UUID companyId, UUID subscriptionId, LocalDate date);

    record Terms(BillingPeriod billingPeriod, BigDecimal monthlyAmount, BigDecimal annualAmount) {
        public BigDecimal cycleAmount() {
            return billingPeriod == BillingPeriod.ANNUAL ? annualAmount : monthlyAmount;
        }
    }

    enum BillingPeriod { MONTHLY, ANNUAL }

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

    /**
     * quotedAmount é a mensalidade da composição em vigor; no anual, annualAmount é o valor cobrado por ciclo.
     * courtesy: está em cortesia agora, sem cobrança. fromCourtesy: assinatura paga que nasceu de uma cortesia, em que
     * trialEndsOn é a primeira cobrança combinada.
     */
    record SubscriptionOverview(UUID id, UUID companyId, SubscriptionStatus status, BigDecimal quotedAmount, LocalDate trialStartedOn,
                                LocalDate trialEndsOn, List<String> plans, SubscriptionAccessLevel accessLevel,
                                BillingPeriod billingPeriod, BigDecimal annualAmount, LocalDate priceGuaranteedUntil,
                                boolean courtesy, boolean fromCourtesy) { }

    record CompanyCharge(UUID id, UUID subscriptionId, String billingMethod, BigDecimal amount, LocalDate dueDate,
                         PlatformChargeStatus status, Instant lastGatewayEventAt, Instant updatedAt) { }

    record DelinquentCharge(UUID chargeId, UUID companyId, String companyName, String companyDocument, String companyEmail,
                            LocalDate dueDate, BigDecimal amount, PlatformChargeStatus status, SubscriptionAccessLevel accessLevel,
                            Instant trustUnlockExpiresAt) { }
}
