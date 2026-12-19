package com.renovar.canteiro.io.platform.subscription.application;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.identity.domain.PlatformUserRole;
import com.renovar.canteiro.io.platform.support.application.PlatformOperatorContextHolder;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class GatewayEventReviewService {
    private final PlatformOperatorContextHolder operators;
    private final JdbcTemplate jdbc;
    private final PaymentGatewayEventProcessingService processor;
    private final AuditEventRecorder audit;

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record GatewayEventReview(UUID id, String provider, String externalEventId, String externalChargeId,
                                     String eventType, Instant occurredAt, Instant receivedAt, String status,
                                     UUID chargeId, String failureReason) {}

    private static final String SELECT = """
            select e.id, e.provider, e.external_event_id, e.external_charge_id, e.event_type,
                   e.occurred_at, e.received_at, e.status, c.id as charge_id
            from payment_gateway_event e left join platform_charge c
              on c.provider=e.provider and c.external_charge_id=e.external_charge_id
            """;

    @Transactional(readOnly = true)
    public Page<GatewayEventReview> failures(Pageable page) {
        requireOwner();
        long total = jdbc.queryForObject("select count(*) from payment_gateway_event where status='FAILED'", Long.class);
        var items = jdbc.query(SELECT + """
                where e.status='FAILED' order by e.received_at desc, e.id desc limit ? offset ?
                """, this::map, page.getPageSize(), page.getOffset());
        return new PageImpl<>(items, page, total);
    }

    @Transactional
    public GatewayEventReview retry(UUID id) {
        requireOwner();
        var before = jdbc.query(SELECT + " where e.id=? for update of e", this::map, id).stream().findFirst()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, ErrorCode.RESOURCE_NOT_FOUND,
                        "Evento não encontrado."));
        if ("PROCESSED".equals(before.status())) return before;
        if (!"FAILED".equals(before.status())) {
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION,
                    "Aguarde o processamento inicial.");
        }
        processor.processInCurrentTransaction(id);
        var after = jdbc.queryForObject(SELECT + " where e.id=?", this::map, id);
        audit.recordPlatformAction(null, AuditModule.PLATFORM, AuditAction.UPDATE, "PaymentGatewayEvent", id,
                Map.of("status", before.status()), Map.of("status", after.status()),
                Map.of("origin", "gateway-event-retry"));
        return after;
    }

    private void requireOwner() {
        operators.currentOperator().filter(op -> op.globalRole() == PlatformUserRole.PLATFORM_OWNER)
                .orElseThrow(() -> new AccessDeniedException("É preciso ser dono da plataforma."));
    }

    private GatewayEventReview map(ResultSet rs, int row) throws SQLException {
        UUID charge = rs.getObject("charge_id", UUID.class);
        String status = rs.getString("status");
        String reason = null;
        if ("FAILED".equals(status)) {
            reason = charge == null ? "Cobrança sem vínculo com a plataforma." : "Processamento pendente de revisão.";
        }
        return new GatewayEventReview(rs.getObject("id", UUID.class), rs.getString("provider"),
                rs.getString("external_event_id"), rs.getString("external_charge_id"), rs.getString("event_type"),
                rs.getTimestamp("occurred_at").toInstant(), rs.getTimestamp("received_at").toInstant(),
                status, charge, reason);
    }
}
