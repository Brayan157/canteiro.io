package com.renovar.canteiro.io.platform.subscription.infrastructure.persistence;

import com.renovar.canteiro.io.platform.subscription.domain.PlatformChargeStatus;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionAccessLevel;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionBillingRepository;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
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

    @Override
    public List<BillableSubscription> billableSubscriptions() {
        return jdbc.query("""
                select s.id, s.company_id, s.quoted_amount, s.trial_ends_on, s.pricing_effective_date
                from subscription s join company c on c.id = s.company_id
                where s.status = 'AWAITING_PAYMENT' and c.active
                order by s.created_at, s.id
                """, new MapSqlParameterSource(), (rs, row) -> new BillableSubscription(rs.getObject("id", UUID.class),
                rs.getObject("company_id", UUID.class), rs.getBigDecimal("quoted_amount"), date(rs, "trial_ends_on"),
                date(rs, "pricing_effective_date")));
    }

    @Override
    public Optional<LocalDate> latestChargeDueDate(UUID subscriptionId) {
        return Optional.ofNullable(jdbc.queryForObject("select max(due_date) from platform_charge where subscription_id = :id",
                new MapSqlParameterSource("id", subscriptionId), LocalDate.class));
    }

    @Override
    public Optional<java.time.YearMonth> latestBilledCycle(UUID subscriptionId) {
        String prefix = "subscription-cycle-" + subscriptionId + "-";
        String key = jdbc.queryForObject("select max(idempotency_key) from platform_charge where subscription_id = :id and idempotency_key like :prefix",
                new MapSqlParameterSource("id", subscriptionId).addValue("prefix", prefix + "%"), String.class);
        return key == null ? Optional.empty() : Optional.of(java.time.YearMonth.parse(key.substring(prefix.length())));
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
                .addValue("createdAt", Timestamp.from(value.createdAt())));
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
                select s.id, s.company_id, s.status, s.quoted_amount, s.trial_started_on, s.trial_ends_on,
                    array(select i.plan_name from subscription_item i where i.subscription_id = s.id order by i.plan_name) plans,
                    a.access_level
                from subscription s
                left join company_subscription_access a on a.company_id = s.company_id
                where s.company_id = :company
                order by s.created_at desc, s.id
                limit 1
                """, new MapSqlParameterSource("company", companyId), (rs, row) -> new SubscriptionOverview(rs.getObject("id", UUID.class),
                rs.getObject("company_id", UUID.class), SubscriptionStatus.valueOf(rs.getString("status")), rs.getBigDecimal("quoted_amount"),
                date(rs, "trial_started_on"), date(rs, "trial_ends_on"), strings(rs.getArray("plans")),
                rs.getString("access_level") == null ? SubscriptionAccessLevel.FULL : SubscriptionAccessLevel.valueOf(rs.getString("access_level"))))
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
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    private static List<String> strings(Array array) throws SQLException {
        return array == null ? List.of() : Arrays.stream((Object[]) array.getArray()).map(String::valueOf).toList();
    }
}
