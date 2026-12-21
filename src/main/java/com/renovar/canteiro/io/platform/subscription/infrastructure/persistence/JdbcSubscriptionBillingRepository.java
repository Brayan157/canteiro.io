package com.renovar.canteiro.io.platform.subscription.infrastructure.persistence;

import com.renovar.canteiro.io.platform.subscription.domain.CompanySubscriptionAccessRepository;
import com.renovar.canteiro.io.platform.subscription.domain.PlatformChargeStatus;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionAccessLevel;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionBillingRepository;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionCycleKey;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class JdbcSubscriptionBillingRepository implements SubscriptionBillingRepository {
    private final NamedParameterJdbcTemplate jdbc;

    private final CompanySubscriptionAccessRepository locks;
    private final Clock clock;
    // Condições em vigor hoje: trocas de periodicidade agendadas para o fim do período ainda não valem.
    /**
     * Condições em vigor em :today. A última troca de plano ou periodicidade já iniciada define a composição;
     * um reajuste agendado pela plataforma substitui o valor a partir da data dele, desde que seja posterior
     * a essa troca e que o assinante não tenha pedido outra troca depois do agendamento (ela já usa o preço de tabela).
     * Na assinatura que nasceu de uma cortesia, a periodicidade e o valor anual combinados valem até a primeira troca.
     */
    static final String LATEST_CHANGE = """
            left join lateral (
                select case when adj.id is not null then adj.new_monthly_amount else ch.monthly_amount end monthly_amount,
                    case when adj.id is not null then adj.new_annual_amount
                        when ch.billing_period is null then coalesce(agreed.annual_amount, s.initial_annual_amount) else ch.annual_amount end annual_amount,
                    coalesce(ch.billing_period, agreed.billing_period,
                        case when s.initial_annual_amount is not null then 'ANNUAL' else 'MONTHLY' end) billing_period, ch.plan_names
                from (select 1) one
                left join subscription_courtesy agreed on agreed.converted_subscription_id=s.id
                left join lateral (
                    select r.monthly_amount, r.annual_amount, r.billing_period, r.plan_names, r.effective_on from subscription_service_request r
                    where r.company_id=s.company_id and r.subscription_id=s.id
                      and r.request_type in ('CHANGE_PLAN','CHANGE_PERIOD') and r.effective_on<=:today
                    order by r.seq desc limit 1
                ) ch on true
                left join lateral (
                    select a.id, a.new_monthly_amount, a.new_annual_amount from subscription_price_adjustment a
                    where a.company_id=s.company_id and a.subscription_id=s.id and a.cancelled_at is null
                      and a.effective_on<=:today and (ch.effective_on is null or a.effective_on>=ch.effective_on)
                      and not exists (select from subscription_service_request later
                          where later.company_id=a.company_id and later.subscription_id=a.subscription_id
                            and later.request_type in ('CHANGE_PLAN','CHANGE_PERIOD') and later.requested_at>a.scheduled_at)
                    order by a.effective_on desc, a.seq desc limit 1
                ) adj on true
            ) changed on true
            """;
    private static final String BILLABLE = """
            select s.id, s.company_id, coalesce(changed.monthly_amount,s.quoted_amount) quoted_amount,
                s.trial_ends_on, s.pricing_effective_date
            from subscription s join company c on c.id = s.company_id
            """ + LATEST_CHANGE + """
            where (s.status = 'AWAITING_PAYMENT' or (s.status = 'TRIAL' and s.from_courtesy)) and c.active
              and not exists (select from subscription_courtesy k where k.subscription_id=s.id)
              and not exists (select from subscription_service_request r
                  where r.company_id=s.company_id and r.subscription_id=s.id and r.request_type='CANCEL')
            """;

    private static BillableSubscription billable(ResultSet rs, int row) throws SQLException {
        return new BillableSubscription(rs.getObject("id", UUID.class), rs.getObject("company_id", UUID.class),
                rs.getBigDecimal("quoted_amount"), date(rs, "trial_ends_on"), date(rs, "pricing_effective_date"));
    }

    @Override
    public List<BillableSubscription> billableSubscriptions() {
        return jdbc.query(BILLABLE + " order by s.created_at, s.id", Map.of("today", LocalDate.now(clock)),
                JdbcSubscriptionBillingRepository::billable);
    }

    @Override
    public Optional<BillableSubscription> lockBillable(UUID companyId, UUID subscriptionId) {
        locks.lockCompanyId(companyId);
        return jdbc.query(BILLABLE + " and s.company_id=:company and s.id=:subscription",
                Map.of("company", companyId, "subscription", subscriptionId, "today", LocalDate.now(clock)),
                JdbcSubscriptionBillingRepository::billable)
                .stream().findFirst();
    }

    @Override
    public boolean lockAndCheckCancellation(UUID companyId, UUID subscriptionId) {
        locks.lockCompanyId(companyId);
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists(select from subscription_service_request
                    where company_id=:company and subscription_id=:subscription and request_type='CANCEL')
                """, Map.of("company", companyId, "subscription", subscriptionId), Boolean.class));
    }

    @Override
    public Optional<LocalDate> endedOn(UUID companyId, LocalDate today) {
        return jdbc.query("""
                select min(r.effective_on) as effective_on from subscription_service_request r
                    where r.company_id=:company and r.request_type='CANCEL' and r.effective_on<=:today
                      and r.subscription_id=(select id from subscription where company_id=:company
                                             order by created_at desc,id limit 1)
                """, Map.of("company", companyId, "today", today),
                (rs, n) -> rs.getObject("effective_on", LocalDate.class)).stream()
                .filter(java.util.Objects::nonNull).findFirst();
    }

    @Override
    public List<Cancellation> pendingTerminations(LocalDate today) {
        return jdbc.query("""
                select r.id, r.company_id, r.subscription_id, r.effective_on
                from subscription_service_request r
                where r.request_type='CANCEL' and r.effective_on<=:today
                  and not exists (select from subscription_termination t where t.request_id=r.id)
                order by r.effective_on, r.seq
                """, Map.of("today", today), (rs, row) -> new Cancellation(rs.getObject("id", UUID.class),
                rs.getObject("company_id", UUID.class), rs.getObject("subscription_id", UUID.class),
                date(rs, "effective_on")));
    }

    @Override
    public boolean recordTermination(Cancellation cancellation, Instant now) {
        locks.lockCompanyId(cancellation.companyId());
        return jdbc.update("""
                insert into subscription_termination(request_id, recorded_at)
                select id, :recorded from subscription_service_request
                where id=:request and company_id=:company and subscription_id=:subscription
                  and request_type='CANCEL' and effective_on=:effective
                on conflict (request_id) do nothing
                """, Map.of("request", cancellation.requestId(), "company", cancellation.companyId(),
                "subscription", cancellation.subscriptionId(), "effective", cancellation.effectiveOn(),
                "recorded", now.atOffset(ZoneOffset.UTC))) == 1;
    }

    @Override
    public Optional<LocalDate> latestChargeDueDate(UUID subscriptionId) {
        return Optional.ofNullable(jdbc.queryForObject("select max(due_date) from platform_charge where subscription_id = :id"
                        + " and idempotency_key not like 'subscription-upgrade-%'",
                new MapSqlParameterSource("id", subscriptionId), LocalDate.class));
    }

    @Override
    public Optional<YearMonth> nextCycleAfterBilled(UUID subscriptionId) {
        return cycleKeys(subscriptionId, false).stream().map(SubscriptionCycleKey::endExclusive).max(YearMonth::compareTo);
    }

    @Override
    public boolean hasActiveCycleCharge(UUID subscriptionId, YearMonth start) {
        return cycleKeys(subscriptionId, true).stream().anyMatch(key -> key.start().equals(start));
    }

    private List<SubscriptionCycleKey> cycleKeys(UUID subscriptionId, boolean activeOnly) {
        return jdbc.queryForList("""
                select idempotency_key from platform_charge where subscription_id = :id
                  and (idempotency_key like :monthly or idempotency_key like :annual)
                """ + (activeOnly ? " and status <> 'CANCELLED'" : ""),
                new MapSqlParameterSource("id", subscriptionId)
                        .addValue("monthly", SubscriptionCycleKey.MONTHLY_PREFIX + subscriptionId + "-%")
                        .addValue("annual", SubscriptionCycleKey.ANNUAL_PREFIX + subscriptionId + "-%"), String.class)
                .stream().map(key -> SubscriptionCycleKey.parse(subscriptionId, key)).flatMap(Optional::stream).toList();
    }

    @Override
    public Optional<LocalDate> latestPeriodChange(UUID companyId, UUID subscriptionId) {
        return jdbc.queryForList("""
                select effective_on from subscription_service_request
                where company_id=:company and subscription_id=:subscription and request_type='CHANGE_PERIOD'
                order by seq desc limit 1
                """, Map.of("company", companyId, "subscription", subscriptionId), LocalDate.class).stream().findFirst();
    }

    @Override
    public Terms termsOn(UUID companyId, UUID subscriptionId, LocalDate date) {
        return jdbc.query("""
                select coalesce(changed.monthly_amount,s.quoted_amount) monthly_amount, changed.annual_amount,
                    coalesce(changed.billing_period,'MONTHLY') billing_period
                from subscription s
                """ + LATEST_CHANGE + """
                where s.company_id=:company and s.id=:subscription
                """, Map.of("company", companyId, "subscription", subscriptionId, "today", date), (rs, row) -> new Terms(
                BillingPeriod.valueOf(rs.getString("billing_period")), rs.getBigDecimal("monthly_amount"),
                rs.getBigDecimal("annual_amount"))).stream().findFirst()
                .orElseThrow(() -> new IllegalStateException("A assinatura não existe."));
    }

    @Override
    public Optional<String> gatewayCustomer(UUID companyId, String provider) {
        return jdbc.queryForList("select external_customer_id from platform_gateway_customer where company_id = :company and provider = :provider",
                new MapSqlParameterSource("company", companyId).addValue("provider", provider), String.class).stream().findFirst();
    }

    @Override
    public void saveGatewayCustomer(UUID companyId, String provider, String externalCustomerId) {
        jdbc.update("""
                insert into platform_gateway_customer (company_id, provider, external_customer_id) values (:company, :provider, :external)
                on conflict (company_id, provider) do nothing
                """, new MapSqlParameterSource("company", companyId).addValue("provider", provider).addValue("external", externalCustomerId));
    }

    @Override
    public Optional<CompanyProfile> companyProfile(UUID companyId) {
        return jdbc.query("select id, corporate_name, trade_name, document, email, phone from company where id = :id",
                new MapSqlParameterSource("id", companyId), (rs, row) -> new CompanyProfile(rs.getObject("id", UUID.class),
                        rs.getString("corporate_name"), rs.getString("trade_name"), rs.getString("document"), rs.getString("email"),
                        rs.getString("phone"))).stream().findFirst();
    }

    @Override
    public void savePaymentLink(UUID chargeId, String paymentUrl) {
        jdbc.update("insert into platform_charge_payment_link (charge_id, payment_url) values (:charge, :url) on conflict (charge_id) do nothing",
                new MapSqlParameterSource("charge", chargeId).addValue("url", paymentUrl));
    }

    @Override
    public Map<UUID, String> paymentLinks(Collection<UUID> chargeIds) {
        Map<UUID, String> result = new LinkedHashMap<>();
        if (chargeIds.isEmpty()) return result;
        jdbc.query("select charge_id, payment_url from platform_charge_payment_link where charge_id in (:ids)",
                new MapSqlParameterSource("ids", chargeIds), rs -> { result.put(rs.getObject("charge_id", UUID.class), rs.getString("payment_url")); });
        return result;
    }

    @Override
    public void insertManualPayment(ManualPayment value) {
        jdbc.update("""
                insert into platform_charge_manual_payment (id, charge_id, company_id, received_on, amount, payment_method, note,
                    proof_filename, proof_content_type, proof_size, proof_sha256, proof_storage_key, recorded_by_user_id, gateway_synced, created_at)
                values (:id, :charge, :company, :receivedOn, :amount, :method, :note, :filename, :type, :size, :sha, :key, :by, :synced, :createdAt)
                """, new MapSqlParameterSource("id", value.id()).addValue("charge", value.chargeId()).addValue("company", value.companyId())
                .addValue("receivedOn", value.receivedOn()).addValue("amount", value.amount()).addValue("method", value.paymentMethod())
                .addValue("note", value.note()).addValue("filename", value.proofFilename()).addValue("type", value.proofContentType())
                .addValue("size", value.proofSize()).addValue("sha", value.proofSha256()).addValue("key", value.proofStorageKey())
                .addValue("by", value.recordedByUserId()).addValue("synced", value.gatewaySynced())
                .addValue("createdAt", value.createdAt().atOffset(ZoneOffset.UTC)));
    }

    @Override
    public Map<UUID, ManualPayment> manualPayments(Collection<UUID> chargeIds) {
        Map<UUID, ManualPayment> result = new LinkedHashMap<>();
        if (chargeIds.isEmpty()) return result;
        jdbc.query("select * from platform_charge_manual_payment where charge_id in (:ids)", new MapSqlParameterSource("ids", chargeIds), rs -> {
            var payment = MANUAL.mapRow(rs, 0);
            result.put(payment.chargeId(), payment);
        });
        return result;
    }

    @Override
    public Optional<SubscriptionOverview> currentSubscription(UUID companyId) {
        return jdbc.query("""
                select s.id, s.company_id, s.status, coalesce(changed.monthly_amount,s.quoted_amount) quoted_amount, s.trial_started_on, s.trial_ends_on, s.price_guaranteed_until,
                    coalesce(changed.billing_period,'MONTHLY') billing_period, changed.annual_amount,
                    coalesce(changed.plan_names,array(select i.plan_name from subscription_item i where i.subscription_id = s.id order by i.plan_name)) plans,
                    a.access_level, s.from_courtesy,
                    exists(select from subscription_courtesy k where k.subscription_id=s.id and k.ended_at is null) courtesy
                from subscription s
                """ + LATEST_CHANGE + """
                left join company_subscription_access a on a.company_id = s.company_id
                where s.company_id = :company
                order by s.created_at desc, s.id
                limit 1
                """, new MapSqlParameterSource("company", companyId).addValue("today", LocalDate.now(clock)), (rs, row) -> new SubscriptionOverview(rs.getObject("id", UUID.class),
                rs.getObject("company_id", UUID.class), SubscriptionStatus.valueOf(rs.getString("status")), rs.getBigDecimal("quoted_amount"),
                date(rs, "trial_started_on"), date(rs, "trial_ends_on"), strings(rs.getArray("plans")),
                rs.getString("access_level") == null ? SubscriptionAccessLevel.FULL : SubscriptionAccessLevel.valueOf(rs.getString("access_level")),
                BillingPeriod.valueOf(rs.getString("billing_period")), rs.getBigDecimal("annual_amount"), date(rs, "price_guaranteed_until"),
                rs.getBoolean("courtesy"), rs.getBoolean("from_courtesy")))
                .stream().findFirst();
    }

    @Override
    public List<CompanyCharge> chargesByCompany(UUID companyId, int limit) {
        return jdbc.query("""
                select id, subscription_id, billing_method, amount, due_date, status, last_gateway_event_at, updated_at
                from platform_charge where company_id = :company order by due_date desc, created_at desc, id limit :limit
                """, new MapSqlParameterSource("company", companyId).addValue("limit", limit), (rs, row) -> new CompanyCharge(
                rs.getObject("id", UUID.class), rs.getObject("subscription_id", UUID.class), rs.getString("billing_method"),
                rs.getBigDecimal("amount"), date(rs, "due_date"), PlatformChargeStatus.valueOf(rs.getString("status")),
                instant(rs, "last_gateway_event_at"), instant(rs, "updated_at")));
    }

    @Override
    public List<DelinquentCharge> unpaidChargesDueBefore(LocalDate today) {
        return jdbc.query("""
                select p.id, p.company_id, coalesce(c.trade_name, c.corporate_name) company_name, c.document, c.email, p.due_date, p.amount,
                    p.status, coalesce(a.access_level, 'FULL') access_level,
                    (select max(t.expires_at) from trust_unlock t where t.charge_id = p.id and t.company_id = p.company_id
                        and t.starts_at <= now() and t.expires_at > now()) trust_expires_at
                from platform_charge p
                join company c on c.id = p.company_id
                left join company_subscription_access a on a.company_id = p.company_id
                where p.status in ('PENDING', 'OVERDUE') and p.due_date < :today
                  and not exists (select 1 from platform_charge_manual_payment m where m.charge_id = p.id)
                order by p.due_date, p.id
                """, new MapSqlParameterSource("today", today), (rs, row) -> new DelinquentCharge(rs.getObject("id", UUID.class),
                rs.getObject("company_id", UUID.class), rs.getString("company_name"), rs.getString("document"), rs.getString("email"),
                date(rs, "due_date"), rs.getBigDecimal("amount"), PlatformChargeStatus.valueOf(rs.getString("status")),
                SubscriptionAccessLevel.valueOf(rs.getString("access_level")), instant(rs, "trust_expires_at")));
    }

    private static final RowMapper<ManualPayment> MANUAL = (rs, row) -> new ManualPayment(rs.getObject("id", UUID.class),
            rs.getObject("charge_id", UUID.class), rs.getObject("company_id", UUID.class), date(rs, "received_on"),
            rs.getBigDecimal("amount"), rs.getString("payment_method"), rs.getString("note"), rs.getString("proof_filename"),
            rs.getString("proof_content_type"), (Integer) rs.getObject("proof_size"), rs.getString("proof_sha256"),
            rs.getString("proof_storage_key"), rs.getObject("recorded_by_user_id", UUID.class), rs.getBoolean("gateway_synced"),
            instant(rs, "created_at"));

    private static LocalDate date(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, LocalDate.class);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static List<String> strings(Array array) throws SQLException {
        return array == null ? List.of() : Arrays.stream((Object[]) array.getArray()).map(String::valueOf).toList();
    }
}
