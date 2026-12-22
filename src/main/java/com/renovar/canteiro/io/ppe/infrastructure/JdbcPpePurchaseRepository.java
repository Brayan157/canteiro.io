package com.renovar.canteiro.io.ppe.infrastructure;

import com.renovar.canteiro.io.ppe.domain.PpeDeliveryUnit;
import com.renovar.canteiro.io.ppe.domain.PpePaymentMode;
import com.renovar.canteiro.io.ppe.domain.PpePaymentStatus;
import com.renovar.canteiro.io.ppe.domain.PpePurchaseRepository;
import com.renovar.canteiro.io.ppe.domain.PpeScope;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.renovar.canteiro.io.ppe.infrastructure.PpeSql.WAREHOUSE_IN_SCOPE;
import static com.renovar.canteiro.io.ppe.infrastructure.PpeSql.scoped;

@Repository
@RequiredArgsConstructor
class JdbcPpePurchaseRepository implements PpePurchaseRepository {
    /** Última escolha de pagamento de cada compra, com a conta que ela gerou ou apontou. */
    private static final String CURRENT_PAYMENT = """
            LEFT JOIN LATERAL (SELECT x.mode, x.payable_operation_id, x.paid_on, COALESCE(x.financial_group_id, g.id) AS group_id
                FROM ppe_purchase_payment x
                LEFT JOIN payable_financial_group g ON g.company_id = x.company_id AND g.operation_id = x.payable_operation_id
                WHERE x.company_id = p.company_id AND x.purchase_id = p.id ORDER BY x.sequence DESC LIMIT 1) y ON TRUE
            """;
    private static final String PURCHASES = """
            SELECT z.* FROM (
                SELECT p.*, w.name AS warehouse_name, o.name AS cost_work_name, COALESCE(p.supplier_name, f.name) AS supplier_label,
                    y.mode, y.group_id, y.paid_on, t.payable_id,
                    CASE WHEN y.mode IS NULL THEN 'AWAITING_FINANCE'
                         WHEN y.group_id IS NULL THEN COALESCE((SELECT CASE c.status WHEN 'PENDING' THEN 'AWAITING_APPROVAL' ELSE 'REJECTED' END
                             FROM change_request c WHERE c.company_id = p.company_id AND c.entity_type = 'PayableCreation'
                                 AND c.entity_id = y.payable_operation_id ORDER BY c.created_at DESC LIMIT 1), 'AWAITING_FINANCE')
                         WHEN t.titles = t.cancelled THEN 'CANCELLED'
                         WHEN t.paid = t.titles - t.cancelled THEN 'PAID'
                         WHEN t.paid + t.partial > 0 THEN 'PARTIALLY_PAID'
                         ELSE 'OPEN' END AS payment_status
                FROM ppe_purchase p
                JOIN warehouse w ON w.id = p.warehouse_id
                LEFT JOIN obra o ON o.id = p.cost_work_id
                LEFT JOIN supplier f ON f.id = p.supplier_id
                """ + CURRENT_PAYMENT + """
                LEFT JOIN LATERAL (SELECT COUNT(*) AS titles, COUNT(*) FILTER (WHERE q.status = 'CANCELLED') AS cancelled,
                        COUNT(*) FILTER (WHERE q.status = 'PAID') AS paid, COUNT(*) FILTER (WHERE q.status = 'PARTIALLY_PAID') AS partial,
                        (ARRAY_AGG(q.id ORDER BY q.due_on, q.created_at, q.id))[1] AS payable_id
                    FROM payable q WHERE q.company_id = p.company_id AND q.financial_group_id = y.group_id) t ON y.group_id IS NOT NULL
                WHERE p.company_id = :company AND """ + " " + WAREHOUSE_IN_SCOPE + ") z WHERE TRUE ";
    private static final String FILTER = """
             AND (CAST(:warehouse AS UUID) IS NULL OR z.warehouse_id = :warehouse)
             AND (CAST(:from AS DATE) IS NULL OR z.bought_on >= :from) AND (CAST(:to AS DATE) IS NULL OR z.bought_on <= :to)
             AND (CAST(:pending AS BOOLEAN) IS NULL
                  OR :pending = (z.cancelled_at IS NULL AND z.payment_status IN ('AWAITING_FINANCE', 'REJECTED')))
            """;
    private static final RowMapper<Purchase> PURCHASE = (row, index) -> new Purchase(row.getObject("id", UUID.class),
            row.getObject("warehouse_id", UUID.class), row.getString("warehouse_name"), row.getObject("cost_work_id", UUID.class),
            row.getString("cost_work_name"), row.getObject("supplier_id", UUID.class), row.getString("supplier_label"),
            row.getObject("bought_on", LocalDate.class), row.getString("bought_by"), row.getString("document_number"),
            row.getBigDecimal("items_amount"), row.getBigDecimal("freight_amount"), row.getBigDecimal("discount_amount"),
            row.getBigDecimal("total_amount"), row.getObject("recorded_by", UUID.class),
            row.getObject("recorded_at", OffsetDateTime.class).toInstant(),
            row.getObject("cancelled_at") == null ? null : row.getObject("cancelled_at", OffsetDateTime.class).toInstant(),
            row.getString("cancel_reason"), row.getString("mode") == null ? null : PpePaymentMode.valueOf(row.getString("mode")),
            PpePaymentStatus.valueOf(row.getString("payment_status")), row.getObject("group_id", UUID.class),
            row.getObject("payable_id", UUID.class), row.getObject("paid_on", LocalDate.class));

