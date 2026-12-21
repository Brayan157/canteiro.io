package com.renovar.canteiro.io.platform.subscription.application;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.platform.catalog.application.PublicCatalogQueryService;
import com.renovar.canteiro.io.platform.subscription.application.SubscriptionCoverage.Period;
import com.renovar.canteiro.io.platform.subscription.domain.CompanySubscriptionAccessRepository;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionAccessLevel;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionBillingRepository;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionBillingRepository.BillingPeriod;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionBillingRepository.SubscriptionOverview;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import com.renovar.canteiro.io.tenancy.application.TenantContextHolder;
import com.renovar.canteiro.io.tenancy.domain.TenantContext;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Autosserviço do titular: upgrade mensal imediato, troca de periodicidade agendada e cancelamento agendado.
 * A troca para o anual começa no fim do período já pago, pelo valor anual cheio e sem crédito. A volta ao mensal
 * só começa depois do último dia do anual. O cancelamento no anual vale no fim do anual, sem reembolso.
 */
@Service
@RequiredArgsConstructor
public class SubscriptionRequestService {
    @org.springframework.beans.factory.annotation.Value("${commercial.signup.enabled:true}")
    private boolean commercialEnabled = true;

    public enum Type { CHANGE_PLAN, CHANGE_PERIOD, CANCEL }

    @Schema(name = "SubscriptionServiceCreateRequest")
    public record CreateRequest(@NotNull UUID subscriptionId, @NotNull Type type, UUID quoteId,
                                LocalDate periodEndExclusive, @NotNull @AssertTrue Boolean confirmed) {}

    /**
     * requestType CHANGE_PLAN aplica o upgrade no ciclo atual hoje, com proporcional; CHANGE_PERIOD agenda a periodicidade
     * para startsOn, o fim exclusivo do período atual, sem proporcional.
     */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    @Schema(name = "SubscriptionServiceOfferResponse")
    public record OfferResponse(UUID planId, UUID bundleId, String name, String monthlyAmount, List<String> plans,
                                String proratedAmount, UUID quoteId, Type requestType, BillingPeriod billingPeriod,
                                String annualAmount, LocalDate startsOn) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    @Schema(name = "SubscriptionServiceHistoryResponse")
    public record HistoryResponse(boolean canManage, boolean canCancel, LocalDate periodStart, LocalDate periodEndExclusive,
                                  LocalDate cancelOn, List<OfferResponse> offers, List<SubscriptionRequestResponse> requests,
                                  BillingPeriod billingPeriod, BillingPeriod scheduledBillingPeriod,
                                  LocalDate scheduledChangeOn) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record SubscriptionRequestResponse(UUID id, UUID subscriptionId, Type type, Instant requestedAt,
                                              LocalDate effectiveOn, String planName, List<String> plans,
                                              String monthlyAmount, String proratedAmount, UUID chargeId,
                                              BillingPeriod billingPeriod, String annualAmount) {}

    private record Offer(OfferResponse view, List<UUID> ids, List<UUID> features) {}

    private static final String ENTITY = "SubscriptionServiceRequest";
    private final TenantContextHolder tenants;
    private final AccessAuthorizationService authorization;
    private final CompanySubscriptionAccessService access;
    private final CompanySubscriptionAccessRepository locks;
    private final SubscriptionBillingRepository billing;
    private final SubscriptionCoverage coverage;
    private final SubscriptionUpgradeChargeService charges;
    private final PublicCatalogQueryService catalog;
    private final AuditEventRecorder audits;
    private final JdbcTemplate jdbc;
    private final Clock clock;

