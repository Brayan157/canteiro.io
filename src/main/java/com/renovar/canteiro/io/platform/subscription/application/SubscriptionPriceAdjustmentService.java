package com.renovar.canteiro.io.platform.subscription.application;

import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.identity.domain.PlatformUserRole;
import com.renovar.canteiro.io.platform.catalog.api.response.PublicCatalogResponse;
import com.renovar.canteiro.io.platform.catalog.application.PublicCatalogQueryService;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionBillingRepository;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionBillingRepository.BillingPeriod;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionBillingRepository.SubscriptionOverview;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionStatus;
import com.renovar.canteiro.io.platform.support.application.PlatformOperatorContextHolder;
import com.renovar.canteiro.io.platform.support.domain.PlatformOperatorContext;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import com.renovar.canteiro.io.shared.api.error.FieldViolation;
import com.renovar.canteiro.io.tenancy.application.TenantContextHolder;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Reajuste de preço de quem já assina. A plataforma agenda; o novo valor é o preço de tabela da mesma composição
 * e só vale depois da garantia de 12 meses e de pelo menos 60 dias de aviso. O valor em vigor em cada data é
 * resolvido pelo repositório de cobrança (LATEST_CHANGE), então a fatura, a tela e o PDF usam a mesma regra.
 */
@Service
public class SubscriptionPriceAdjustmentService {
    /** Aviso mínimo, em dias corridos, entre o agendamento e o primeiro vencimento com o novo valor. */
    public static final int NOTICE_DAYS = 60;
    /** Lembrete por e-mail enviado a partir desta antecedência. */
    public static final int REMINDER_DAYS = 7;
    static final ZoneId ZONE = ZoneId.of("America/Sao_Paulo");
    private static final String ENTITY = "SubscriptionPriceAdjustment";

    private final NamedParameterJdbcTemplate jdbc;
    private final SubscriptionBillingRepository billing;
    private final PublicCatalogQueryService catalog;
    private final PlatformOperatorContextHolder operators;
    private final TenantContextHolder tenants;
    private final AccessAuthorizationService authorization;
    private final AuditEventRecorder audits;
    private final Clock clock;

    public SubscriptionPriceAdjustmentService(NamedParameterJdbcTemplate jdbc, SubscriptionBillingRepository billing,
                                              PublicCatalogQueryService catalog, PlatformOperatorContextHolder operators,
                                              TenantContextHolder tenants, AccessAuthorizationService authorization,
                                              AuditEventRecorder audits, Clock clock) {
        this.jdbc = jdbc;
        this.billing = billing;
        this.catalog = catalog;
        this.operators = operators;
        this.tenants = tenants;
        this.authorization = authorization;
        this.audits = audits;
        this.clock = clock;
    }

    public enum Block { NOT_BILLED, CANCELLATION_REQUESTED, NOT_IN_CATALOG, AT_TABLE_PRICE, PERIOD_CHANGE_SCHEDULED, ALREADY_SCHEDULED }

    public record Adjustment(UUID id, UUID subscriptionId, UUID companyId, BillingPeriod billingPeriod, BigDecimal previousAmount,
                             BigDecimal newAmount, LocalDate effectiveOn, Instant scheduledAt, Instant noticeSentAt,
                             Instant reminderSentAt, Instant acknowledgedAt, Instant reminderAcknowledgedAt, Instant cancelledAt,
                             String cancellationReason) {
        /** Nos 7 dias antes da data (até a véspera) o aviso volta como lembrete. */
        public boolean inReminderPeriod(LocalDate today) {
            return !today.isBefore(effectiveOn.minusDays(REMINDER_DAYS)) && today.isBefore(effectiveOn);
        }

        /** Lido na fase atual: o primeiro aviso, ou o lembrete quando já estiver no período do lembrete. */
        public boolean acknowledgedOn(LocalDate today) {
            return inReminderPeriod(today) ? reminderAcknowledgedAt != null : acknowledgedAt != null;
        }
    }

