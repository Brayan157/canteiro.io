package com.renovar.canteiro.io.identity.infrastructure.persistence;

import com.renovar.canteiro.io.identity.domain.LoginAttemptRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Repository;

import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

@Repository
@RequiredArgsConstructor
public class JdbcLoginAttemptRepository implements LoginAttemptRepository {
    private final JdbcClient jdbc;

    @Override
    public State lock(Scope scope, String hash, Instant now) {
        // UPSERT acquires the row lock even if the key was just created by another worker.
        return jdbc.sql("""
                INSERT INTO login_attempt_limit (scope, subject_hash, attempts, expires_at)
                VALUES (:scope, :hash, 0, :now)
                ON CONFLICT (scope, subject_hash) DO UPDATE SET subject_hash = EXCLUDED.subject_hash
                RETURNING attempts, blocked_until, expires_at
                """).param("scope", scope.name()).param("hash", hash).param("now", utc(now))
                .query((rs, row) -> {
                    OffsetDateTime blocked = rs.getObject("blocked_until", OffsetDateTime.class);
                    return new State(rs.getInt("attempts"), blocked == null ? null : blocked.toInstant(),
                            rs.getObject("expires_at", OffsetDateTime.class).toInstant());
                }).single();
    }

    @Override
    public void save(Scope scope, String hash, State state) {
        jdbc.sql("""
                UPDATE login_attempt_limit
                SET attempts = :attempts, blocked_until = :blocked, expires_at = :expires
                WHERE scope = :scope AND subject_hash = :hash
                """).param("scope", scope.name()).param("hash", hash).param("attempts", state.attempts())
                .param("blocked", state.blockedUntil() == null ? null : utc(state.blockedUntil()), Types.TIMESTAMP_WITH_TIMEZONE)
                .param("expires", utc(state.expiresAt())).update();
    }

    @Override
    public void clear(Scope scope, String hash) {
        jdbc.sql("DELETE FROM login_attempt_limit WHERE scope = :scope AND subject_hash = :hash")
                .param("scope", scope.name()).param("hash", hash).update();
    }

    @Scheduled(fixedDelayString = "PT1M", initialDelayString = "PT1M")
    public void purgeExpired() {
        jdbc.sql("""
                WITH expired AS (
                    SELECT scope, subject_hash FROM login_attempt_limit
                    WHERE expires_at <= CURRENT_TIMESTAMP
                    ORDER BY expires_at LIMIT 1000 FOR UPDATE SKIP LOCKED
                )
                DELETE FROM login_attempt_limit AS attempt USING expired
                WHERE attempt.scope = expired.scope AND attempt.subject_hash = expired.subject_hash
                """).update();
    }

    private static OffsetDateTime utc(Instant value) {
        return value.atOffset(ZoneOffset.UTC);
    }
}