    @Transactional(readOnly = true)
    public HistoryResponse history() {
        var tenant = tenant();
        var current = billing.currentSubscription(tenant.companyId());
        if (!isOwner(tenant) || current.isEmpty()) {
            return new HistoryResponse(false, false, null, null, null, List.of(), List.of(), null, null, null);
        }
        var subscription = current.get();
        var history = history(subscription);
        // Em cortesia não há o que trocar nem cancelar: só a plataforma muda a situação.
        if (subscription.courtesy()) {
            return new HistoryResponse(false, false, null, null, null, List.of(), history, subscription.billingPeriod(), null, null);
        }
        var cancellation = history.stream().filter(r -> r.type() == Type.CANCEL).findFirst().orElse(null);
        LocalDate today = LocalDate.now(clock);
        var scheduled = scheduledChange(history, today);
        var period = coverage.resolve(subscription, today);
        boolean cancel = period != null && cancellation == null
                && access.resolveAccessLevel(tenant.companyId()) == SubscriptionAccessLevel.FULL;
        var offers = cancel && scheduled == null ? offers(subscription, period, today, false).stream().map(Offer::view).toList()
                : List.<OfferResponse>of();
        return new HistoryResponse(!offers.isEmpty(), cancel, period == null ? null : period.start(),
                period == null ? null : period.end(), cancellation == null ? null : cancellation.effectiveOn(),
                offers, history, subscription.billingPeriod(), scheduled == null ? null : scheduled.billingPeriod(),
                scheduled == null ? null : scheduled.effectiveOn());
    }

