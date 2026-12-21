package com.renovar.canteiro.io.platform.subscription.application;

import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.platform.subscription.domain.PlatformCharge;
import com.renovar.canteiro.io.platform.subscription.domain.PlatformChargeRepository;
import com.renovar.canteiro.io.platform.subscription.domain.PlatformChargeStatus;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionBillingRepository;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionCycleKey;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionRepository;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class SubscriptionUpgradeChargeService {
    private final ObjectProvider<PaymentGateway> gateways;
    private final PlatformChargeRepository charges;
    private final SubscriptionBillingRepository billing;
    private final SubscriptionRepository subscriptions;
    private final AuditEventRecorder audits;
    private final Clock clock;

    @Value("${platform.billing.default-method:CUSTOMER_CHOICE}")
    private PaymentGatewayBillingMethod method = PaymentGatewayBillingMethod.CUSTOMER_CHOICE;

    public UUID charge(UUID companyId, UUID subscriptionId, UUID requestId, BigDecimal amount, LocalDate today) {
        if (amount == null || amount.signum() <= 0 || requestId == null) throw conflict();
        subscriptions.findById(subscriptionId).filter(s -> companyId.equals(s.getCompanyId())).orElseThrow(this::conflict);
        var gateway = gateway();
        var provider = gateway.providerCode();
        String key = "subscription-upgrade-" + requestId;
        charges.lockIdempotencyKey(provider, key);
        var existing = charges.findByProviderAndIdempotencyKey(provider, key);
        if (existing.isPresent()) {
            var previous = existing.get();
            if (!companyId.equals(previous.getCompanyId()) || !subscriptionId.equals(previous.getSubscriptionId())
                    || amount.compareTo(previous.getAmount()) != 0 || previous.getStatus() == PlatformChargeStatus.CANCELLED) {
                throw conflict();
            }
            return previous.getId();
        }
        var customer = billing.gatewayCustomer(companyId, provider.value()).orElseGet(() -> {
            var profile = billing.companyProfile(companyId).orElseThrow(this::conflict);
            String external = gateway.createCustomer(new PaymentGatewayCustomerRequest(companyId,
                    profile.corporateName(), profile.document(), profile.email(), profile.phone())).externalCustomerId();
            billing.saveGatewayCustomer(companyId, provider.value(), external);
            return billing.gatewayCustomer(companyId, provider.value()).orElse(external);
        });
        var due = today.plusDays(SubscriptionBillingCycleService.MIN_DAYS_TO_PAY);
        var result = gateway.createCharge(new PaymentGatewayChargeRequest(subscriptionId, customer, amount, due, method, key));
        var status = switch (result.status()) {
            case CONFIRMED -> PlatformChargeStatus.CONFIRMED;
            case PENDING -> PlatformChargeStatus.PENDING;
            default -> throw conflict();
        };
        var charge = charges.save(PlatformCharge.create(companyId, subscriptionId, provider, key, customer,
                result.externalChargeId(), method, amount, due, status));
        if (result.paymentUrl() != null) billing.savePaymentLink(charge.getId(), result.paymentUrl());
        audits.recordSystemAction(companyId, AuditModule.PLATFORM, AuditAction.CREATE, "PlatformCharge", charge.getId(),
                null, Map.of("amount", amount.toPlainString(), "dueDate", due.toString()),
                Map.of("origin", "subscription-upgrade", "requestId", requestId.toString()));
        return charge.getId();
    }

    public void cancelRenewal(UUID companyId, UUID subscriptionId, UUID chargeId, LocalDate periodEndExclusive) {
        cancelRenewal(companyId, subscriptionId, chargeId, periodEndExclusive, "subscription-cancellation");
    }

    /** Cancela no gateway a renovação, mensal ou anual, já emitida para o ciclo que começa em periodEndExclusive. */
    public void cancelRenewal(UUID companyId, UUID subscriptionId, UUID chargeId, LocalDate periodEndExclusive, String origin) {
        var charge = charges.findByIdForUpdate(chargeId).orElseThrow(this::conflict);
        var gateway = gateway();
        var month = YearMonth.from(periodEndExclusive);
        var expected = charge.getIdempotencyKey();
        if (!SubscriptionCycleKey.monthly(subscriptionId, month).equals(expected)
                && !SubscriptionCycleKey.annual(subscriptionId, month).equals(expected)) throw conflict();
        if (!companyId.equals(charge.getCompanyId()) || !subscriptionId.equals(charge.getSubscriptionId()) || !gateway.providerCode().equals(charge.getProvider())
                || charge.getStatus() != PlatformChargeStatus.PENDING || charge.getDueDate().isBefore(periodEndExclusive)
                || !periodEndExclusive.isAfter(LocalDate.now(clock))) throw conflict();
        if (!charge.applyGatewayStatus(PlatformChargeStatus.CANCELLED, clock.instant())) throw conflict();
        if (!gateway.cancelPendingRenewal(charge.getExternalChargeId(), expected)) throw conflict();
        charges.save(charge);
        audits.recordSystemAction(companyId, AuditModule.PLATFORM, AuditAction.CANCEL, "PlatformCharge", chargeId,
                Map.of("status", "PENDING"), Map.of("status", "CANCELLED"),
                Map.of("origin", origin, "subscriptionId", subscriptionId.toString()));
    }

    /** Cancela no gateway todas as faturas não pagas da empresa. Elas continuam no histórico como canceladas. */
    public int cancelOpenCharges(UUID companyId, String origin) {
        var open = charges.findOutstandingByCompanyIdForDunning(companyId);
        for (var charge : open) {
            var gateway = gateway();
            var before = charge.getStatus();
            if (!gateway.providerCode().equals(charge.getProvider())
                    || !charge.applyGatewayStatus(PlatformChargeStatus.CANCELLED, clock.instant())
                    || !gateway.cancelUnpaidCharge(charge.getExternalChargeId(), charge.getIdempotencyKey())) {
                throw new ApiException(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION,
                        "Não foi possível cancelar no provedor a fatura com vencimento em "
                                + charge.getDueDate().format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy"))
                                + ". Confira a situação dela em Cobranças e tente de novo.",
                        java.util.List.of(), "OPEN_CHARGE_NOT_CANCELLED");
            }
            charges.save(charge);
            audits.recordSystemAction(companyId, AuditModule.PLATFORM, AuditAction.CANCEL, "PlatformCharge", charge.getId(),
                    Map.of("status", before.name()), Map.of("status", "CANCELLED"),
                    Map.of("origin", origin, "subscriptionId", charge.getSubscriptionId().toString()));
        }
        return open.size();
    }

    private PaymentGateway gateway() {
        var gateway = gateways.getIfAvailable();
        if (gateway == null) throw conflict();
        return gateway;
    }

    private ApiException conflict() {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION,
                "Não foi possível confirmar a cobrança com o provedor. Atualize a assinatura antes de tentar novamente.");
    }
}
