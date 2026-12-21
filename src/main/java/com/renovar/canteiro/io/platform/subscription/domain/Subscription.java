package com.renovar.canteiro.io.platform.subscription.domain;

import com.renovar.canteiro.io.platform.catalog.domain.CatalogPriceQuote;
import com.renovar.canteiro.io.platform.catalog.domain.CatalogPricingSource;
import lombok.Getter;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

@Getter
public final class Subscription {
    /** Dias de teste grátis de quem ativa a conta. */
    public static final int TRIAL_DAYS = 14;
    /** Prazo das assinaturas que entraram em teste antes da redução para 14 dias. */
    private static final int LEGACY_TRIAL_DAYS = 30;
    /** Meses em que o preço contratado fica garantido, contados da primeira mensalidade (fim do teste). */
    public static final int PRICE_GUARANTEE_MONTHS = 12;


    private final UUID id;
    private final UUID companyId;
    private SubscriptionStatus status;
    private final BigDecimal quotedAmount;
    private final BigDecimal initialAnnualAmount;
    private final CatalogPricingSource pricingSource;
    private final UUID planBundleId;
    private final LocalDate pricingEffectiveDate;
    private LocalDate trialStartedOn;
    private LocalDate trialEndsOn;
    private LocalDate priceGuaranteedUntil;
    /** Nasceu da passagem de uma cortesia para pagante: o período livre vai até a primeira cobrança combinada. */
    private final boolean fromCourtesy;
    private final Instant createdAt;
    private final Instant updatedAt;

    private Subscription(
            UUID id,
            UUID companyId,
            SubscriptionStatus status,
            BigDecimal quotedAmount,
            CatalogPricingSource pricingSource,
            UUID planBundleId,
            LocalDate pricingEffectiveDate,
            LocalDate trialStartedOn,
            LocalDate trialEndsOn,
            LocalDate priceGuaranteedUntil,
            boolean fromCourtesy,
            BigDecimal initialAnnualAmount,
            Instant createdAt,
            Instant updatedAt
    ) {
        this.id = id;
        this.companyId = requireCompanyId(companyId);
        this.status = requireStatus(status);
        this.quotedAmount = requireQuotedAmount(quotedAmount);
        this.pricingSource = requirePricingSource(pricingSource);
        this.planBundleId = requirePlanBundle(pricingSource, planBundleId);
        this.pricingEffectiveDate = requirePricingEffectiveDate(pricingEffectiveDate);
        this.trialStartedOn = trialStartedOn;
        this.trialEndsOn = trialEndsOn;
        this.fromCourtesy = fromCourtesy;
        if (initialAnnualAmount != null && (fromCourtesy || initialAnnualAmount.signum() <= 0)) {
            throw new IllegalArgumentException("Anuidade inicial inválida.");
        }
        this.initialAnnualAmount = initialAnnualAmount == null ? null : requireQuotedAmount(initialAnnualAmount);
        requireTrialDates(status, trialStartedOn, trialEndsOn, fromCourtesy);
        this.priceGuaranteedUntil = requirePriceGuarantee(status, trialEndsOn, priceGuaranteedUntil);
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
    }

    public static Subscription create(UUID companyId, CatalogPriceQuote quote) {
        return create(companyId, quote, null);
    }

    public static Subscription create(UUID companyId, CatalogPriceQuote quote, BigDecimal initialAnnualAmount) {
        if (quote == null) {
            throw new IllegalArgumentException("A assinatura precisa de uma cotação.");
        }
        return new Subscription(
                null,
                companyId,
                SubscriptionStatus.PENDING_ACTIVATION,
                quote.amount(),
                quote.source(),
                quote.planBundleId(),
                quote.effectiveDate(),
                null,
                null,
                null,
                false,
                initialAnnualAmount,
                null,
                null
        );
    }

