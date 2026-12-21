package com.renovar.canteiro.io.platform.subscription.application;

import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.identity.domain.PlatformUserRole;
import com.renovar.canteiro.io.platform.catalog.api.response.PublicCatalogResponse.PublicBundlePlanResponse;
import com.renovar.canteiro.io.platform.catalog.application.PublicCatalogQueryService;
import com.renovar.canteiro.io.platform.catalog.domain.CatalogPriceQuote;
import com.renovar.canteiro.io.platform.catalog.domain.CatalogPricingSource;
import com.renovar.canteiro.io.platform.subscription.domain.CompanySubscriptionAccessRepository;
import com.renovar.canteiro.io.platform.subscription.domain.Subscription;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionBillingRepository;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionBillingRepository.BillingPeriod;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionBillingRepository.SubscriptionOverview;
import com.renovar.canteiro.io.platform.support.application.PlatformOperatorContextHolder;
import com.renovar.canteiro.io.platform.support.domain.PlatformOperatorContext;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import com.renovar.canteiro.io.shared.api.error.FieldViolation;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Cortesia sem prazo, dada pelo dono da plataforma. Enquanto ela vale, a empresa usa tudo e nada é cobrado.
 * A passagem para pagante é sempre manual: o dono escolhe plano, periodicidade, valor combinado e a primeira
 * cobrança. Ela cria uma assinatura nova, e a da cortesia fica só como histórico.
 */
@Service
@RequiredArgsConstructor
public class SubscriptionCourtesyService {
    /** Antecedência mínima da primeira cobrança: a fatura precisa sair a tempo de vencer na data combinada. */
    public static final int MIN_DAYS_TO_FIRST_CHARGE = 5;
    static final int MAX_DAYS_TO_FIRST_CHARGE = 365;
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("999999.99");
    private static final String ENTITY = "SubscriptionCourtesy";

    private final NamedParameterJdbcTemplate jdbc;
    private final SubscriptionBillingRepository billing;
    private final CompanySubscriptionAccessRepository locks;
    private final SubscriptionUpgradeChargeService charges;
    private final SubscriptionSnapshotService subscriptions;
    private final SubscriptionDunningCompanyService dunning;
    private final PublicCatalogQueryService catalog;
    private final PlatformOperatorContextHolder operators;
    private final AuditEventRecorder audits;
    private final Clock clock;

    public record Courtesy(UUID id, UUID subscriptionId, UUID companyId, String reason, Instant grantedAt, Instant endedAt,
                           UUID convertedSubscriptionId, String offerName, BillingPeriod billingPeriod,
                           BigDecimal monthlyAmount, BigDecimal annualAmount, LocalDate firstChargeOn, Instant noticeSentAt) {
        public BigDecimal agreedAmount() {
            return billingPeriod == BillingPeriod.ANNUAL ? annualAmount : monthlyAmount;
        }
    }

    /** Exatamente um entre planId e bundleId. amount é o valor combinado do ciclo: por mês ou por ano. */
    public record ConvertCommand(UUID planId, UUID bundleId, BillingPeriod billingPeriod, BigDecimal amount,
                                 LocalDate firstChargeOn) { }

    @Transactional
    public Courtesy grant(UUID companyId, String reason) {
        PlatformOperatorContext operator = requireOwner();
        String text = reason == null ? "" : reason.trim();
        if (text.isEmpty()) throw invalid("reason", "Informe o motivo da cortesia.");
        if (text.length() > 500) throw invalid("reason", "Use no máximo 500 caracteres.");
        SubscriptionOverview subscription = lockCurrent(companyId);
        if (subscription.courtesy()) throw conflict("COURTESY_ALREADY_ACTIVE", "Esta empresa já está em cortesia.");
        if (billing.lockAndCheckCancellation(companyId, subscription.id()))
            throw conflict("COURTESY_CANCELLATION_REQUESTED", "O assinante já pediu o cancelamento desta assinatura.");
        int cancelled = charges.cancelOpenCharges(companyId, "subscription-courtesy");
        UUID id = UUID.randomUUID();
        jdbc.update("""
                insert into subscription_courtesy(id, subscription_id, company_id, reason, granted_by, granted_at)
                values (:id, :subscription, :company, :reason, :by, :at)
                """, new MapSqlParameterSource("id", id).addValue("subscription", subscription.id()).addValue("company", companyId)
                .addValue("reason", text).addValue("by", operator.userId()).addValue("at", now()));
        audits.recordPlatformAction(companyId, AuditModule.PLATFORM, AuditAction.CREATE, ENTITY, id, null,
                Map.of("subscriptionId", subscription.id().toString(), "reason", text, "cancelledCharges", cancelled),
                Map.of("operation", "grant-courtesy"));
        // Uma empresa que estava restrita por fatura vencida volta ao acesso completo na hora.
        dunning.reevaluateCompany(companyId);
        return ofSubscription(subscription.id());
    }

