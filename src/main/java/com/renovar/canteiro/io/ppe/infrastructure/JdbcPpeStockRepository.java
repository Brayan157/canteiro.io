package com.renovar.canteiro.io.ppe.infrastructure;

import com.renovar.canteiro.io.ppe.domain.PpeDeliveryUnit;
import com.renovar.canteiro.io.ppe.domain.PpeMovementKind;
import com.renovar.canteiro.io.ppe.domain.PpeScope;
import com.renovar.canteiro.io.ppe.domain.PpeStockRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.renovar.canteiro.io.ppe.infrastructure.PpeSql.WAREHOUSE_IN_SCOPE;
import static com.renovar.canteiro.io.ppe.infrastructure.PpeSql.like;
import static com.renovar.canteiro.io.ppe.infrastructure.PpeSql.scoped;

@Repository
@RequiredArgsConstructor
class JdbcPpeStockRepository implements PpeStockRepository {
    private static final String STOCK = """
            FROM (SELECT m.lot_id, m.warehouse_id, m.cost_work_id, m.used, SUM(m.quantity) AS quantity
                  FROM ppe_stock_movement m WHERE m.company_id = :company GROUP BY m.lot_id, m.warehouse_id, m.cost_work_id, m.used) b
            JOIN ppe_lot l ON l.id = b.lot_id
            JOIN ppe_item_size s ON s.id = l.size_id
            JOIN ppe_item i ON i.id = s.item_id
            JOIN warehouse w ON w.id = b.warehouse_id
            LEFT JOIN obra o ON o.id = b.cost_work_id
            WHERE (CAST(:warehouse AS UUID) IS NULL OR w.id = :warehouse) AND (CAST(:item AS UUID) IS NULL OR i.id = :item)
              AND (:empty OR b.quantity > 0)
              AND (CAST(:search AS TEXT) IS NULL OR LOWER(i.name) LIKE :search OR LOWER(l.ca_number) LIKE :search
                   OR LOWER(l.lot_code) LIKE :search)
              AND """ + " " + WAREHOUSE_IN_SCOPE;
    private static final String MOVEMENTS = """
            FROM ppe_stock_movement m
            JOIN ppe_lot l ON l.id = m.lot_id
            JOIN ppe_item_size s ON s.id = l.size_id
            JOIN ppe_item i ON i.id = s.item_id
            JOIN warehouse w ON w.id = m.warehouse_id
            JOIN app_user a ON a.id = m.recorded_by
            WHERE m.company_id = :company AND (CAST(:warehouse AS UUID) IS NULL OR w.id = :warehouse)
              AND (CAST(:lot AS UUID) IS NULL OR l.id = :lot) AND """ + " " + WAREHOUSE_IN_SCOPE;

    private final JdbcClient jdbc;