    /**
     * Assinatura paga combinada com quem estava em cortesia. Fica livre de cobrança até firstChargeOn, que passa a ser
     * o dia do vencimento e o início da garantia de preço.
     */
    public static Subscription createFromCourtesy(UUID companyId, CatalogPriceQuote quote, LocalDate convertedOn,
                                                  LocalDate firstChargeOn) {
        if (quote == null || convertedOn == null || firstChargeOn == null) {
            throw new IllegalArgumentException("Informe a cotação, a data da passagem e a primeira cobrança.");
        }
        return new Subscription(null, companyId, SubscriptionStatus.TRIAL, quote.amount(), quote.source(), quote.planBundleId(),
                quote.effectiveDate(), convertedOn, firstChargeOn, guaranteeEnd(firstChargeOn), true, null, null, null);
    }

    public static Subscription rehydrate(
            UUID id,
            UUID companyId,
            SubscriptionStatus status,
            BigDecimal quotedAmount,
            CatalogPricingSource pricingSource,
            UUID planBundleId,
            LocalDate pricingEffectiveDate,
            LocalDate trialStartedOn,
            LocalDate trialEndsOn,
            Instant createdAt,
            Instant updatedAt
    ) {
        return rehydrate(id, companyId, status, quotedAmount, pricingSource, planBundleId, pricingEffectiveDate,
                trialStartedOn, trialEndsOn, trialEndsOn == null ? null : guaranteeEnd(trialEndsOn), createdAt, updatedAt);
    }

    public static Subscription rehydrate(
            UUID id,
            UUID companyId,
            SubscriptionStatus status,
            BigDecimal quotedAmount,
            CatalogPricingSource pricingSource,
            UUID planBundleId,
            LocalDate pricingEffectiveDate,
            LocalDate trialStartedOn,
            LocalDate trialEndsOn,
            LocalDate priceGuaranteedUntil,
            Instant createdAt,
            Instant updatedAt
    ) {
        return rehydrate(id, companyId, status, quotedAmount, pricingSource, planBundleId, pricingEffectiveDate,
                trialStartedOn, trialEndsOn, priceGuaranteedUntil, false, null, createdAt, updatedAt);
    }

    public static Subscription rehydrate(
            UUID id,
            UUID companyId,
            SubscriptionStatus status,
            BigDecimal quotedAmount,
            CatalogPricingSource pricingSource,
            UUID planBundleId,
            LocalDate pricingEffectiveDate,
            LocalDate trialStartedOn,
            LocalDate trialEndsOn,
            LocalDate priceGuaranteedUntil,
            boolean fromCourtesy,
            BigDecimal initialAnnualAmount,
            Instant createdAt,
            Instant updatedAt
    ) {
        return new Subscription(
                id,
                companyId,
                status,
                quotedAmount,
                pricingSource,
                planBundleId,
                pricingEffectiveDate,
                trialStartedOn,
                trialEndsOn,
                priceGuaranteedUntil,
                fromCourtesy,
                initialAnnualAmount,
                createdAt,
                updatedAt
        );
    }

    public boolean startTrial(LocalDate startedOn) {
        if (status != SubscriptionStatus.PENDING_ACTIVATION) {
            return false;
        }
        if (startedOn == null) {
            throw new IllegalArgumentException("Informe a data de início do teste.");
        }
        status = SubscriptionStatus.TRIAL;
        trialStartedOn = startedOn;
        trialEndsOn = startedOn.plusDays(TRIAL_DAYS);
        priceGuaranteedUntil = guaranteeEnd(trialEndsOn);
        return true;
    }

    public boolean advanceTrial(LocalDate currentDate) {
        if (currentDate == null) {
            throw new IllegalArgumentException("Informe a data da mudança da assinatura.");
        }
        if (status != SubscriptionStatus.TRIAL || currentDate.isBefore(trialEndsOn)) {
            return false;
        }
        status = SubscriptionStatus.AWAITING_PAYMENT;
        return true;
    }

