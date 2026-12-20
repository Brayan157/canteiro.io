package com.renovar.canteiro.io.platform.company.application;

import com.renovar.canteiro.io.identity.domain.PlatformUserRole;
import com.renovar.canteiro.io.platform.catalog.domain.CatalogPricingSource;
import org.springframework.jdbc.core.JdbcTemplate;
import com.renovar.canteiro.io.platform.company.api.response.PlatformCompanyDetailsResponse;
import com.renovar.canteiro.io.platform.company.api.response.PlatformCompanySummaryResponse;
import com.renovar.canteiro.io.platform.company.domain.Company;
import com.renovar.canteiro.io.platform.company.domain.CompanyRepository;
import com.renovar.canteiro.io.platform.subscription.api.PlatformSubscriptionCourtesyController.CourtesyResponse;
import com.renovar.canteiro.io.platform.subscription.application.CompanySubscriptionAccessService;
import com.renovar.canteiro.io.platform.subscription.application.SubscriptionCourtesyService;
import com.renovar.canteiro.io.platform.subscription.domain.Subscription;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionItemRepository;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionRepository;
import com.renovar.canteiro.io.platform.support.application.PlatformOperatorContextHolder;
import com.renovar.canteiro.io.platform.support.domain.PlatformOperatorContext;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Comparator;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class PlatformCompanyQueryService {

    private final PlatformOperatorContextHolder platformOperatorContextHolder;
    private final CompanyRepository companyRepository;
    private final JdbcTemplate jdbc;
    private final SubscriptionRepository subscriptionRepository;
    private final SubscriptionItemRepository subscriptionItemRepository;
    private final CompanySubscriptionAccessService companySubscriptionAccessService;
    private final java.time.Clock clock;
    private final com.renovar.canteiro.io.platform.subscription.domain.SubscriptionBillingRepository billing;
    private final SubscriptionCourtesyService courtesies;

    @Transactional(readOnly = true)
    public Page<PlatformCompanySummaryResponse> findCompanies(Pageable pageable) {
        requireOwner();
        return companyRepository.findAll(pageable).map(this::toSummary);
    }

    @Transactional(readOnly = true)
    public PlatformCompanyDetailsResponse findCompany(UUID companyId) {
        requireOwner();
        Company company = companyRepository.findById(companyId).orElseThrow(
                () -> new ApiException(HttpStatus.NOT_FOUND, ErrorCode.RESOURCE_NOT_FOUND, "Empresa não encontrada.")
        );
        var granted = courtesies.bySubscription(companyId);
        return new PlatformCompanyDetailsResponse(
                company.getId(), company.getCorporateName(), company.getTradeName(), company.getDocument(),
                company.getEmail(), company.getPhone(), company.getAddress(), company.getLogo(), company.isActive(),
                company.getCreatedAt(),
                company.getUpdatedAt(),
                companySubscriptionAccessService.resolveAccessLevel(companyId),
                subscriptionRepository.findByCompanyId(companyId).stream()
                        .sorted(Comparator.comparing(
                                Subscription::getCreatedAt,
                                Comparator.nullsLast(Comparator.reverseOrder())
                        ))
                        .map(subscription -> toSubscriptionResponse(subscription, CourtesyResponse.from(granted.get(subscription.getId()))))
                        .toList()
        );
    }

    private PlatformCompanyDetailsResponse.SubscriptionResponse toSubscriptionResponse(Subscription subscription, CourtesyResponse courtesy) {
        var latest = jdbc.query("""
                select u.monthly_amount, u.bundle_id, u.effective_on, p.id, p.code, item.name, u.billing_period, u.annual_amount
                from (select monthly_amount,bundle_id,effective_on,plan_ids,plan_names,billing_period,annual_amount
                      from subscription_service_request
                      where company_id=? and subscription_id=? and request_type in ('CHANGE_PLAN','CHANGE_PERIOD')
                        and effective_on<=?
                      order by seq desc limit 1) u
                cross join lateral unnest(u.plan_ids, u.plan_names) with ordinality item(id,name,position)
                join plan p on p.id=item.id
                order by item.position
                """, (rs, n) -> new CurrentPlan(rs.getBigDecimal(1), rs.getObject(2, UUID.class),
                rs.getDate(3).toLocalDate(), new PlatformCompanyDetailsResponse.SubscriptionItemResponse(
                        rs.getObject(4, UUID.class), rs.getString(5), rs.getString(6)), rs.getString(7),
                money(rs.getBigDecimal(8))),
                subscription.getCompanyId(), subscription.getId(), java.time.LocalDate.now(clock));
        if (!latest.isEmpty()) {
            var current = latest.getFirst();
            var source = current.bundle() == null ? CatalogPricingSource.INDIVIDUAL_PLANS : CatalogPricingSource.PLAN_BUNDLE;
            // O valor em vigor considera também um reajuste agendado pela plataforma que já começou a valer.
            var terms = billing.termsOn(subscription.getCompanyId(), subscription.getId(), java.time.LocalDate.now(clock));
            return new PlatformCompanyDetailsResponse.SubscriptionResponse(subscription.getId(), subscription.getStatus(),
                    terms.monthlyAmount(), source, current.bundle(), current.effectiveOn(), subscription.getTrialStartedOn(),
                    subscription.getTrialEndsOn(), subscription.getCreatedAt(), latest.stream().map(CurrentPlan::item).toList(),
                    changes(subscription), current.billingPeriod(), money(terms.annualAmount()),
                    subscription.isFromCourtesy(), courtesy);
        }
        var terms = billing.termsOn(subscription.getCompanyId(), subscription.getId(), java.time.LocalDate.now(clock));
        return new PlatformCompanyDetailsResponse.SubscriptionResponse(
                subscription.getId(), subscription.getStatus(), terms.monthlyAmount(),
                subscription.getPricingSource(), subscription.getPlanBundleId(), subscription.getPricingEffectiveDate(),
                subscription.getTrialStartedOn(), subscription.getTrialEndsOn(), subscription.getCreatedAt(),
                subscriptionItemRepository.findBySubscriptionId(subscription.getId()).stream()
                        .map(item -> new PlatformCompanyDetailsResponse.SubscriptionItemResponse(
                                item.getPlanId(), item.getPlanCode(), item.getPlanName()
                        ))
                        .toList(),
                changes(subscription), terms.billingPeriod().name(), money(terms.annualAmount()), subscription.isFromCourtesy(), courtesy
        );
    }

    private java.util.List<PlatformCompanyDetailsResponse.SubscriptionChangeResponse> changes(Subscription subscription) {
        return jdbc.query("""
                select id, request_type, requested_at, effective_on, offer_name, plan_names, monthly_amount, prorated_amount,
                    billing_period, annual_amount
                from subscription_service_request
                where company_id=? and subscription_id=?
                order by seq desc
                """, (rs, n) -> new PlatformCompanyDetailsResponse.SubscriptionChangeResponse(
                        rs.getObject("id", UUID.class), rs.getString("request_type"), rs.getTimestamp("requested_at").toInstant(),
                        rs.getDate("effective_on").toLocalDate(), rs.getString("offer_name"),
                        rs.getArray("plan_names") == null ? java.util.List.of() : java.util.List.of((String[]) rs.getArray("plan_names").getArray()),
                        money(rs.getBigDecimal("monthly_amount")), money(rs.getBigDecimal("prorated_amount")),
                        rs.getString("billing_period"), money(rs.getBigDecimal("annual_amount"))),
                subscription.getCompanyId(), subscription.getId());
    }

    private static String money(java.math.BigDecimal value) {
        return value == null ? null : value.setScale(2, java.math.RoundingMode.UNNECESSARY).toPlainString();
    }

    private record CurrentPlan(java.math.BigDecimal amount, UUID bundle, java.time.LocalDate effectiveOn,
                               PlatformCompanyDetailsResponse.SubscriptionItemResponse item, String billingPeriod,
                               String annualAmount) {}

    private PlatformCompanySummaryResponse toSummary(Company company) {
        Subscription subscription = subscriptionRepository.findByCompanyId(company.getId()).stream()
                .max(Comparator.comparing(Subscription::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder())))
                .orElse(null);
        return new PlatformCompanySummaryResponse(
                company.getId(), company.getCorporateName(), company.getTradeName(), company.getDocument(),
                company.getEmail(), company.isActive(), subscription == null ? null : subscription.getId(),
                subscription == null ? null : subscription.getStatus(),
                companySubscriptionAccessService.resolveAccessLevel(company.getId()),
                subscription == null ? null : subscription.getTrialEndsOn(),
                subscription != null && courtesies.bySubscription(company.getId()).containsKey(subscription.getId())
        );
    }

    private void requireOwner() {
        PlatformOperatorContext operator = platformOperatorContextHolder.currentOperator()
                .orElseThrow(() -> new AccessDeniedException("É preciso ser dono da plataforma."));
        if (operator.globalRole() != PlatformUserRole.PLATFORM_OWNER) {
            throw new AccessDeniedException("É preciso ser dono da plataforma.");
        }
    }
}
