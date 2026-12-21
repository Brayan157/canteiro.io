package com.renovar.canteiro.io.identity.application;

import com.renovar.canteiro.io.governance.application.SecurityAuditRecorder;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.identity.domain.User;
import com.renovar.canteiro.io.identity.domain.UserType;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class LoginDevices {
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final SecurityAuditRecorder audit;

    public record Device(UUID id, String device, Instant signedInAt, boolean current) {}

    // Mesmo bloqueio durante a rotação impede que um refresh ressuscite uma sessão encerrada.
    void lockRefresh(String hash) {
        jdbc.queryForList("""
                select id from app_user where id = (select user_id from refresh_token where token_hash = ?)
                for no key update
                """, hash);
    }

    // Audit uses a separate transaction and must acquire KEY SHARE for the actor FK.
    private void lock(UUID user) {
        jdbc.queryForObject("select id from app_user where id = ? for no key update", UUID.class, user);
    }

    void register(User user, UUID session) {
        if (user.getUserType() != UserType.COMPANY) return;
        UUID id = user.getId();
        lock(id);
        list(id, session).stream().skip(1).forEach(old -> revoke(id, old.id(), "SESSION_LIMIT"));
        jdbc.update("""
                delete from login_device d where user_id = ? and not exists (
                    select 1 from refresh_token r where r.session_id = d.session_id
                    and revoked_at is null and expires_at > ?)
                """, id, java.sql.Timestamp.from(clock.instant()));
        jdbc.update("insert into login_device(session_id,user_id,device) values (?,?,?)", session, id, label());
    }

    public List<Device> list(UUID user, UUID current) {
        return jdbc.query("""
                select r.session_id, coalesce(d.device,'Dispositivo desconhecido') device,
                       coalesce(d.signed_in_at,min(r.created_at)) started
                from refresh_token r left join login_device d on d.session_id=r.session_id
                where r.user_id=? and r.revoked_at is null and r.expires_at > ?
                group by r.session_id,d.device,d.signed_in_at order by started desc, r.session_id
                """, (rs, row) -> {
            UUID id = rs.getObject("session_id", UUID.class);
            return new Device(id, rs.getString("device"), rs.getTimestamp("started").toInstant(), id.equals(current));
        }, user, java.sql.Timestamp.from(clock.instant()));
    }

    @Transactional
    public void end(UUID user, UUID current, UUID target) {
        lock(user);
        if (!current.equals(target)) revoke(user, target, "REMOTE_LOGOUT");
    }

    private void revoke(UUID user, UUID session, String reason) {
        int changed = jdbc.update("""
                update refresh_token set revoked_at=?,version=version+1
                where user_id=? and session_id=? and revoked_at is null
                """, java.sql.Timestamp.from(clock.instant()), user, session);
        if (changed > 0) audit.recordForUser(user, AuditAction.LOGOUT, Map.of("reason", reason));
    }

    private String label() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs)) {
            return "Dispositivo desconhecido";
        }
        String agent = String.valueOf(attrs.getRequest().getHeader("User-Agent"));
        String browser = agent.contains("Edg/") ? "Edge" : agent.contains("Firefox/") ? "Firefox"
                : agent.contains("Chrome/") ? "Chrome" : agent.contains("Safari/") ? "Safari" : "Navegador";
        String os = agent.contains("Android") ? "Android" : agent.contains("iPhone") || agent.contains("iPad")
                ? "iOS" : agent.contains("Windows") ? "Windows" : agent.contains("Macintosh") ? "macOS"
                : agent.contains("Linux") ? "Linux" : "sistema desconhecido";
        return browser + " · " + os;
    }
}