    private final JdbcClient jdbc;

    @Override
    public Optional<Operation> findOperation(UUID company, UUID operationId) {
        return jdbc.sql("SELECT id, payload_hash FROM ppe_purchase WHERE company_id = :company AND operation_id = :operation")
                .param("company", company).param("operation", operationId)
                .query((row, index) -> new Operation(row.getObject("id", UUID.class), row.getString("payload_hash"))).optional();
    }

    @Override
    public void insert(UUID company, Purchase purchase, UUID operationId, String payloadHash) {
        jdbc.sql("""
                INSERT INTO ppe_purchase (id, company_id, operation_id, payload_hash, warehouse_id, cost_work_id, supplier_id, supplier_name,
                    bought_on, bought_by, document_number, items_amount, freight_amount, discount_amount, total_amount, recorded_by, recorded_at)
                VALUES (:id, :company, :operation, :hash, :warehouse, :costWork, :supplier, :supplierName, :boughtOn, :boughtBy, :document,
                    :items, :freight, :discount, :total, :by, :at)
                """).param("id", purchase.id()).param("company", company).param("operation", operationId).param("hash", payloadHash)
                .param("warehouse", purchase.warehouseId()).param("costWork", purchase.costWorkId()).param("supplier", purchase.supplierId())
                .param("supplierName", purchase.supplierName()).param("boughtOn", purchase.boughtOn()).param("boughtBy", purchase.boughtBy())
                .param("document", purchase.documentNumber()).param("items", purchase.itemsAmount()).param("freight", purchase.freightAmount())
                .param("discount", purchase.discountAmount()).param("total", purchase.totalAmount()).param("by", purchase.recordedBy())
                .param("at", purchase.recordedAt().atOffset(ZoneOffset.UTC)).update();
    }

    @Override
    public boolean lock(UUID company, UUID purchaseId) {
        return jdbc.sql("SELECT id FROM ppe_purchase WHERE company_id = :company AND id = :id FOR UPDATE")
                .param("company", company).param("id", purchaseId).query(UUID.class).optional().isPresent();
    }

    @Override
    public void cancel(UUID company, UUID purchaseId, UUID by, Instant at, String reason) {
        jdbc.sql("""
                UPDATE ppe_purchase SET cancelled_at = :at, cancelled_by = :by, cancel_reason = :reason
                WHERE company_id = :company AND id = :id
                """).param("at", at.atOffset(ZoneOffset.UTC)).param("by", by).param("reason", reason)
                .param("company", company).param("id", purchaseId).update();
    }

    @Override
    public void insertPayment(UUID company, UUID purchaseId, Payment payment, Instant at) {
        jdbc.sql("""
                INSERT INTO ppe_purchase_payment (company_id, purchase_id, sequence, mode, payable_operation_id, financial_group_id,
                    paid_on, payment_method, recorded_by, recorded_at)
                SELECT :company, :purchase, COALESCE(MAX(sequence), 0) + 1, :mode, CAST(:operation AS UUID), CAST(:group AS UUID),
                    CAST(:paidOn AS DATE), :method, CAST(:by AS UUID), CAST(:at AS TIMESTAMPTZ)
                FROM ppe_purchase_payment WHERE company_id = :company AND purchase_id = :purchase
                """).param("company", company).param("purchase", purchaseId).param("mode", payment.mode().name())
                .param("operation", payment.payableOperationId()).param("group", payment.financialGroupId()).param("paidOn", payment.paidOn())
                .param("method", payment.paymentMethod()).param("by", payment.recordedBy()).param("at", at.atOffset(ZoneOffset.UTC)).update();
    }