    /** Último dia com o preço garantido: 12 meses a partir da primeira mensalidade, que vence no fim do teste. */
    static LocalDate guaranteeEnd(LocalDate firstChargeOn) {
        return firstChargeOn.plusMonths(PRICE_GUARANTEE_MONTHS).minusDays(1);
    }

    private static LocalDate requirePriceGuarantee(SubscriptionStatus status, LocalDate trialEndsOn, LocalDate priceGuaranteedUntil) {
        if (status == SubscriptionStatus.PENDING_ACTIVATION) {
            if (priceGuaranteedUntil != null) throw new IllegalArgumentException("Uma assinatura pendente ainda não tem garantia de preço.");
            return null;
        }
        if (priceGuaranteedUntil == null || trialEndsOn == null || !priceGuaranteedUntil.isAfter(trialEndsOn)) {
            throw new IllegalArgumentException("A garantia de preço precisa terminar depois do fim do teste.");
        }
        return priceGuaranteedUntil;
    }

    private static UUID requireCompanyId(UUID companyId) {
        if (companyId == null) {
            throw new IllegalArgumentException("A assinatura precisa estar ligada a uma empresa.");
        }
        return companyId;
    }

    private static SubscriptionStatus requireStatus(SubscriptionStatus status) {
        if (status == null) {
            throw new IllegalArgumentException("Informe a situação da assinatura.");
        }
        return status;
    }

    private static BigDecimal requireQuotedAmount(BigDecimal quotedAmount) {
        if (quotedAmount == null || quotedAmount.signum() < 0) {
            throw new IllegalArgumentException("O valor cotado da assinatura não pode ser negativo.");
        }
        try {
            return quotedAmount.setScale(2, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException("O valor cotado da assinatura pode ter no máximo duas casas decimais.", exception);
        }
    }

    private static CatalogPricingSource requirePricingSource(CatalogPricingSource pricingSource) {
        if (pricingSource == null) {
            throw new IllegalArgumentException("Informe a origem do preço da assinatura.");
        }
        return pricingSource;
    }

    private static UUID requirePlanBundle(CatalogPricingSource pricingSource, UUID planBundleId) {
        if (pricingSource == CatalogPricingSource.PLAN_BUNDLE && planBundleId == null) {
            throw new IllegalArgumentException("A assinatura de pacote precisa do pacote de planos.");
        }
        if (pricingSource == CatalogPricingSource.INDIVIDUAL_PLANS && planBundleId != null) {
            throw new IllegalArgumentException("Uma assinatura de plano avulso não pode ter pacote.");
        }
        return planBundleId;
    }

    private static LocalDate requirePricingEffectiveDate(LocalDate pricingEffectiveDate) {
        if (pricingEffectiveDate == null) {
            throw new IllegalArgumentException("Informe a data de vigência do preço da assinatura.");
        }
        return pricingEffectiveDate;
    }

    private static void requireTrialDates(
            SubscriptionStatus status,
            LocalDate trialStartedOn,
            LocalDate trialEndsOn,
            boolean fromCourtesy
    ) {
        if (status == SubscriptionStatus.PENDING_ACTIVATION
                && (trialStartedOn != null || trialEndsOn != null || fromCourtesy)) {
            throw new IllegalArgumentException("Uma assinatura pendente não pode ter datas de teste.");
        }
        if (fromCourtesy) {
            if (trialStartedOn == null || trialEndsOn == null || !trialEndsOn.isAfter(trialStartedOn)) {
                throw new IllegalArgumentException("A primeira cobrança precisa ser depois do fim da cortesia.");
            }
            return;
        }
        if (status != SubscriptionStatus.PENDING_ACTIVATION
                && (trialStartedOn == null || trialEndsOn == null || !(trialEndsOn.equals(trialStartedOn.plusDays(TRIAL_DAYS))
                        || trialEndsOn.equals(trialStartedOn.plusDays(LEGACY_TRIAL_DAYS))))) {
            throw new IllegalArgumentException("A assinatura em teste precisa manter o prazo de teste contratado.");
        }
    }
}