    @Transactional
    public Courtesy convert(UUID companyId, ConvertCommand command) {
        if (!commercialEnabled) {
            throw new com.renovar.canteiro.io.shared.api.error.ApiException(
                    HttpStatus.FORBIDDEN, com.renovar.canteiro.io.shared.api.error.ErrorCode.BUSINESS_RULE_VIOLATION,
                    "Cadastro comercial fechado.");
        }
        PlatformOperatorContext operator = requireOwner();
        if (command == null || (command.planId() == null) == (command.bundleId() == null))
            throw invalid("planId", "Escolha um plano.");
        if (command.billingPeriod() == null) throw invalid("billingPeriod", "Escolha mensal ou anual.");
        BigDecimal amount = amount(command.amount());
        LocalDate today = LocalDate.now(clock.withZone(SubscriptionPriceAdjustmentService.ZONE));
        LocalDate first = command.firstChargeOn();
        if (first == null) throw invalid("firstChargeOn", "Informe a data da primeira cobrança.");
        if (first.isBefore(today.plusDays(MIN_DAYS_TO_FIRST_CHARGE)))
            throw invalid("firstChargeOn", "A primeira cobrança precisa ser daqui a pelo menos " + MIN_DAYS_TO_FIRST_CHARGE + " dias.");
        if (first.isAfter(today.plusDays(MAX_DAYS_TO_FIRST_CHARGE)))
            throw invalid("firstChargeOn", "A primeira cobrança pode ser daqui a no máximo um ano.");
        SubscriptionOverview current = lockCurrent(companyId);
        if (!current.courtesy()) throw conflict("COURTESY_NOT_ACTIVE", "Esta empresa não está em cortesia.");
        Courtesy courtesy = ofSubscription(current.id());

        Offer offer = offer(command);
        var licenseParams = new MapSqlParameterSource("company", companyId).addValue("plans", offer.plans());
        jdbc.queryForList("select id from company where id=:company for no key update", licenseParams);
        jdbc.queryForList("select id from plan where id in (:plans) order by id for share", licenseParams);
        if (Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists(select from company_licenses where company_id=:company and used_users >
                    (select case when count(*)=count(user_limit) then max(user_limit) end
                     from plan where id in (:plans)))
                """, licenseParams, Boolean.class))) {
            throw conflict("USER_LIMIT_REACHED", "O plano escolhido não comporta os usuários e convites existentes.");
        }
        boolean annual = command.billingPeriod() == BillingPeriod.ANNUAL;
        // No anual, a mensalidade guardada é a de tabela: ela só serve de referência para voltar ao mensal.
        BigDecimal monthly = annual ? offer.monthly() : amount;
        Subscription created = subscriptions.createFromCourtesy(companyId, new CatalogPriceQuote(offer.plans(), monthly, today,
                command.bundleId() == null ? CatalogPricingSource.INDIVIDUAL_PLANS : CatalogPricingSource.PLAN_BUNDLE,
                command.bundleId()), today, first);
        jdbc.update("""
                update subscription_courtesy set ended_at = :at, ended_by = :by, converted_subscription_id = :created,
                    offer_name = :offer, billing_period = :period, monthly_amount = :monthly, annual_amount = :annual,
                    first_charge_on = :first
                where id = :id
                """, new MapSqlParameterSource("id", courtesy.id()).addValue("at", now()).addValue("by", operator.userId())
                .addValue("created", created.getId()).addValue("offer", offer.name()).addValue("period", command.billingPeriod().name())
                .addValue("monthly", monthly).addValue("annual", annual ? amount : null).addValue("first", first));
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("subscriptionId", created.getId().toString());
        after.put("plan", offer.name());
        after.put("billingPeriod", command.billingPeriod().name());
        after.put("amount", amount.toPlainString());
        after.put("firstChargeOn", first.toString());
        audits.recordPlatformAction(companyId, AuditModule.PLATFORM, AuditAction.UPDATE, ENTITY, courtesy.id(),
                Map.of("subscriptionId", current.id().toString(), "courtesy", true), after,
                Map.of("operation", "convert-courtesy"));
        return ofSubscription(current.id());
    }

    /** Cortesias, ativas ou encerradas, pela assinatura em que foram dadas. */
    @Transactional(readOnly = true)
    public Map<UUID, Courtesy> bySubscription(UUID companyId) {
        Map<UUID, Courtesy> result = new HashMap<>();
        jdbc.query(SELECT + " where company_id = :company", Map.of("company", companyId), SubscriptionCourtesyService::courtesy)
                .forEach(value -> result.put(value.subscriptionId(), value));
        return result;
    }

    private record Offer(String name, Set<UUID> plans, BigDecimal monthly) { }

    private Offer offer(ConvertCommand command) {
        var now = catalog.currentCatalog();
        var found = command.planId() != null
                ? now.plans().stream().filter(plan -> plan.id().equals(command.planId())).findFirst()
                        .map(plan -> new Offer(plan.name(), Set.of(plan.id()), plan.amount()))
                : now.bundles().stream().filter(bundle -> bundle.id().equals(command.bundleId())).findFirst()
                        .map(bundle -> new Offer(bundle.name(), bundle.plans().stream().map(PublicBundlePlanResponse::id)
                                .collect(Collectors.toSet()), bundle.amount()));
        return found.filter(offer -> offer.monthly() != null && offer.monthly().signum() > 0)
                .orElseThrow(() -> conflict("COURTESY_PLAN_NOT_IN_CATALOG", "Este plano não está à venda no catálogo atual."));
    }

    private SubscriptionOverview lockCurrent(UUID companyId) {
        Boolean active = jdbc.query("select active from company where id = :id", Map.of("id", companyId),
                (rs, n) -> rs.getBoolean(1)).stream().findFirst().orElseThrow(() -> notFound("Empresa não encontrada."));
        if (!active) throw conflict("COURTESY_COMPANY_INACTIVE", "Esta empresa está inativa.");
        locks.lockCompanyId(companyId);
        return billing.currentSubscription(companyId).orElseThrow(() -> notFound("Esta empresa não tem assinatura."));
    }

    private Courtesy ofSubscription(UUID subscriptionId) {
        return jdbc.query(SELECT + " where subscription_id = :subscription", Map.of("subscription", subscriptionId),
                SubscriptionCourtesyService::courtesy).getFirst();
    }

    static final String SELECT = """
            select id, subscription_id, company_id, reason, granted_at, ended_at, converted_subscription_id, offer_name,
                billing_period, monthly_amount, annual_amount, first_charge_on, notice_sent_at
            from subscription_courtesy
            """;

    static Courtesy courtesy(ResultSet rs, int row) throws SQLException {
        String period = rs.getString("billing_period");
        return new Courtesy(rs.getObject("id", UUID.class), rs.getObject("subscription_id", UUID.class),
                rs.getObject("company_id", UUID.class), rs.getString("reason"), instant(rs, "granted_at"), instant(rs, "ended_at"),
                rs.getObject("converted_subscription_id", UUID.class), rs.getString("offer_name"),
                period == null ? null : BillingPeriod.valueOf(period), rs.getBigDecimal("monthly_amount"),
                rs.getBigDecimal("annual_amount"), rs.getObject("first_charge_on", LocalDate.class), instant(rs, "notice_sent_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        var value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static BigDecimal amount(BigDecimal value) {
        if (value == null || value.signum() <= 0) throw invalid("amount", "Informe um valor maior que zero.");
        if (value.stripTrailingZeros().scale() > 2) throw invalid("amount", "Use no máximo duas casas decimais.");
        if (value.compareTo(MAX_AMOUNT) > 0) throw invalid("amount", "O valor é alto demais.");
        return value.setScale(2);
    }

    private OffsetDateTime now() {
        return OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    @org.springframework.beans.factory.annotation.Value("${commercial.signup.enabled:true}")
    private boolean commercialEnabled;

    public void requirePlatformOwner() { requireOwner(); }

    private PlatformOperatorContext requireOwner() {
        return operators.currentOperator().filter(operator -> operator.globalRole() == PlatformUserRole.PLATFORM_OWNER)
                .orElseThrow(() -> new AccessDeniedException("É preciso ser dono da plataforma."));
    }

    private static ApiException invalid(String field, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED, message, List.of(new FieldViolation(field, message)));
    }

    private static ApiException conflict(String reason, String message) {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION, message, List.of(), reason);
    }

    private static ApiException notFound(String message) {
        return new ApiException(HttpStatus.NOT_FOUND, ErrorCode.RESOURCE_NOT_FOUND, message);
    }
}
