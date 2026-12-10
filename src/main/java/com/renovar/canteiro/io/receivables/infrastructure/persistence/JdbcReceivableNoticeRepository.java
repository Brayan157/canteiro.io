package com.renovar.canteiro.io.receivables.infrastructure.persistence;

import com.renovar.canteiro.io.receivables.application.ReceivableNoticeRepository;
import com.renovar.canteiro.io.receivables.application.ReceivableNoticeService.ReceivableNoticeItem;
import com.renovar.canteiro.io.receivables.application.ReceivableNoticeService.Status;
import com.renovar.canteiro.io.shared.domain.CurrencyCode;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class JdbcReceivableNoticeRepository implements ReceivableNoticeRepository {
    private static final String SELECT = """
            SELECT id, status, created_at, sent_at, currency, outstanding_amount, due_on
              FROM receivable_notice WHERE company_id = :company AND receivable_id = :receivable
            """;
    private static final RowMapper<ReceivableNoticeItem> ITEM = (rs, row) -> {
        var sentAt = rs.getObject("sent_at", OffsetDateTime.class);
        return new ReceivableNoticeItem(rs.getObject("id", UUID.class), Status.valueOf(rs.getString("status")),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(), sentAt == null ? null : sentAt.toInstant(),
                CurrencyCode.valueOf(rs.getString("currency")), rs.getBigDecimal("outstanding_amount").toPlainString(),
                rs.getObject("due_on", LocalDate.class));
    };
    private final JdbcClient jdbc;

    @Override
    public List<ReceivableNoticeItem> history(UUID companyId, UUID receivableId) {
        return forTitle(SELECT + " ORDER BY created_at DESC, id DESC LIMIT 50", companyId, receivableId)
                .query(ITEM).list();
    }

    @Override
    public Optional<ReceivableNoticeItem> unresolved(UUID companyId, UUID receivableId) {
        return forTitle(SELECT + " AND status IN ('SENDING', 'DELIVERY_UNKNOWN')", companyId, receivableId)
                .query(ITEM).optional();
    }

    @Override
    public Optional<ReceivableNoticeItem> findByOperation(UUID companyId, UUID receivableId, UUID operationId) {
        return forTitle(SELECT + " AND operation_id = :operation", companyId, receivableId)
                .param("operation", operationId).query(ITEM).optional();
    }

    @Override
    public boolean reserve(ReceivableNoticeItem item, UUID companyId, UUID userId, UUID operationId, UUID contractId, UUID receivableId) {
        return forTitle("""
                INSERT INTO receivable_notice (id, company_id, requested_by, operation_id, contract_id, receivable_id,
                    status, currency, outstanding_amount, due_on, created_at)
                VALUES (:id, :company, :user, :operation, :contract, :receivable, 'SENDING', :currency,
                    :amount, :due, :created)
                ON CONFLICT DO NOTHING
                """, companyId, receivableId)
                .param("id", item.id()).param("user", userId).param("operation", operationId).param("contract", contractId)
                .param("currency", item.currency().name()).param("amount", new BigDecimal(item.outstandingAmount()))
                .param("due", item.dueOn()).param("created", item.createdAt().atOffset(ZoneOffset.UTC)).update() == 1;
    }

    @Override
    public void finish(UUID companyId, UUID id, Status status, Instant sentAt) {
        int updated = jdbc.sql("""
                UPDATE receivable_notice SET status = :status, sent_at = :sent
                  WHERE id = :id AND company_id = :company AND status = 'SENDING'
                """).param("id", id).param("company", companyId).param("status", status.name())
                .param("sent", sentAt == null ? null : sentAt.atOffset(ZoneOffset.UTC), Types.TIMESTAMP_WITH_TIMEZONE)
                .update();
        if (updated != 1) throw new IllegalStateException("No claimed receivable notice was updated.");
    }

    private JdbcClient.StatementSpec forTitle(String sql, UUID company, UUID receivable) {
        return jdbc.sql(sql).param("company", company).param("receivable", receivable);
    }
}