    @Override
    public Optional<Payment> currentPayment(UUID company, UUID purchaseId) {
        return jdbc.sql("""
                SELECT mode, payable_operation_id, financial_group_id, paid_on, payment_method, recorded_by FROM ppe_purchase_payment
                WHERE company_id = :company AND purchase_id = :purchase ORDER BY sequence DESC LIMIT 1
                """).param("company", company).param("purchase", purchaseId)
                .query((row, index) -> new Payment(PpePaymentMode.valueOf(row.getString("mode")),
                        row.getObject("payable_operation_id", UUID.class), row.getObject("financial_group_id", UUID.class),
                        row.getObject("paid_on", LocalDate.class), row.getString("payment_method"),
                        row.getObject("recorded_by", UUID.class))).optional();
    }

    @Override
    public Page<Purchase> list(PpeScope scope, Filter filter, int page, int size) {
        var rows = filtered(scoped(jdbc, PURCHASES + FILTER + " ORDER BY z.bought_on DESC, z.recorded_at DESC, z.id LIMIT :size OFFSET :offset",
                scope), filter).param("size", size).param("offset", (long) page * size).query(PURCHASE).list();
        long total = filtered(scoped(jdbc, "SELECT COUNT(*) FROM (" + PURCHASES + FILTER + ") c", scope), filter).query(Long.class).single();
        return new PageImpl<>(rows, PageRequest.of(page, size), total);
    }

    @Override
    public Optional<Purchase> find(PpeScope scope, UUID purchaseId) {
        return scoped(jdbc, PURCHASES + " AND z.id = :id", scope).param("id", purchaseId).query(PURCHASE).optional();
    }

    @Override
    public List<PurchaseLot> lots(UUID company, UUID purchaseId) {
        return jdbc.sql("""
                SELECT l.id, i.id AS item_id, i.name, i.delivery_unit, s.label, l.lot_code, l.ca_number, l.ca_expires_on,
                    l.manufacturer_expires_on, l.quantity, l.items_amount, l.total_cost
                FROM ppe_lot l JOIN ppe_item_size s ON s.id = l.size_id JOIN ppe_item i ON i.id = s.item_id
                WHERE l.company_id = :company AND l.purchase_id = :purchase ORDER BY LOWER(i.name), s.position, l.id
                """).param("company", company).param("purchase", purchaseId)
                .query((row, index) -> new PurchaseLot(row.getObject("id", UUID.class), row.getObject("item_id", UUID.class),
                        row.getString("name"), PpeDeliveryUnit.valueOf(row.getString("delivery_unit")), row.getString("label"),
                        row.getString("lot_code"), row.getString("ca_number"), row.getObject("ca_expires_on", LocalDate.class),
                        row.getObject("manufacturer_expires_on", LocalDate.class), row.getInt("quantity"),
                        row.getBigDecimal("items_amount"), row.getBigDecimal("total_cost"))).list();
    }

    @Override
    public boolean hasOtherMovements(UUID company, UUID purchaseId) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM ppe_stock_movement m JOIN ppe_lot l ON l.id = m.lot_id
                    WHERE m.company_id = :company AND l.purchase_id = :purchase AND m.kind <> 'PURCHASE')
                """).param("company", company).param("purchase", purchaseId).query(Boolean.class).single();
    }

    @Override
    public void lockFinancialGroup(UUID company, UUID groupId) {
        jdbc.sql("SELECT id FROM payable_financial_group WHERE company_id = :company AND id = :id FOR UPDATE")
                .param("company", company).param("id", groupId).query(UUID.class).optional();
    }

    @Override
    public BigDecimal linkedAmount(UUID company, UUID groupId, UUID exceptPurchase) {
        return jdbc.sql("SELECT COALESCE(SUM(p.total_amount), 0) FROM ppe_purchase p " + CURRENT_PAYMENT
                        + " WHERE p.company_id = :company AND p.cancelled_at IS NULL AND y.group_id = :group AND p.id <> :except")
                .param("company", company).param("group", groupId).param("except", exceptPurchase).query(BigDecimal.class).single();
    }

    @Override
    public BigDecimal groupAmount(UUID company, UUID groupId) {
        return jdbc.sql("""
                SELECT COALESCE(SUM(original_amount), 0) FROM payable WHERE company_id = :company AND financial_group_id = :group
                    AND status NOT IN ('DRAFT', 'CANCELLED', 'RENEGOTIATED')
                """).param("company", company).param("group", groupId).query(BigDecimal.class).single();
    }

    @Override
    public Optional<UUID> epiCategory(UUID company) {
        return jdbc.sql("SELECT id FROM financial_category WHERE company_id = :company AND code = 'EPI' AND active")
                .param("company", company).query(UUID.class).optional();
    }

    private static JdbcClient.StatementSpec filtered(JdbcClient.StatementSpec query, Filter filter) {
        return query.param("warehouse", filter.warehouseId()).param("from", filter.from()).param("to", filter.to())
                .param("pending", filter.pendingPayment());
    }
}