    public record Review(UUID subscriptionId, UUID companyId, String companyName, SubscriptionStatus status,
                         BillingPeriod billingPeriod, List<String> plans, BigDecimal currentAmount, BigDecimal tableAmount,
                         LocalDate priceGuaranteedUntil, LocalDate earliestEffectiveOn, boolean guaranteeEndsSoon,
                         Block block, Adjustment pending) { }

    public record CompanyNotice(Adjustment adjustment, boolean canAcknowledge, boolean reminder, boolean acknowledged) {
        static CompanyNotice of(Adjustment adjustment, boolean canAcknowledge, LocalDate today) {
            return new CompanyNotice(adjustment, canAcknowledge, adjustment.inReminderPeriod(today), adjustment.acknowledgedOn(today));
        }
    }

    // ----- Plataforma -----

    @Transactional(readOnly = true)
    public List<Review> review() {
        requireOwner();
        LocalDate today = today();
        var catalogNow = catalog.currentCatalog();
        List<Review> result = new ArrayList<>();
        for (var row : jdbc.query("""
                select distinct on (s.company_id) s.company_id, s.id, coalesce(nullif(btrim(c.trade_name), ''), c.corporate_name) name
                from subscription s join company c on c.id = s.company_id
                where c.active and s.status in ('TRIAL','AWAITING_PAYMENT')
                  and not exists (select from subscription_courtesy k where k.company_id = s.company_id and k.ended_at is null)
                order by s.company_id, s.created_at desc, s.id
                """, Map.of(), (rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3)})) {
            billing.currentSubscription((UUID) row[0]).filter(sub -> sub.id().equals(row[1]))
                    .ifPresent(sub -> result.add(review(sub, (String) row[2], catalogNow, today)));
        }
        result.sort(java.util.Comparator.comparing((Review r) -> r.priceGuaranteedUntil() == null ? LocalDate.MAX : r.priceGuaranteedUntil())
                .thenComparing(Review::companyName, String.CASE_INSENSITIVE_ORDER));
        return result;
    }

    @Transactional
    public Review schedule(UUID subscriptionId, BigDecimal expectedNewAmount) {
        PlatformOperatorContext operator = requireOwner();
        if (subscriptionId == null) throw invalid("subscriptionId", "Informe a assinatura.");
        UUID companyId = jdbc.query("select company_id from subscription where id = :id for update",
                Map.of("id", subscriptionId), (rs, n) -> rs.getObject(1, UUID.class)).stream().findFirst()
                .orElseThrow(() -> notFound("Assinatura não encontrada."));
        LocalDate today = today();
        SubscriptionOverview sub = billing.currentSubscription(companyId).filter(value -> value.id().equals(subscriptionId))
                .orElseThrow(() -> conflict("PRICE_ADJUSTMENT_NOT_CURRENT", "Esta não é a assinatura atual da empresa."));
        Review current = review(sub, companyName(companyId), catalog.currentCatalog(), today);
        if (current.block() != null) throw conflict("PRICE_ADJUSTMENT_" + current.block().name(), blockMessage(current.block()));
        BigDecimal expected = expectedNewAmount == null ? null : expectedNewAmount.setScale(2, RoundingMode.HALF_UP);
        if (expected == null || expected.compareTo(current.tableAmount()) != 0)
            throw conflict("PRICE_ADJUSTMENT_TABLE_CHANGED", "O preço de tabela mudou. Atualize a lista e confira o novo valor antes de agendar.");
        var table = tableTerms(sub, catalog.currentCatalog(), today).orElseThrow();
        UUID id = UUID.randomUUID();
        Instant now = clock.instant();
        jdbc.update("""
                insert into subscription_price_adjustment(id, subscription_id, company_id, scheduled_by, scheduled_at, billing_period,
                    previous_amount, new_monthly_amount, new_annual_amount, effective_on)
                values (:id, :subscription, :company, :by, :at, :period, :previous, :monthly, :annual, :effective)
                """, new MapSqlParameterSource("id", id).addValue("subscription", subscriptionId).addValue("company", companyId)
                .addValue("by", operator.userId()).addValue("at", java.time.OffsetDateTime.ofInstant(now, java.time.ZoneOffset.UTC)).addValue("period", sub.billingPeriod().name())
                .addValue("previous", current.currentAmount()).addValue("monthly", table.monthly()).addValue("annual", table.annual())
                .addValue("effective", current.earliestEffectiveOn()));
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("subscriptionId", subscriptionId.toString());
        after.put("billingPeriod", sub.billingPeriod().name());
        after.put("previousAmount", current.currentAmount().toPlainString());
        after.put("newAmount", current.tableAmount().toPlainString());
        after.put("effectiveOn", current.earliestEffectiveOn().toString());
        audits.recordDirectAction(AuditModule.PLATFORM, AuditAction.CREATE, ENTITY, id, null, after,
                Map.of("companyId", companyId.toString(), "operation", "schedule-price-adjustment"));
        return review(sub, current.companyName(), catalog.currentCatalog(), today);
    }

    @Transactional
    public Adjustment cancel(UUID adjustmentId, String reason) {
        PlatformOperatorContext operator = requireOwner();
        String text = reason == null ? "" : reason.trim();
        if (text.isEmpty()) throw invalid("reason", "Informe o motivo do cancelamento.");
        if (text.length() > 500) throw invalid("reason", "Use no máximo 500 caracteres.");
        Adjustment adjustment = find(adjustmentId, true).orElseThrow(() -> notFound("Reajuste não encontrado."));
        if (adjustment.cancelledAt() != null) throw conflict("PRICE_ADJUSTMENT_ALREADY_CANCELLED", "Este reajuste já foi cancelado.");
        if (!adjustment.effectiveOn().isAfter(today()))
            throw conflict("PRICE_ADJUSTMENT_ALREADY_EFFECTIVE", "Este reajuste já está valendo e não pode mais ser cancelado.");
        jdbc.update("""
                update subscription_price_adjustment set cancelled_at = :at, cancelled_by = :by, cancellation_reason = :reason where id = :id
                """, new MapSqlParameterSource("id", adjustmentId).addValue("at", java.time.OffsetDateTime.ofInstant(clock.instant(), java.time.ZoneOffset.UTC))
                .addValue("by", operator.userId()).addValue("reason", text));
        audits.recordDirectAction(AuditModule.PLATFORM, AuditAction.UPDATE, ENTITY, adjustmentId,
                Map.of("cancelled", false), Map.of("cancelled", true, "reason", text),
                Map.of("companyId", adjustment.companyId().toString(), "operation", "cancel-price-adjustment"));
        return find(adjustmentId, false).orElseThrow();
    }

    // ----- Assinante -----

    /** Reajuste ainda por vir da assinatura atual da empresa logada, para o aviso na tela. */
    @Transactional(readOnly = true)
    public Optional<CompanyNotice> companyNotice() {
        var tenant = tenants.requireCurrentTenant();
        authorization.requirePermission(AccessModule.COMPANY, AccessAction.READ);
        LocalDate today = today();
        return billing.currentSubscription(tenant.companyId())
                .flatMap(sub -> upcoming(sub.companyId(), sub.id(), today))
                .map(adjustment -> CompanyNotice.of(adjustment, isOwner(tenant.companyId(), tenant.userId()), today));
    }

    /**
     * O dono da empresa confirma que leu o aviso. Fica registrado quem leu e quando. No período do lembrete
     * a confirmação é do lembrete (e também do primeiro aviso, se ainda não tinha sido lido).
     */
    @Transactional
    public CompanyNotice acknowledge(UUID adjustmentId) {
        var tenant = tenants.requireCurrentTenant();
        authorization.requirePermission(AccessModule.COMPANY, AccessAction.READ);
        if (!isOwner(tenant.companyId(), tenant.userId()))
            throw new ApiException(HttpStatus.FORBIDDEN, ErrorCode.ACCESS_DENIED, "Só o dono da empresa confirma a leitura do reajuste.");
        Adjustment adjustment = find(adjustmentId, true).filter(value -> value.companyId().equals(tenant.companyId()))
                .orElseThrow(() -> notFound("Reajuste não encontrado."));
        if (adjustment.cancelledAt() != null) throw conflict("PRICE_ADJUSTMENT_ALREADY_CANCELLED", "Este reajuste foi cancelado.");
        LocalDate today = today();
        if (!adjustment.effectiveOn().isAfter(today))
            throw conflict("PRICE_ADJUSTMENT_ALREADY_EFFECTIVE", "Este reajuste já está valendo.");
        if (adjustment.acknowledgedOn(today)) return CompanyNotice.of(adjustment, true, today);
        boolean reminder = adjustment.inReminderPeriod(today);
        var params = new MapSqlParameterSource("id", adjustmentId)
                .addValue("at", java.time.OffsetDateTime.ofInstant(clock.instant(), java.time.ZoneOffset.UTC)).addValue("by", tenant.userId());
        if (adjustment.acknowledgedAt() == null)
            jdbc.update("update subscription_price_adjustment set acknowledged_at = :at, acknowledged_by = :by where id = :id", params);
        if (reminder)
            jdbc.update("update subscription_price_adjustment set reminder_acknowledged_at = :at, reminder_acknowledged_by = :by where id = :id", params);
        audits.recordDirectAction(AuditModule.COMPANY, AuditAction.UPDATE, ENTITY, adjustmentId,
                Map.of("acknowledged", false), Map.of("acknowledged", true, "reminder", reminder),
                Map.of("operation", reminder ? "acknowledge-price-adjustment-reminder" : "acknowledge-price-adjustment"));
        return CompanyNotice.of(find(adjustmentId, false).orElseThrow(), true, today);
    }

    // ----- Regras -----

    private Review review(SubscriptionOverview sub, String companyName, PublicCatalogResponse catalogNow, LocalDate today) {
        BigDecimal current = sub.billingPeriod() == BillingPeriod.ANNUAL ? sub.annualAmount() : sub.quotedAmount();
        var table = tableTerms(sub, catalogNow, today);
        BigDecimal tableAmount = table.map(t -> sub.billingPeriod() == BillingPeriod.ANNUAL ? t.annual() : t.monthly()).orElse(null);
        LocalDate guarantee = sub.priceGuaranteedUntil();
        LocalDate earliest = today.plusDays(NOTICE_DAYS);
        if (guarantee != null && !guarantee.plusDays(1).isBefore(earliest)) earliest = guarantee.plusDays(1);
        var pending = upcoming(sub.companyId(), sub.id(), today).orElse(null);
        Block block = null;
        if (sub.courtesy()) block = Block.NOT_BILLED;
        else if (sub.status() != SubscriptionStatus.TRIAL && sub.status() != SubscriptionStatus.AWAITING_PAYMENT) block = Block.NOT_BILLED;
        else if (cancellationRequested(sub)) block = Block.CANCELLATION_REQUESTED;
        else if (pending != null) block = Block.ALREADY_SCHEDULED;
        else if (tableAmount == null || current == null) block = Block.NOT_IN_CATALOG;
        else if (tableAmount.compareTo(current) <= 0) block = Block.AT_TABLE_PRICE;
        else if (periodChangeScheduled(sub, today)) block = Block.PERIOD_CHANGE_SCHEDULED;
        boolean endsSoon = guarantee != null && !guarantee.isAfter(today.plusDays(NOTICE_DAYS));
        return new Review(sub.id(), sub.companyId(), companyName, sub.status(), sub.billingPeriod(), sub.plans(), current,
                tableAmount, guarantee, earliest, endsSoon, block, pending);
    }

    private record TableTerms(BigDecimal monthly, BigDecimal annual) { }

    /** Preço de tabela da composição atual: o pacote ou plano idêntico, senão a soma dos planos avulsos. */
    private Optional<TableTerms> tableTerms(SubscriptionOverview sub, PublicCatalogResponse catalogNow, LocalDate today) {
        Set<UUID> composition = Set.copyOf(currentPlanIds(sub, today));
        if (composition.isEmpty()) return Optional.empty();
        for (var bundle : catalogNow.bundles()) {
            if (bundle.plans().stream().map(PublicCatalogResponse.PublicBundlePlanResponse::id).collect(java.util.stream.Collectors.toSet()).equals(composition))
                return terms(bundle.amount(), bundle.annualAmount(), sub);
        }
        var plans = catalogNow.plans().stream().filter(plan -> composition.contains(plan.id())).toList();
        if (plans.size() != composition.size()) return Optional.empty();
        BigDecimal monthly = plans.stream().map(PublicCatalogResponse.PublicPlanResponse::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal annual = plans.stream().allMatch(plan -> plan.annualAmount() != null)
                ? plans.stream().map(PublicCatalogResponse.PublicPlanResponse::annualAmount).reduce(BigDecimal.ZERO, BigDecimal::add) : null;
        return terms(monthly, annual, sub);
    }

    private static Optional<TableTerms> terms(BigDecimal monthly, BigDecimal annual, SubscriptionOverview sub) {
        if (monthly == null || monthly.signum() <= 0) return Optional.empty();
        if (sub.billingPeriod() == BillingPeriod.ANNUAL && (annual == null || annual.signum() <= 0)) return Optional.empty();
        return Optional.of(new TableTerms(monthly.setScale(2, RoundingMode.HALF_UP),
                sub.billingPeriod() == BillingPeriod.ANNUAL ? annual.setScale(2, RoundingMode.HALF_UP) : null));
    }

    private List<UUID> currentPlanIds(SubscriptionOverview sub, LocalDate today) {
        var changed = jdbc.query("""
                select plan_ids from subscription_service_request where company_id = :company and subscription_id = :subscription
                and request_type in ('CHANGE_PLAN','CHANGE_PERIOD') and effective_on <= :today order by seq desc limit 1
                """, params(sub).addValue("today", today), (rs, n) -> List.of((UUID[]) rs.getArray(1).getArray()));
        if (!changed.isEmpty()) return changed.getFirst();
        return jdbc.queryForList("select plan_id from subscription_item where subscription_id = :subscription", params(sub), UUID.class);
    }

    private boolean cancellationRequested(SubscriptionOverview sub) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists(select from subscription_service_request where company_id = :company and subscription_id = :subscription
                and request_type = 'CANCEL')
                """, params(sub), Boolean.class));
    }

    private boolean periodChangeScheduled(SubscriptionOverview sub, LocalDate today) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists(select from subscription_service_request where company_id = :company and subscription_id = :subscription
                and request_type in ('CHANGE_PLAN','CHANGE_PERIOD') and effective_on > :today)
                """, params(sub).addValue("today", today), Boolean.class));
    }

    /** Reajuste não cancelado, ainda por valer e não substituído por uma troca que o assinante pediu depois. */
    private Optional<Adjustment> upcoming(UUID companyId, UUID subscriptionId, LocalDate today) {
        return jdbc.query(SELECT + """
                where a.company_id = :company and a.subscription_id = :subscription and a.cancelled_at is null and a.effective_on > :today
                """ + NOT_SUPERSEDED + " order by a.effective_on desc, a.seq desc limit 1",
                new MapSqlParameterSource("company", companyId).addValue("subscription", subscriptionId).addValue("today", today),
                SubscriptionPriceAdjustmentService::adjustment).stream().findFirst();
    }

    Optional<Adjustment> find(UUID id, boolean lock) {
        return jdbc.query(SELECT + " where a.id = :id" + (lock ? " for update" : ""), Map.of("id", id),
                SubscriptionPriceAdjustmentService::adjustment).stream().findFirst();
    }

    static final String SELECT = """
            select a.id, a.subscription_id, a.company_id, a.billing_period, a.previous_amount,
                case when a.billing_period = 'ANNUAL' then a.new_annual_amount else a.new_monthly_amount end new_amount,
                a.effective_on, a.scheduled_at, a.notice_sent_at, a.reminder_sent_at, a.reminder_acknowledged_at, a.acknowledged_at, a.cancelled_at,
                a.cancellation_reason
            from subscription_price_adjustment a
            """;

    /** Sem troca pedida depois do agendamento, sem cancelamento e sem cortesia: nesses casos o novo valor nunca é cobrado. */
    static final String NOT_SUPERSEDED = """
            and not exists (select from subscription_service_request later
                where later.company_id = a.company_id and later.subscription_id = a.subscription_id
                  and (later.request_type = 'CANCEL'
                       or (later.request_type in ('CHANGE_PLAN','CHANGE_PERIOD') and later.requested_at > a.scheduled_at)))
            and not exists (select from subscription_courtesy k where k.subscription_id = a.subscription_id)
            """;

    static Adjustment adjustment(ResultSet rs, int row) throws SQLException {
        return new Adjustment(rs.getObject("id", UUID.class), rs.getObject("subscription_id", UUID.class),
                rs.getObject("company_id", UUID.class), BillingPeriod.valueOf(rs.getString("billing_period")),
                rs.getBigDecimal("previous_amount"), rs.getBigDecimal("new_amount"), rs.getObject("effective_on", LocalDate.class),
                instant(rs, "scheduled_at"), instant(rs, "notice_sent_at"), instant(rs, "reminder_sent_at"),
                instant(rs, "acknowledged_at"), instant(rs, "reminder_acknowledged_at"), instant(rs, "cancelled_at"), rs.getString("cancellation_reason"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        var value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static MapSqlParameterSource params(SubscriptionOverview sub) {
        return new MapSqlParameterSource("company", sub.companyId()).addValue("subscription", sub.id());
    }

    private String companyName(UUID companyId) {
        return jdbc.queryForObject("select coalesce(nullif(btrim(trade_name), ''), corporate_name) from company where id = :id",
                Map.of("id", companyId), String.class);
    }

    private boolean isOwner(UUID companyId, UUID userId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists(select from company_user cu join app_user u on u.id = cu.user_id and u.status = 'ACTIVE'
                where cu.company_id = :company and cu.user_id = :user and cu.company_owner)
                """, new MapSqlParameterSource("company", companyId).addValue("user", userId), Boolean.class));
    }

    LocalDate today() {
        return LocalDate.now(clock.withZone(ZONE));
    }

    private PlatformOperatorContext requireOwner() {
        PlatformOperatorContext operator = operators.currentOperator()
                .orElseThrow(() -> new AccessDeniedException("É preciso ser dono da plataforma."));
        if (operator.globalRole() != PlatformUserRole.PLATFORM_OWNER) throw new AccessDeniedException("É preciso ser dono da plataforma.");
        return operator;
    }

    static String blockMessage(Block block) {
        return switch (Objects.requireNonNull(block)) {
            case NOT_BILLED -> "Esta assinatura não está em teste nem em cobrança.";
            case CANCELLATION_REQUESTED -> "O assinante já pediu o cancelamento.";
            case NOT_IN_CATALOG -> "A composição desta assinatura não tem preço de tabela no catálogo atual.";
            case AT_TABLE_PRICE -> "Esta assinatura já paga o preço de tabela ou mais.";
            case PERIOD_CHANGE_SCHEDULED -> "Há uma troca de plano ou de periodicidade agendada pelo assinante.";
            case ALREADY_SCHEDULED -> "Já existe um reajuste agendado para esta assinatura.";
        };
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
