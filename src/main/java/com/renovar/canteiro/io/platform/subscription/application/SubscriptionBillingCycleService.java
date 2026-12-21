package com.renovar.canteiro.io.platform.subscription.application;

import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.platform.subscription.domain.PaymentGatewayProviderCode;
import com.renovar.canteiro.io.platform.subscription.domain.PlatformCharge;
import com.renovar.canteiro.io.platform.subscription.domain.PlatformChargeRepository;
import com.renovar.canteiro.io.platform.subscription.domain.PlatformChargeStatus;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionBillingRepository;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionBillingRepository.BillableSubscription;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionBillingRepository.BillingPeriod;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionCycleKey;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Gera a mensalidade ou a anuidade de cada assinatura que já saiu do teste grátis.
 * A periodicidade e o valor são os vigentes na data de início do ciclo; o anual cobre doze meses pela chave anual.
 * O vencimento segue o dia em que o teste acabou; a cobrança é criada no gateway alguns dias antes do vencimento.
 * Cada mês é cobrado uma vez (chave por ano-mês). Meses que ficaram para trás não são cobrados de forma retroativa:
 * o ciclo pula para o mês atual, com vencimento de pelo menos 3 dias a partir de hoje.
 */
@Slf4j
@Service
public class SubscriptionBillingCycleService {
    @org.springframework.beans.factory.annotation.Value("${commercial.signup.enabled:true}")
    private boolean commercialEnabled = true;

    static final int LEAD_DAYS = 10;
    static final int MIN_DAYS_TO_PAY = 3;

    private final ObjectProvider<PaymentGateway> gateways;
    private final SubscriptionBillingRepository billing;
    private final PlatformChargeRepository charges;
    private final TransactionTemplate transactions;
    private final AuditEventRecorder audits;
    private final Clock clock;
    private final SubscriptionTrialService trials;
    private final PaymentGatewayBillingMethod defaultMethod;

    public SubscriptionBillingCycleService(ObjectProvider<PaymentGateway> gateways, SubscriptionBillingRepository billing,
                                           PlatformChargeRepository charges, TransactionTemplate transactions,
                                           AuditEventRecorder audits, Clock clock, SubscriptionTrialService trials,
                                           @Value("${platform.billing.default-method:CUSTOMER_CHOICE}") PaymentGatewayBillingMethod defaultMethod) {
        this.gateways = gateways;
        this.billing = billing;
        this.charges = charges;
        this.transactions = transactions;
        this.audits = audits;
        this.clock = clock;
        this.trials = trials;
        this.defaultMethod = defaultMethod;
    }

    public record RunResult(LocalDate runOn, int evaluated, int created, int failed, List<String> failures) { }

    public boolean gatewayConfigured() {
        return gateways.getIfAvailable() != null;
    }

    public RunResult generateDueCharges() {
        if (!commercialEnabled) {
            throw new ApiException(HttpStatus.FORBIDDEN, ErrorCode.BUSINESS_RULE_VIOLATION, "Cobrança comercial fechada.");
        }
        PaymentGateway gateway = gateways.getIfAvailable();
        if (gateway == null) throw new ApiException(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION,
                "Nenhum gateway de pagamento está configurado.", List.of(), "PAYMENT_GATEWAY_NOT_CONFIGURED");
        trials.advanceExpiredTrials();
        LocalDate today = LocalDate.now(clock);
        int evaluated = 0;
        int created = 0;
        List<String> failures = new ArrayList<>();
        for (BillableSubscription subscription : billing.billableSubscriptions()) {
            evaluated++;
            try {
                Optional<PlatformCharge> charge = transactions.execute(status -> createIfDue(gateway, subscription, today));
                if (charge != null && charge.isPresent()) created++;
            } catch (RuntimeException exception) {
                log.warn("Falha ao gerar a mensalidade da assinatura {}", subscription.id(), exception);
                failures.add(subscription.id().toString());
            }
        }
        return new RunResult(today, evaluated, created, failures.size(), List.copyOf(failures));
    }

