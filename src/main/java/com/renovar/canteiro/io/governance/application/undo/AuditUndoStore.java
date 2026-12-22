package com.renovar.canteiro.io.governance.application.undo;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Cópias temporárias e cifradas usadas pelo Desfazer. Toda leitura é limitada à empresa. */
@Repository
@RequiredArgsConstructor
public class AuditUndoStore {
    private final NamedParameterJdbcTemplate jdbc;

    public record Snapshot(UUID eventId, UUID companyId, String entityType, UUID entityId, String beforeState,
                           String afterState, Instant expiresAt, UUID changeRequestId, String requestState,
                           boolean pending, String requestReason, boolean undone) { }

    private static final String SELECT = """
            select s.*, coalesce(r.status = 'PENDING', false) as pending, r.justification as request_reason
            from audit_undo_snapshot s left join change_request r on r.id = s.change_request_id
            """;

    private static final RowMapper<Snapshot> ROW = (rs, n) -> new Snapshot(rs.getObject("audit_event_id", UUID.class),
            rs.getObject("company_id", UUID.class), rs.getString("entity_type"), rs.getObject("entity_id", UUID.class),
            rs.getString("before_state"), rs.getString("after_state"), rs.getObject("expires_at", OffsetDateTime.class).toInstant(),
            rs.getObject("change_request_id", UUID.class), rs.getString("request_state"), rs.getBoolean("pending"),
            rs.getString("request_reason"),
            rs.getObject("undone_by_event_id") != null);

    public void insert(UUID eventId, UUID companyId, String entityType, UUID entityId, String before, String after,
                       Instant createdAt, Instant expiresAt) {
        jdbc.update("""
                insert into audit_undo_snapshot(audit_event_id, company_id, entity_type, entity_id, before_state, after_state, created_at, expires_at)
                values (:event, :company, :type, :entity, :before, :after, :created, :expires)
                """, new MapSqlParameterSource().addValue("event", eventId).addValue("company", companyId)
                .addValue("type", entityType).addValue("entity", entityId).addValue("before", before).addValue("after", after)
                .addValue("created", createdAt.atOffset(ZoneOffset.UTC)).addValue("expires", expiresAt.atOffset(ZoneOffset.UTC)));
    }

    public List<Snapshot> findAll(UUID companyId, Collection<UUID> eventIds, Instant now) {
        if (eventIds.isEmpty()) return List.of();
        return jdbc.query(SELECT + " where s.company_id = :company and s.audit_event_id in (:events) and s.expires_at > :now",
                Map.of("company", companyId, "events", eventIds, "now", now.atOffset(ZoneOffset.UTC)), ROW);
    }

    /** Trava a linha para que dois pedidos ao mesmo tempo não desfaçam a mesma alteração. */
    public Optional<Snapshot> lock(UUID companyId, UUID eventId, Instant now) {
        return jdbc.query(SELECT + " where s.company_id = :company and s.audit_event_id = :event and s.expires_at > :now for update of s",
                Map.of("company", companyId, "event", eventId, "now", now.atOffset(ZoneOffset.UTC)), ROW).stream().findFirst();
    }

    public Optional<Snapshot> findByRequest(UUID companyId, UUID changeRequestId) {
        return jdbc.query(SELECT + " where s.company_id = :company and s.change_request_id = :request",
                Map.of("company", companyId, "request", changeRequestId), ROW).stream().findFirst();
    }

    public void linkRequest(UUID eventId, UUID changeRequestId, String requestState) {
        jdbc.update("update audit_undo_snapshot set change_request_id = :request, request_state = :state where audit_event_id = :event",
                Map.of("request", changeRequestId, "state", requestState, "event", eventId));
    }

    public void markUndone(UUID eventId, UUID undoneByEventId) {
        jdbc.update("update audit_undo_snapshot set undone_by_event_id = :by where audit_event_id = :event",
                Map.of("by", undoneByEventId, "event", eventId));
    }

    /** Uma solicitação pendente segura a cópia até a decisão, para a aprovação conseguir conferir o registro. */
    public int deleteExpired(Instant now) {
        return jdbc.update("""
                delete from audit_undo_snapshot s where s.expires_at <= :now
                  and not exists (select from change_request r where r.id = s.change_request_id and r.status = 'PENDING')
                """, Map.of("now", now.atOffset(ZoneOffset.UTC)));
    }
}
