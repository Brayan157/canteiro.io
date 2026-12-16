package com.renovar.canteiro.io.identity.application;

import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.identity.domain.User;
import com.renovar.canteiro.io.identity.domain.UserRepository;
import com.renovar.canteiro.io.identity.domain.UserType;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;

@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
class OwnerMfaService {
    private final JdbcTemplate jdbc;
    private final OwnerTotp totp;
    private final Clock clock;
    private final UserRepository users;
    private final LoginAttemptPolicy attempts;
    private final AuditEventRecorder audit;

    MfaChallengeResponse beginIfOwner(User user, boolean remember) {
        if (user.getUserType() != UserType.PLATFORM) return null;
        UUID id = user.getId();
        String role = jdbc.queryForObject("select global_role from platform_user where user_id=? for update",
                String.class, id);
        if (!"PLATFORM_OWNER".equals(role)) return null;
        boolean enabled = Boolean.TRUE.equals(jdbc.queryForObject(
                "select exists(select from platform_owner_mfa where user_id=? and enabled)", Boolean.class, id));
        String token = OwnerTotp.randomHex(32);
        Instant expires = clock.instant().plusSeconds(300);
        String secret = null;
        List<String> codes = null;
        if (!enabled) {
            byte[] seed = OwnerTotp.random(20);
            secret = OwnerTotp.base32(seed);
            codes = IntStream.range(0, 8).mapToObj(n -> OwnerTotp.randomHex(8)).toList();
            jdbc.update("""
                    insert into platform_owner_mfa(user_id,encrypted_secret) values (?,?)
                    on conflict (user_id) do update set encrypted_secret=excluded.encrypted_secret
                    """, id, totp.seal(id, seed));
            jdbc.update("delete from platform_owner_recovery where user_id=?", id);
            for (String code : codes) {
                jdbc.update("insert into platform_owner_recovery(user_id,code_hash) values (?,?)",
                        id, attempts.key(id + ":" + code));
            }
        }
        jdbc.update("""
                update platform_owner_mfa set challenge_hash=?,expires_at=?,remember_access=?,password_fingerprint=?
                where user_id=?
                """, attempts.key(token), expires.atOffset(ZoneOffset.UTC), remember, attempts.key(user.getPasswordHash()), id);
        event(id, AuditAction.UPDATE, enabled ? "CHALLENGE" : "SETUP_STARTED");
        return new MfaChallengeResponse(token, expires,
                enabled ? MfaChallengeResponse.Step.VERIFY : MfaChallengeResponse.Step.SETUP, secret, codes);
    }

    record Verified(User user, boolean remember) {}
    private record Factor(UUID id, byte[] sealed, boolean enabled, long last, boolean remember,
                          String passwordFingerprint, Instant expires) {}

    Verified check(String token, String submitted) {
        String hash = attempts.key(token);
        // Lock in the same order as setup. Recheck the challenge after a concurrent replacement.
        List<UUID> owners = jdbc.queryForList("""
                select p.user_id from platform_user p join platform_owner_mfa m on p.user_id=m.user_id
                where m.challenge_hash=? and p.global_role='PLATFORM_OWNER' for update of p
                """, UUID.class, hash);
        if (owners.isEmpty()) return null;
        UUID id = owners.getFirst();
        var rows = jdbc.query("""
                select m.user_id,m.encrypted_secret,m.enabled,coalesce(m.last_counter,-1),m.remember_access,
                       m.password_fingerprint,m.expires_at
                from platform_owner_mfa m join app_user u on u.id=m.user_id
                where m.user_id=? and m.challenge_hash=? and u.status='ACTIVE' and u.user_type='PLATFORM'
                for update of m,u
                """, (rs,n) -> new Factor(rs.getObject(1, UUID.class), rs.getBytes(2), rs.getBoolean(3),
                rs.getLong(4), rs.getBoolean(5), rs.getString(6), rs.getObject(7, OffsetDateTime.class).toInstant()), id, hash);
        if (rows.isEmpty()) return null;
        Factor factor = rows.getFirst();
        User user = users.findById(id).orElseThrow();
        Instant now = clock.instant();
        if (!factor.expires().isAfter(now) || user.getPasswordHash() == null
                || !factor.passwordFingerprint().equals(attempts.key(user.getPasswordHash()))) {
            event(id, AuditAction.LOGIN_FAILED, "EXPIRED");
            return null;
        }
        String key = attempts.key("owner-mfa:" + id);
        var state = attempts.admitAccount(key);
        String code = submitted.strip().toUpperCase(Locale.ROOT);
        boolean recovered = factor.enabled() && code.matches("[A-F0-9]{16}") && jdbc.update(
                "delete from platform_owner_recovery where user_id=? and code_hash=?",
                id, attempts.key(id + ":" + code)) == 1;
        long counter = recovered ? factor.last() : OwnerTotp.match(totp.open(id, factor.sealed()),
                now.getEpochSecond() / 30, factor.last(), code);
        if (counter < 0) {
            attempts.failure(key, state);
            event(id, AuditAction.LOGIN_FAILED, "INVALID_CODE");
            return null;
        }
        attempts.success(key);
        jdbc.update("""
                update platform_owner_mfa set enabled=true,last_counter=?,challenge_hash=null,
                expires_at=null,password_fingerprint=null,remember_access=false where user_id=?
                """, counter, id);
        if (!factor.enabled()) event(id, AuditAction.ACTIVATE, "ENROLLED");
        event(id, AuditAction.LOGIN, recovered ? "RECOVERY" : "TOTP");
        return new Verified(user, factor.remember());
    }

    private void event(UUID id, AuditAction action, String stage) {
        audit.recordSystemAction(null, AuditModule.PLATFORM, action, "PlatformOwnerMfa", id,
                null, null, Map.of("stage", stage));
    }
}