    private Optional<PlatformCharge> createIfDue(PaymentGateway gateway, BillableSubscription candidate, LocalDate today) {
        var subscription = billing.lockBillable(candidate.companyId(), candidate.id()).orElse(null);
        if (subscription == null) return Optional.empty();
        if (subscription.quotedAmount() == null || subscription.quotedAmount().signum() <= 0) return Optional.empty();
        LocalDate anchor = subscription.trialEndsOn() != null ? subscription.trialEndsOn() : subscription.pricingEffectiveDate();
        YearMonth cycle = billing.nextCycleAfterBilled(subscription.id())
                .or(() -> billing.latestChargeDueDate(subscription.id()).map(last -> YearMonth.from(last).plusMonths(1)))
                .orElse(YearMonth.from(anchor));
        // A troca de periodicidade cancela a renovação já emitida no período antigo: o novo ciclo começa
        // exatamente na data agendada, sem pular o mês daquela cobrança cancelada.
        var change = billing.latestPeriodChange(subscription.companyId(), subscription.id()).map(YearMonth::from).orElse(null);
        if (change != null && change.isBefore(cycle) && !billing.hasActiveCycleCharge(subscription.id(), change)
                && !change.isBefore(YearMonth.from(today).minusMonths(1))) cycle = change;
        if (cycle.isBefore(YearMonth.from(today))) cycle = YearMonth.from(today);
        LocalDate cycleDue = dueDateIn(anchor, cycle);
        if (cycleDue.isAfter(today.plusDays(LEAD_DAYS))) return Optional.empty();
        LocalDate dueDate = cycleDue.isBefore(today.plusDays(MIN_DAYS_TO_PAY)) ? today.plusDays(MIN_DAYS_TO_PAY) : cycleDue;
        var terms = billing.termsOn(subscription.companyId(), subscription.id(), cycleDue);
        boolean annual = terms.billingPeriod() == BillingPeriod.ANNUAL;
        var amount = terms.cycleAmount();
        if (amount == null || amount.signum() <= 0) return Optional.empty();
        PaymentGatewayProviderCode provider = gateway.providerCode();
        String key = SubscriptionCycleKey.of(subscription.id(), cycle, annual);
        charges.lockIdempotencyKey(provider, key);
        if (charges.findByProviderAndIdempotencyKey(provider, key).isPresent()) return Optional.empty();
        String customer = ensureCustomer(gateway, provider, subscription);
        var request = new PaymentGatewayChargeRequest(subscription.id(), customer, amount, dueDate, defaultMethod, key);
        PaymentGatewayChargeResult result = gateway.createCharge(request);
        PlatformCharge charge = charges.save(PlatformCharge.create(subscription.companyId(), subscription.id(), provider, key, customer,
                result.externalChargeId(), defaultMethod, request.amount(), dueDate, toPlatformStatus(result.status())));
        if (result.paymentUrl() != null) billing.savePaymentLink(charge.getId(), result.paymentUrl());
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("subscriptionId", subscription.id().toString());
        after.put("amount", request.amount().toPlainString());
        after.put("dueDate", dueDate.toString());
        after.put("billingMethod", defaultMethod.name());
        audits.recordSystemAction(subscription.companyId(), AuditModule.PLATFORM, AuditAction.CREATE, "PlatformCharge", charge.getId(),
                null, after, Map.of("origin", "subscription-billing-cycle", "cycle", cycle.toString(),
                        "billingPeriod", terms.billingPeriod().name()));
        return Optional.of(charge);
    }

    private String ensureCustomer(PaymentGateway gateway, PaymentGatewayProviderCode provider, BillableSubscription subscription) {
        return billing.gatewayCustomer(subscription.companyId(), provider.value()).orElseGet(() -> {
            var profile = billing.companyProfile(subscription.companyId())
                    .orElseThrow(() -> new IllegalStateException("A empresa da assinatura não existe."));
            String external = gateway.createCustomer(new PaymentGatewayCustomerRequest(profile.companyId(), profile.corporateName(),
                    profile.document(), profile.email(), profile.phone())).externalCustomerId();
            billing.saveGatewayCustomer(subscription.companyId(), provider.value(), external);
            return billing.gatewayCustomer(subscription.companyId(), provider.value()).orElse(external);
        });
    }

    /** Vencimento do mês, mantendo o dia do vencimento original (ou o último dia do mês, quando ele é menor). */
    static LocalDate dueDateIn(LocalDate anchor, YearMonth cycle) {
        return cycle.atDay(Math.min(anchor.getDayOfMonth(), cycle.lengthOfMonth()));
    }

    private static PlatformChargeStatus toPlatformStatus(PaymentGatewayChargeStatus status) {
        return switch (status) {
            case PENDING -> PlatformChargeStatus.PENDING;
            case CONFIRMED -> PlatformChargeStatus.CONFIRMED;
            case OVERDUE -> PlatformChargeStatus.OVERDUE;
            case CANCELLED -> PlatformChargeStatus.CANCELLED;
        };
    }
}
