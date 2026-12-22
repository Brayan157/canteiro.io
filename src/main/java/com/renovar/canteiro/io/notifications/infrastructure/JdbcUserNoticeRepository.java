package com.renovar.canteiro.io.notifications.infrastructure;

import com.renovar.canteiro.io.notifications.domain.Deadline;
import com.renovar.canteiro.io.notifications.domain.NoticeKind;
import com.renovar.canteiro.io.notifications.domain.NoticeTopic;
import com.renovar.canteiro.io.notifications.domain.UserNotice;
import com.renovar.canteiro.io.notifications.domain.UserNoticeRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Repository
@RequiredArgsConstructor
public class JdbcUserNoticeRepository implements UserNoticeRepository {
    private static final String OWNED = " WHERE company_id = :company AND user_id = :user ";
    private final JdbcClient jdbc;

    @Override
    public List<UUID> activeCompanies() {
        return jdbc.sql("SELECT id FROM company WHERE active ORDER BY id").query(UUID.class).list();
    }

    @Override
    public List<Recipient> activeUsers(UUID companyId) {
        return jdbc.sql("""
                SELECT u.id, u.email FROM app_user u JOIN company_user member ON member.user_id = u.id
                WHERE member.company_id = :company AND u.status = 'ACTIVE' ORDER BY u.id
                """).param("company", companyId)
                .query((row, index) -> new Recipient(row.getObject("id", UUID.class), row.getString("email"))).list();
    }

    @Override
    public boolean startRun(UUID companyId, LocalDate runOn, Instant now) {
        return jdbc.sql("""
                INSERT INTO user_notice_run (company_id, run_on, recorded_at) VALUES (:company, :runOn, :now)
                ON CONFLICT DO NOTHING
                """).param("company", companyId).param("runOn", runOn).param("now", utc(now)).update() == 1;
    }

    @Override
    public void add(UUID companyId, UUID userId, Deadline deadline, int milestoneDays, Instant now) {
        owned("""
                INSERT INTO user_notice (id, company_id, user_id, kind, source_id, due_on, milestone_days, created_at)
                VALUES (:id, :company, :user, :kind, :source, :dueOn, :milestone, :now)
                ON CONFLICT ON CONSTRAINT uk_user_notice_occurrence DO NOTHING
                """, companyId, userId).param("id", UUID.randomUUID()).param("kind", deadline.kind().name())
                .param("source", deadline.sourceId()).param("dueOn", deadline.dueOn()).param("milestone", milestoneDays)
                .param("now", utc(now)).update();
    }

    @Override
    public List<UserNotice> list(UUID companyId, UUID userId) {
        return owned("SELECT * FROM user_notice" + OWNED + "ORDER BY created_at DESC, due_on, milestone_days, id",
                companyId, userId)
                .query((row, index) -> new UserNotice(row.getObject("id", UUID.class), NoticeKind.valueOf(row.getString("kind")),
                        row.getObject("source_id", UUID.class), row.getObject("due_on", LocalDate.class),
                        row.getInt("milestone_days"), instant(row.getObject("created_at", OffsetDateTime.class)),
                        instant(row.getObject("read_at", OffsetDateTime.class)))).list();
    }

    @Override
    public void markRead(UUID companyId, UUID userId, Collection<UUID> ids, Instant now) {
        if (!ids.isEmpty()) {
            owned("UPDATE user_notice SET read_at = :now" + OWNED + "AND read_at IS NULL AND id IN (:ids)", companyId, userId)
                    .param("ids", ids).param("now", utc(now)).update();
        }
    }

    @Override
    public Set<UUID> claimForDigest(UUID companyId, UUID userId) {
        return Set.copyOf(owned("SELECT id FROM user_notice" + OWNED + "AND digested_at IS NULL FOR UPDATE SKIP LOCKED",
                companyId, userId).query(UUID.class).list());
    }

    @Override
    public void markDigested(UUID companyId, UUID userId, Collection<UUID> ids, Collection<UUID> emailed, Instant now) {
        owned("UPDATE user_notice SET digested_at = :now" + OWNED + "AND id IN (:ids)", companyId, userId)
                .param("ids", ids).param("now", utc(now)).update();
        if (!emailed.isEmpty()) {
            owned("UPDATE user_notice SET emailed = TRUE" + OWNED + "AND id IN (:ids)", companyId, userId)
                    .param("ids", emailed).update();
        }
    }

    @Override
    public Set<NoticeTopic> mutedTopics(UUID companyId, UUID userId) {
        return owned("SELECT topic FROM user_notice_preference" + OWNED + "AND NOT email_enabled", companyId, userId)
                .query(String.class).list().stream().map(NoticeTopic::valueOf).collect(Collectors.toUnmodifiableSet());
    }

    @Override
    public void savePreference(UUID companyId, UUID userId, NoticeTopic topic, boolean emailEnabled, Instant now) {
        owned("""
                INSERT INTO user_notice_preference (company_id, user_id, topic, email_enabled, updated_at)
                VALUES (:company, :user, :topic, :enabled, :now)
                ON CONFLICT (company_id, user_id, topic)
                DO UPDATE SET email_enabled = EXCLUDED.email_enabled, updated_at = EXCLUDED.updated_at
                """, companyId, userId).param("topic", topic.name()).param("enabled", emailEnabled)
                .param("now", utc(now)).update();
    }

    private JdbcClient.StatementSpec owned(String sql, UUID companyId, UUID userId) {
        return jdbc.sql(sql).param("company", companyId).param("user", userId);
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    private static Instant instant(OffsetDateTime value) {
        return value == null ? null : value.toInstant();
    }
}