    @Transactional
    public SubscriptionRequestResponse create(CreateRequest body) {
        var tenant = tenant();
        UUID company = tenant.companyId();
        locks.lockCompanyId(company);
        if (!isOwner(tenant) || access.resolveAccessLevel(company) != SubscriptionAccessLevel.FULL) {
            throw new AccessDeniedException("Apenas o proprietário com acesso integral pode administrar a assinatura.");
        }
        var sub = billing.currentSubscription(company).filter(s -> s.id().equals(body.subscriptionId())).orElseThrow(
                () -> new ApiException(HttpStatus.NOT_FOUND, ErrorCode.RESOURCE_NOT_FOUND, "Assinatura não encontrada."));
        if (sub.courtesy()) throw conflict("Esta empresa está em cortesia. Fale com o Canteiro para mudar de plano.");
        boolean cancel = body.type() == Type.CANCEL;
        if (!cancel && !commercialEnabled) {
            throw new ApiException(HttpStatus.FORBIDDEN, ErrorCode.BUSINESS_RULE_VIOLATION, "Contratação comercial fechada.");
        }
        if (!Boolean.TRUE.equals(body.confirmed()) || cancel == (body.quoteId() != null)
                || cancel != (body.periodEndExclusive() != null)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED, "Confira a oferta e a confirmação.");
        }
        var previous = history(sub);
        if (previous.stream().anyMatch(r -> r.type() == Type.CANCEL)) throw conflict("O cancelamento já foi agendado.");
        LocalDate today = LocalDate.now(clock);
        if (!cancel && scheduledChange(previous, today) != null) {
            throw conflict("Já existe uma troca de periodicidade agendada para o fim do período.");
        }
        Period period = coverage.resolve(sub, today);
        if (period == null) throw conflict("Não há um período de teste ou pagamento confirmado para esta operação.");
        UUID id;
        UUID charge = null;
        LocalDate effective;
        Offer target;
        if (!cancel) {
            target = offers(sub, period, today, true).stream()
                    .filter(o -> o.view().quoteId().equals(body.quoteId()) && o.view().requestType() == body.type())
                    .findFirst().orElseThrow(() -> conflict("A oferta mudou. Consulte os planos novamente."));
            id = body.quoteId();
            if (body.type() == Type.CHANGE_PLAN) {
                effective = today;
                var amount = new BigDecimal(target.view().proratedAmount());
                if (amount.signum() > 0) charge = charges.charge(company, sub.id(), id, amount, today);
            } else {
                // A renovação já emitida no período atual é substituída pelo ciclo da nova periodicidade.
                if (period.renewal() != null) {
                    charges.cancelRenewal(company, sub.id(), period.renewal(), period.end(), "subscription-period-change");
                }
                effective = period.end();
            }
        } else {
            if (!period.end().equals(body.periodEndExclusive())) throw conflict("O período da assinatura mudou.");
            if (period.renewal() != null) charges.cancelRenewal(company, sub.id(), period.renewal(), period.end());
            id = UUID.randomUUID();
            effective = period.end();
            target = new Offer(new OfferResponse(null, null, null, null, List.of(), "0.00", null, Type.CANCEL,
                    BillingPeriod.MONTHLY, null, effective), List.of(), List.of());
        }
        var offer = target.view();
        jdbc.update("""
                insert into subscription_service_request(id,subscription_id,company_id,requested_by,requested_at,
                    request_type,period_start,period_end_exclusive,effective_on,plan_id,bundle_id,offer_name,plan_names,
                    plan_ids,feature_ids,previous_amount,monthly_amount,prorated_amount,charge_id,billing_period,annual_amount)
                values(?,?,?,?,?,?,?,?,?,?,?,?,?::text[],?::uuid[],?::uuid[],?,?,?,?,?,?)
                """, id, sub.id(), company, tenant.userId(), clock.instant().atOffset(ZoneOffset.UTC), body.type().name(),
                period.start(), period.end(), effective, offer.planId(), offer.bundleId(), offer.name(),
                offer.plans().toArray(String[]::new), target.ids().toArray(UUID[]::new), target.features().toArray(UUID[]::new),
                sub.quotedAmount(), offer.monthlyAmount() == null ? null : new BigDecimal(offer.monthlyAmount()),
                new BigDecimal(offer.proratedAmount()), charge, offer.billingPeriod().name(),
                offer.annualAmount() == null ? null : new BigDecimal(offer.annualAmount()));
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("type", body.type().name());
        after.put("effectiveOn", effective.toString());
        after.put("proratedAmount", offer.proratedAmount());
        after.put("monthlyAmount", cancel ? money(sub.quotedAmount()) : offer.monthlyAmount());
        after.put("billingPeriod", offer.billingPeriod().name());
        if (offer.annualAmount() != null) after.put("annualAmount", offer.annualAmount());
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("monthlyAmount", money(sub.quotedAmount()));
        before.put("billingPeriod", sub.billingPeriod().name());
        if (sub.annualAmount() != null) before.put("annualAmount", money(sub.annualAmount()));
        audits.recordDirectAction(AuditModule.COMPANY, AuditAction.CREATE, ENTITY, id, before, after,
                Map.of("subscriptionId", sub.id().toString()));
        return history(sub).stream().filter(r -> r.id().equals(id)).findFirst().orElseThrow();
    }

    private static SubscriptionRequestResponse scheduledChange(List<SubscriptionRequestResponse> history, LocalDate today) {
        return history.stream().filter(r -> r.type() == Type.CHANGE_PERIOD).findFirst()
                .filter(r -> r.effectiveOn().isAfter(today)).orElse(null);
    }

    private record Terms(List<UUID> plans, List<UUID> features, UUID plan, UUID bundle, String name,
                         List<String> names, BigDecimal monthly) {}

    private List<Offer> offers(SubscriptionOverview sub, Period period, LocalDate today, boolean confirming) {
        var current = jdbc.query("""
                select plan_ids,feature_ids,plan_id,bundle_id,offer_name,plan_names,monthly_amount
                from subscription_service_request where company_id=? and subscription_id=?
                and request_type in ('CHANGE_PLAN','CHANGE_PERIOD') and effective_on<=? order by seq desc limit 1
                """, (rs,n) -> new Terms(List.of((UUID[])rs.getArray(1).getArray()),
                List.of((UUID[])rs.getArray(2).getArray()), rs.getObject(3, UUID.class), rs.getObject(4, UUID.class),
                rs.getString(5), List.of((String[]) rs.getArray(6).getArray()), rs.getBigDecimal(7)),
                sub.companyId(), sub.id(), today).stream().findFirst()
                .orElseGet(() -> new Terms(jdbc.queryForList("""
                        select i.plan_id from subscription_item i join subscription s on s.id=i.subscription_id
                        where s.id=? and s.company_id=?
                        """, UUID.class, sub.id(), sub.companyId()), List.of(), null, null, null, List.of(), null));
        if (current.plans().isEmpty()) return List.of();
        var memberships = new java.util.HashMap<UUID, Set<UUID>>();
        jdbc.query("""
                select a.plan_id, a.plan_feature_id from plan_feature_assignment a
                join plan_feature f on a.plan_feature_id=f.id where a.active and f.active
                """, (org.springframework.jdbc.core.RowCallbackHandler) rs -> memberships
                .computeIfAbsent(rs.getObject(1,UUID.class), k -> new HashSet<>()).add(rs.getObject(2,UUID.class)));
        Set<UUID> required = new HashSet<>(current.features());
        current.plans().forEach(plan -> required.addAll(memberships.getOrDefault(plan,Set.of())));
        // Compare against contracted seats, including grandfathered limits. NULL means unlimited.
        var capacity = new java.util.HashMap<UUID, Integer>();
        jdbc.query("select id, user_limit from plan order by id" + (confirming ? " for share" : ""), (org.springframework.jdbc.core.RowCallbackHandler)
                rs -> capacity.put(rs.getObject(1, UUID.class), rs.getObject(2, Integer.class)));
        Integer contracted = jdbc.queryForObject(
                "select user_limit from company_licenses where company_id=? and subscription_id=?",
                Integer.class, sub.companyId(), sub.id());
        java.util.function.Predicate<Candidate> allowed = candidate ->
                candidate.ids().stream().anyMatch(id -> capacity.get(id) == null
                        || (contracted != null && capacity.get(id) >= contracted));
        var prices = catalog.currentCatalog();
        List<Candidate> candidates = new ArrayList<>();
        prices.plans().forEach(plan -> candidates.add(new Candidate(plan.id(),null,plan.name(),plan.amount(),
                plan.annualAmount(),List.of(plan.name()),List.of(plan.id()))));
        prices.bundles().forEach(bundle -> candidates.add(new Candidate(null,bundle.id(),bundle.name(),bundle.amount(),
                bundle.annualAmount(),bundle.plans().stream().map(p -> p.name()).toList(),
                bundle.plans().stream().map(p -> p.id()).toList())));
        List<Offer> result = new ArrayList<>();
        if (period.annual() || sub.billingPeriod() == BillingPeriod.ANNUAL) {
            if (period.annual() && period.acceptsUpgrade() && sub.annualAmount() != null) {
                for (var target : candidates) {
                    if (sameComposition(target, current) || !allowed.test(target) || target.annual() == null
                            || target.price().compareTo(sub.quotedAmount()) <= 0) continue;
                    var difference = target.annual().subtract(sub.annualAmount());
                    var targetFeatures = featuresOf(target.ids(), memberships);
                    if (difference.signum() <= 0 || !targetFeatures.containsAll(required)) continue;
                    result.add(offer(capacity, sub, period, today, Type.CHANGE_PLAN, BillingPeriod.ANNUAL,
                            target.plan(), target.bundle(), target.name(), target.plans(), target.price(), target.annual(),
                            period.proportional(difference, today), today, target.ids(), targetFeatures));
                }
            }
            var same = candidates.stream().filter(c -> sameComposition(c, current)).findFirst();
            var monthly = same.map(Candidate::price).orElse(current.monthly());
            if (monthly == null || monthly.signum() <= 0) return result;
            var plan = same.map(Candidate::plan).orElse(current.plan());
            var bundle = same.map(Candidate::bundle).orElse(current.bundle());
            if ((plan == null) == (bundle == null)) return result;
            var name = same.map(Candidate::name).orElse(current.name());
            var names = same.map(Candidate::plans).orElse(current.names());
            var features = current.features().isEmpty() ? featuresOf(current.plans(), memberships) : current.features();
            result.add(offer(capacity, sub, period, today, Type.CHANGE_PERIOD, BillingPeriod.MONTHLY, plan, bundle, name, names,
                    monthly, null, BigDecimal.ZERO.setScale(2), period.end(), current.plans(), features));
            return result;
        }
        for (var target : candidates) {
            boolean same = sameComposition(target, current);
            if (!same && !allowed.test(target)) continue;
            BigDecimal difference = target.price().subtract(sub.quotedAmount());
            var features = featuresOf(target.ids(), memberships);
            if (!features.containsAll(required)) continue;
            if (!same && difference.signum() > 0 && period.acceptsUpgrade()) {
                result.add(offer(capacity, sub, period, today, Type.CHANGE_PLAN, BillingPeriod.MONTHLY, target.plan(), target.bundle(),
                        target.name(), target.plans(), target.price(), null, period.proportional(difference, today), today,
                        target.ids(), features));
            }
            if (target.annual() != null && (same || difference.signum() > 0)) {
                result.add(offer(capacity, sub, period, today, Type.CHANGE_PERIOD, BillingPeriod.ANNUAL, target.plan(), target.bundle(),
                        target.name(), target.plans(), target.price(), target.annual(), BigDecimal.ZERO.setScale(2),
                        period.end(), target.ids(), features));
            }
        }
        return result;
    }

    private static boolean sameComposition(Candidate candidate, Terms current) {
        return Set.copyOf(candidate.ids()).equals(Set.copyOf(current.plans()));
    }

    private static List<UUID> featuresOf(List<UUID> plans, Map<UUID, Set<UUID>> memberships) {
        return plans.stream().flatMap(id -> memberships.getOrDefault(id, Set.of()).stream()).distinct().sorted().toList();
    }

    private Offer offer(Map<UUID, Integer> capacity, SubscriptionOverview sub, Period period, LocalDate today, Type type, BillingPeriod billingPeriod,
                        UUID plan, UUID bundle, String name, List<String> plans, BigDecimal monthly, BigDecimal annual,
                        BigDecimal prorated, LocalDate startsOn, List<UUID> ids, List<UUID> features) {
        var fingerprint = List.of(sub.id(), sub.companyId(), sub.quotedAmount(), sub.billingPeriod(), today, period, type,
                billingPeriod, String.valueOf(plan), String.valueOf(bundle), monthly, String.valueOf(annual), ids, features,
                prorated, startsOn, ids.stream().map(capacity::get).toList());
        UUID quote = UUID.nameUUIDFromBytes(fingerprint.toString().getBytes(StandardCharsets.UTF_8));
        return new Offer(new OfferResponse(plan, bundle, name, money(monthly), plans, money(prorated), quote, type,
                billingPeriod, money(annual), startsOn), ids, features);
    }

    private record Candidate(UUID plan, UUID bundle, String name, BigDecimal price, BigDecimal annual, List<String> plans,
                             List<UUID> ids) {}

    private List<SubscriptionRequestResponse> history(SubscriptionOverview sub) {
        return jdbc.query("""
                select * from subscription_service_request where company_id=? and subscription_id=? order by seq desc
                """, (rs, row) -> new SubscriptionRequestResponse(rs.getObject("id", UUID.class), sub.id(),
                Type.valueOf(rs.getString("request_type")), rs.getObject("requested_at", OffsetDateTime.class).toInstant(),
                rs.getDate("effective_on").toLocalDate(), rs.getString("offer_name"),
                List.of((String[]) rs.getArray("plan_names").getArray()), money(rs.getBigDecimal("monthly_amount")),
                money(rs.getBigDecimal("prorated_amount")), rs.getObject("charge_id", UUID.class),
                BillingPeriod.valueOf(rs.getString("billing_period")), money(rs.getBigDecimal("annual_amount"))),
                sub.companyId(), sub.id());
    }

    private TenantContext tenant() {
        var tenant = tenants.requireCurrentTenant();
        authorization.requirePermission(AccessModule.COMPANY, AccessAction.READ);
        return tenant;
    }

    private boolean isOwner(TenantContext tenant) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists(select from company_user cu
                join app_user u on u.id=cu.user_id and u.status='ACTIVE'
                join user_role ur on ur.company_id=cu.company_id and ur.user_id=cu.user_id and ur.active
                join access_role r on r.id=ur.role_id and r.company_id=ur.company_id and r.active and r.system_protected
                where cu.company_id=? and cu.user_id=? and cu.company_owner)
                """, Boolean.class, tenant.companyId(), tenant.userId()));
    }

    private static String money(BigDecimal value) {
        return value == null ? null : value.setScale(2).toPlainString();
    }

    private static ApiException conflict(String message) {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION, message);
    }
}