    @Override
    public void lockOperation(UUID company, UUID operationId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))").param("key", "ppe:" + company + ":" + operationId)
                .query((row, index) -> 1).single();
    }

    @Override
    public Optional<String> operationHash(UUID company, UUID operationId) {
        return jdbc.sql("SELECT payload_hash FROM ppe_stock_operation WHERE company_id = :company AND operation_id = :operation")
                .param("company", company).param("operation", operationId).query(String.class).optional();
    }

    @Override
    public void saveOperation(UUID company, UUID operationId, String hash, Instant at) {
        jdbc.sql("""
                INSERT INTO ppe_stock_operation (company_id, operation_id, payload_hash, recorded_at)
                VALUES (:company, :operation, :hash, :at)
                """).param("company", company).param("operation", operationId).param("hash", hash)
                .param("at", at.atOffset(ZoneOffset.UTC)).update();
    }

    @Override
    public void insertLot(UUID company, Lot lot, Instant at) {
        jdbc.sql("""
                INSERT INTO ppe_lot (id, company_id, size_id, purchase_id, lot_code, ca_number, ca_expires_on,
                    manufacturer_expires_on, entered_on, quantity, items_amount, total_cost, created_at)
                VALUES (:id, :company, :size, :purchase, :code, :ca, :caExpires, :manufacturerExpires, :entered, :quantity,
                    :items, :total, :at)
                """).param("id", lot.id()).param("company", company).param("size", lot.sizeId()).param("purchase", lot.purchaseId())
                .param("code", lot.lotCode()).param("ca", lot.caNumber()).param("caExpires", lot.caExpiresOn())
                .param("manufacturerExpires", lot.manufacturerExpiresOn()).param("entered", lot.enteredOn())
                .param("quantity", lot.quantity()).param("items", lot.itemsAmount()).param("total", lot.totalCost())
                .param("at", at.atOffset(ZoneOffset.UTC)).update();
    }

    @Override
    public void insertMovement(UUID company, Movement movement) {
        jdbc.sql("""
                INSERT INTO ppe_stock_movement (id, company_id, operation_id, kind, warehouse_id, lot_id, cost_work_id, used, quantity,
                    occurred_on, reason, recorded_by, recorded_at)
                VALUES (:id, :company, :operation, :kind, :warehouse, :lot, :costWork, :used, :quantity, :occurred, :reason, :by, :at)
                """).param("id", movement.id()).param("company", company).param("operation", movement.operationId())
                .param("kind", movement.kind().name()).param("warehouse", movement.warehouseId()).param("lot", movement.lotId())
                .param("costWork", movement.costWorkId()).param("used", movement.used()).param("quantity", movement.quantity()).param("occurred", movement.occurredOn())
                .param("reason", movement.reason()).param("by", movement.recordedBy())
                .param("at", movement.recordedAt().atOffset(ZoneOffset.UTC)).update();
    }

    @Override
    public Optional<LotState> lockLot(UUID company, UUID lotId) {
        return jdbc.sql("""
                SELECT l.id, l.size_id, i.name AS item_name, l.purchase_id, p.cancelled_at IS NOT NULL AS cancelled, p.cost_work_id,
                    o.name AS cost_work_name, l.entered_on, l.ca_expires_on, l.manufacturer_expires_on
                FROM ppe_lot l JOIN ppe_item_size s ON s.id = l.size_id JOIN ppe_item i ON i.id = s.item_id
                LEFT JOIN ppe_purchase p ON p.id = l.purchase_id AND p.company_id = l.company_id
                LEFT JOIN obra o ON o.id = p.cost_work_id
                WHERE l.company_id = :company AND l.id = :id FOR UPDATE OF l
                """).param("company", company).param("id", lotId)
                .query((row, index) -> new LotState(row.getObject("id", UUID.class), row.getObject("size_id", UUID.class),
                        row.getString("item_name"), row.getObject("purchase_id", UUID.class), row.getBoolean("cancelled"),
                        row.getObject("cost_work_id", UUID.class), row.getString("cost_work_name"), row.getObject("entered_on", LocalDate.class),
                        row.getObject("ca_expires_on", LocalDate.class), row.getObject("manufacturer_expires_on", LocalDate.class))).optional();
    }

    @Override
    public int balance(UUID company, UUID lotId, UUID warehouseId, UUID costWorkId, boolean used) {
        return jdbc.sql("""
                SELECT COALESCE(SUM(quantity), 0) FROM ppe_stock_movement
                WHERE company_id = :company AND lot_id = :lot AND warehouse_id = :warehouse AND used = :used
                  AND cost_work_id IS NOT DISTINCT FROM CAST(:costWork AS UUID)
                """).param("company", company).param("lot", lotId).param("warehouse", warehouseId).param("costWork", costWorkId).param("used", used)
                .query(Integer.class).single();
    }

    @Override
    public Page<StockRow> stock(PpeScope scope, StockFilter filter, int page, int size) {
        var rows = filtered(scoped(jdbc, """
                SELECT b.lot_id, w.id AS warehouse_id, w.name AS warehouse_name, i.id AS item_id, i.name AS item_name, i.delivery_unit,
                    i.has_ca, s.label, l.lot_code, l.ca_number, l.ca_expires_on, l.manufacturer_expires_on, l.entered_on, l.purchase_id,
                    b.cost_work_id, o.name AS cost_work_name, b.used, b.quantity, l.quantity AS lot_quantity, l.total_cost
                """ + STOCK + """
                 ORDER BY LOWER(i.name), i.id, s.position, s.id, LOWER(w.name), w.id, l.entered_on, l.id, b.used, b.cost_work_id
                 LIMIT :size OFFSET :offset
                """, scope), filter).param("size", size).param("offset", (long) page * size)
                .query((row, index) -> new StockRow(row.getObject("lot_id", UUID.class), row.getObject("warehouse_id", UUID.class),
                        row.getString("warehouse_name"), row.getObject("item_id", UUID.class), row.getString("item_name"),
                        PpeDeliveryUnit.valueOf(row.getString("delivery_unit")), row.getBoolean("has_ca"), row.getString("label"),
                        row.getString("lot_code"), row.getString("ca_number"), row.getObject("ca_expires_on", LocalDate.class),
                        row.getObject("manufacturer_expires_on", LocalDate.class), row.getObject("entered_on", LocalDate.class),
                        row.getObject("purchase_id", UUID.class), row.getObject("cost_work_id", UUID.class), row.getString("cost_work_name"),
                        row.getBoolean("used"), row.getInt("quantity"), row.getInt("lot_quantity"), row.getBigDecimal("total_cost"))).list();
        long total = filtered(scoped(jdbc, "SELECT COUNT(*) " + STOCK, scope), filter).query(Long.class).single();
        return new PageImpl<>(rows, PageRequest.of(page, size), total);
    }

    @Override
    public Page<MovementRow> movements(PpeScope scope, UUID warehouseId, UUID lotId, int page, int size) {
        var rows = scoped(jdbc, """
                SELECT m.id, m.kind, w.name AS warehouse_name, i.name AS item_name, s.label, l.lot_code, l.ca_number, m.used, m.quantity,
                    m.occurred_on, m.reason, a.display_name, m.recorded_at
                """ + MOVEMENTS + " ORDER BY m.recorded_at DESC, m.id LIMIT :size OFFSET :offset", scope)
                .param("warehouse", warehouseId).param("lot", lotId).param("size", size).param("offset", (long) page * size)
                .query((row, index) -> new MovementRow(row.getObject("id", UUID.class), PpeMovementKind.valueOf(row.getString("kind")),
                        row.getString("warehouse_name"), row.getString("item_name"), row.getString("label"), row.getString("lot_code"),
                        row.getString("ca_number"), row.getBoolean("used"), row.getInt("quantity"), row.getObject("occurred_on", LocalDate.class),
                        row.getString("reason"), row.getString("display_name"),
                        row.getObject("recorded_at", OffsetDateTime.class).toInstant())).list();
        long total = scoped(jdbc, "SELECT COUNT(*) " + MOVEMENTS, scope).param("warehouse", warehouseId).param("lot", lotId)
                .query(Long.class).single();
        return new PageImpl<>(rows, PageRequest.of(page, size), total);
    }

    @Override
    public List<LowStockRow> belowMinimum(PpeScope scope) {
        return scoped(jdbc, """
                SELECT w.id AS warehouse_id, w.name AS warehouse_name, i.id AS item_id, i.name AS item_name, n.minimum_quantity,
                    COALESCE(b.quantity, 0) AS quantity
                FROM ppe_minimum_stock n
                JOIN warehouse w ON w.id = n.warehouse_id AND w.active
                JOIN ppe_item i ON i.id = n.item_id AND i.active
                LEFT JOIN (SELECT m.warehouse_id, s.item_id, SUM(m.quantity) AS quantity FROM ppe_stock_movement m
                           JOIN ppe_lot l ON l.id = m.lot_id JOIN ppe_item_size s ON s.id = l.size_id
                           WHERE m.company_id = :company GROUP BY m.warehouse_id, s.item_id) b
                    ON b.warehouse_id = n.warehouse_id AND b.item_id = n.item_id
                WHERE n.company_id = :company AND COALESCE(b.quantity, 0) < n.minimum_quantity AND """ + " " + WAREHOUSE_IN_SCOPE + """
                 ORDER BY LOWER(i.name), i.id, LOWER(w.name), w.id LIMIT 200
                """, scope)
                .query((row, index) -> new LowStockRow(row.getObject("warehouse_id", UUID.class), row.getString("warehouse_name"),
                        row.getObject("item_id", UUID.class), row.getString("item_name"), row.getInt("quantity"),
                        row.getInt("minimum_quantity"))).list();
    }

    private static JdbcClient.StatementSpec filtered(JdbcClient.StatementSpec query, StockFilter filter) {
        return query.param("warehouse", filter.warehouseId()).param("item", filter.itemId()).param("empty", filter.includeEmpty())
                .param("search", like(filter.search()));
    }
}
