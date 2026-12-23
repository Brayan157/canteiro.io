package com.renovar.canteiro.io.ppe.infrastructure;

import com.renovar.canteiro.io.ppe.domain.PpeDeliveryUnit;
import com.renovar.canteiro.io.ppe.domain.PpeHandoverRepository;
import com.renovar.canteiro.io.ppe.domain.PpePersonType;
import com.renovar.canteiro.io.ppe.domain.PpeReturnDestination;
import com.renovar.canteiro.io.ppe.domain.PpeReturnReason;
import com.renovar.canteiro.io.ppe.domain.PpeReturnResolution;
import com.renovar.canteiro.io.ppe.domain.PpeScope;
import com.renovar.canteiro.io.ppe.domain.PpeSignatureMethod;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.renovar.canteiro.io.ppe.infrastructure.PpeSql.WAREHOUSE_IN_SCOPE;
import static com.renovar.canteiro.io.ppe.infrastructure.PpeSql.scoped;

@Repository
@RequiredArgsConstructor
class JdbcPpeHandoverRepository implements PpeHandoverRepository {
    /** Quanto do item (alias i) já saiu das mãos da pessoa, sem contar atos cancelados. */
    static final String RETURNED = "(SELECT COALESCE(SUM(rr.quantity), 0) FROM ppe_handover_return rr JOIN ppe_handover rh ON rh.id = rr.handover_id"
            + " WHERE rr.company_id = i.company_id AND rr.item_id = i.id AND rh.cancelled_at IS NULL)";
    private static final String HANDOVERS = """
            SELECT h.id, h.employee_id, h.external_person_id, h.previous, h.warehouse_id, w.name AS warehouse_name, h.work_id, o.name AS work_name,
                h.occurred_on, a.display_name, h.recorded_at, h.cancelled_at, h.cancel_reason, s.method, s.content_type, s.collected_at
            FROM ppe_handover h JOIN app_user a ON a.id = h.recorded_by
            LEFT JOIN warehouse w ON w.id = h.warehouse_id
            LEFT JOIN obra o ON o.id = h.work_id
            LEFT JOIN LATERAL (SELECT g.method, g.content_type, g.collected_at FROM ppe_signature g WHERE g.handover_id = h.id
                ORDER BY g.sequence DESC LIMIT 1) s ON TRUE
            WHERE h.company_id = :company
            """;
    private static final String OF_PERSON = " AND (CASE :type WHEN 'EMPLOYEE' THEN h.employee_id ELSE h.external_person_id END) = :person";
    private static final String ITEMS = """
            SELECT i.id, i.handover_id, h.occurred_on, h.cancelled_at IS NOT NULL AS cancelled, h.employee_id, h.external_person_id, i.size_id,
                p.name AS item_name, s.label, p.delivery_unit, p.has_ca, p.must_return, p.replacement_days, i.lot_id, i.cost_work_id, i.used,
                i.quantity, COALESCE(l.lot_code, i.lot_code) AS lot_code, COALESCE(l.ca_number, i.ca_number) AS ca_number,
                COALESCE(l.ca_expires_on, i.ca_expires_on) AS ca_expires_on,
                COALESCE(l.manufacturer_expires_on, i.manufacturer_expires_on) AS manufacturer_expires_on,
            """ + " i.quantity - " + RETURNED + " AS held " + """
            FROM ppe_handover_item i JOIN ppe_handover h ON h.id = i.handover_id
            JOIN ppe_item_size s ON s.id = i.size_id JOIN ppe_item p ON p.id = s.item_id
            LEFT JOIN ppe_lot l ON l.id = i.lot_id
            WHERE i.company_id = :company
            """;
    private static final String RETURNS = """
            SELECT r.id, r.handover_id, h.occurred_on, h.cancelled_at IS NOT NULL AS cancelled, r.item_id, p.name AS item_name, s.label, p.delivery_unit,
                r.quantity, r.reason, r.destination, r.note, r.resolution, r.restocked_lot_id, h.warehouse_id
            FROM ppe_handover_return r JOIN ppe_handover h ON h.id = r.handover_id
            JOIN ppe_handover_item i ON i.id = r.item_id
            JOIN ppe_item_size s ON s.id = i.size_id JOIN ppe_item p ON p.id = s.item_id
            WHERE r.company_id = :company
            """;
    private static final String WAITING = """
            FROM ppe_handover_return r JOIN ppe_handover h ON h.id = r.handover_id AND h.cancelled_at IS NULL
            JOIN warehouse w ON w.id = h.warehouse_id
            JOIN ppe_handover_item i ON i.id = r.item_id
            JOIN ppe_item_size s ON s.id = i.size_id JOIN ppe_item p ON p.id = s.item_id
            LEFT JOIN employee e ON e.id = h.employee_id
            LEFT JOIN ppe_external_person x ON x.id = h.external_person_id
            WHERE r.company_id = :company AND r.destination = 'RETURNED' AND r.resolution IS NULL AND """ + " " + WAREHOUSE_IN_SCOPE;

    private final JdbcClient jdbc;

    @Override
    public void insert(UUID company, NewHandover handover) {
        boolean employee = handover.personType() == PpePersonType.EMPLOYEE;
        jdbc.sql("""
                INSERT INTO ppe_handover (id, company_id, operation_id, employee_id, external_person_id, previous, warehouse_id, work_id,
                    occurred_on, recorded_by, recorded_at)
                VALUES (:id, :company, :operation, :employee, :external, :previous, :warehouse, :work, :occurred, :by, :at)
                """).param("id", handover.id()).param("company", company).param("operation", handover.operationId())
                .param("employee", employee ? handover.personId() : null).param("external", employee ? null : handover.personId())
                .param("previous", handover.previous()).param("warehouse", handover.warehouseId()).param("work", handover.workId())
                .param("occurred", handover.occurredOn()).param("by", handover.recordedBy())
                .param("at", handover.recordedAt().atOffset(ZoneOffset.UTC)).update();
    }

    @Override
    public void insertItem(UUID company, UUID handoverId, int position, NewItem item) {
        jdbc.sql("""
                INSERT INTO ppe_handover_item (id, company_id, handover_id, position, size_id, lot_id, cost_work_id, used, quantity, lot_code,
                    ca_number, ca_expires_on, manufacturer_expires_on)
                VALUES (:id, :company, :handover, :position, :size, :lot, :costWork, :used, :quantity, :code, :ca, :caExpires, :manufacturerExpires)
                """).param("id", item.id()).param("company", company).param("handover", handoverId).param("position", position)
                .param("size", item.sizeId()).param("lot", item.lotId()).param("costWork", item.costWorkId()).param("used", item.used())
                .param("quantity", item.quantity()).param("code", item.lotCode()).param("ca", item.caNumber())
                .param("caExpires", item.caExpiresOn()).param("manufacturerExpires", item.manufacturerExpiresOn()).update();
    }

    @Override
    public void insertReturn(UUID company, UUID handoverId, NewReturn returned) {
        jdbc.sql("""
                INSERT INTO ppe_handover_return (id, company_id, handover_id, item_id, quantity, reason, destination, note)
                VALUES (:id, :company, :handover, :item, :quantity, :reason, :destination, :note)
                """).param("id", returned.id()).param("company", company).param("handover", handoverId).param("item", returned.itemId())
                .param("quantity", returned.quantity()).param("reason", returned.reason().name())
                .param("destination", returned.destination().name()).param("note", returned.note()).update();
    }

    @Override
    public Optional<UUID> byOperation(UUID company, UUID operationId) {
        return jdbc.sql("SELECT id FROM ppe_handover WHERE company_id = :company AND operation_id = :operation")
                .param("company", company).param("operation", operationId).query(UUID.class).optional();
    }

    @Override
    public Optional<Handover> handover(UUID company, UUID id) {
        return jdbc.sql(HANDOVERS + " AND h.id = :id").param("company", company).param("id", id).query(HANDOVER).optional();
    }

    @Override
    public void lockHandover(UUID company, UUID id) {
        jdbc.sql("SELECT id FROM ppe_handover WHERE company_id = :company AND id = :id FOR UPDATE")
                .param("company", company).param("id", id).query(UUID.class).optional();
    }

    @Override
    public void cancel(UUID company, UUID id, UUID by, Instant at, String reason) {
        jdbc.sql("UPDATE ppe_handover SET cancelled_at = :at, cancelled_by = :by, cancel_reason = :reason WHERE company_id = :company AND id = :id")
                .param("at", at.atOffset(ZoneOffset.UTC)).param("by", by).param("reason", reason).param("company", company).param("id", id).update();
    }

    @Override
    public Page<Handover> handovers(UUID company, PpePersonType type, UUID personId, int page, int size) {
        var rows = jdbc.sql(HANDOVERS + OF_PERSON + " ORDER BY h.occurred_on DESC, h.recorded_at DESC, h.id LIMIT :size OFFSET :offset")
                .param("company", company).param("type", type.name()).param("person", personId)
                .param("size", size).param("offset", (long) page * size).query(HANDOVER).list();
        long total = jdbc.sql("SELECT COUNT(*) FROM ppe_handover h WHERE h.company_id = :company" + OF_PERSON)
                .param("company", company).param("type", type.name()).param("person", personId).query(Long.class).single();
        return new PageImpl<>(rows, PageRequest.of(page, size), total);
    }

    @Override
    public List<Handover> forSheet(UUID company, PpePersonType type, UUID personId, LocalDate from, LocalDate through) {
        return jdbc.sql(HANDOVERS + OF_PERSON + """
                 AND h.cancelled_at IS NULL AND (CAST(:from AS DATE) IS NULL OR h.occurred_on BETWEEN :from AND :through
                    OR EXISTS (SELECT 1 FROM ppe_handover_item i JOIN ppe_handover_return r ON r.item_id = i.id
                        JOIN ppe_handover rh ON rh.id = r.handover_id AND rh.cancelled_at IS NULL
                        WHERE i.handover_id = h.id AND rh.occurred_on BETWEEN :from AND :through))
                ORDER BY h.occurred_on, h.recorded_at, h.id
                """).param("company", company).param("type", type.name()).param("person", personId)
                .param("from", from).param("through", through).query(HANDOVER).list();
    }

    @Override
    public List<Item> lockItems(UUID company, Collection<UUID> itemIds) {
        if (itemIds.isEmpty()) return List.of();
        jdbc.sql("SELECT id FROM ppe_handover_item WHERE company_id = :company AND id IN (:ids) ORDER BY id FOR UPDATE")
                .param("company", company).param("ids", itemIds).query(UUID.class).list();
        return jdbc.sql(ITEMS + " AND i.id IN (:ids) ORDER BY i.id").param("company", company).param("ids", itemIds).query(ITEM).list();
    }

    @Override
    public List<Item> itemsOf(UUID company, Collection<UUID> handoverIds) {
        if (handoverIds.isEmpty()) return List.of();
        return jdbc.sql(ITEMS + " AND i.handover_id IN (:ids) ORDER BY i.handover_id, i.position").param("company", company)
                .param("ids", handoverIds).query(ITEM).list();
    }

    @Override
    public List<Item> held(UUID company, PpePersonType type, UUID personId) {
        return jdbc.sql(ITEMS + OF_PERSON + " AND h.cancelled_at IS NULL AND i.quantity > " + RETURNED
                + " ORDER BY LOWER(p.name), h.occurred_on, i.id").param("company", company).param("type", type.name())
                .param("person", personId).query(ITEM).list();
    }

    @Override
    public List<Return> returnsOf(UUID company, Collection<UUID> itemIds, Collection<UUID> handoverIds) {
        if (itemIds.isEmpty() && handoverIds.isEmpty()) return List.of();
        var none = List.of(new UUID(0, 0));
        return jdbc.sql(RETURNS + " AND ((r.item_id IN (:items) AND h.cancelled_at IS NULL) OR r.handover_id IN (:handovers))"
                        + " ORDER BY h.occurred_on, h.recorded_at, r.id").param("company", company)
                .param("items", itemIds.isEmpty() ? none : itemIds).param("handovers", handoverIds.isEmpty() ? none : handoverIds)
                .query(RETURN).list();
    }

    @Override
    public Optional<Return> returned(UUID company, UUID returnId) {
        return jdbc.sql(RETURNS + " AND r.id = :id").param("company", company).param("id", returnId).query(RETURN).optional();
    }

    @Override
    public Page<WaitingReturn> awaitingCleaning(PpeScope scope, int page, int size) {
        var rows = scoped(jdbc, """
                SELECT r.id, COALESCE(e.full_name, x.name) AS person_name, p.name AS item_name, s.label, p.delivery_unit, r.quantity, h.occurred_on,
                    w.name AS warehouse_name, r.note
                """ + WAITING + " ORDER BY h.occurred_on, h.recorded_at, r.id LIMIT :size OFFSET :offset", scope)
                .param("size", size).param("offset", (long) page * size)
                .query((row, index) -> new WaitingReturn(uuid(row, "id"), row.getString("person_name"), row.getString("item_name"), row.getString("label"),
                        PpeDeliveryUnit.valueOf(row.getString("delivery_unit")), row.getInt("quantity"), date(row, "occurred_on"),
                        row.getString("warehouse_name"), row.getString("note"))).list();
        long total = scoped(jdbc, "SELECT COUNT(*) " + WAITING, scope).query(Long.class).single();
        return new PageImpl<>(rows, PageRequest.of(page, size), total);
    }

    @Override
    public void resolve(UUID company, UUID returnId, PpeReturnResolution resolution, UUID lotId, UUID by, Instant at) {
        jdbc.sql("""
                UPDATE ppe_handover_return SET resolution = :resolution, restocked_lot_id = :lot, resolved_by = :by, resolved_at = :at
                WHERE company_id = :company AND id = :id
                """).param("resolution", resolution.name()).param("lot", lotId).param("by", by).param("at", at.atOffset(ZoneOffset.UTC))
                .param("company", company).param("id", returnId).update();
    }

    @Override
    public Optional<Signature> signature(UUID company, UUID handoverId) {
        return jdbc.sql("""
                SELECT id, sequence, method, content_type, size_bytes, sha256, encrypted, collected_at FROM ppe_signature
                WHERE company_id = :company AND handover_id = :handover ORDER BY sequence DESC LIMIT 1
                """).param("company", company).param("handover", handoverId)
                .query((row, index) -> new Signature(uuid(row, "id"), row.getInt("sequence"), PpeSignatureMethod.valueOf(row.getString("method")),
                        row.getString("content_type"), row.getInt("size_bytes"), row.getString("sha256"), row.getBoolean("encrypted"),
                        instant(row, "collected_at"))).optional();
    }

    @Override
    public void insertSignature(UUID company, UUID handoverId, Signature signature, UUID by) {
        jdbc.sql("""
                INSERT INTO ppe_signature (id, company_id, handover_id, sequence, method, content_type, size_bytes, sha256, encrypted,
                    collected_by, collected_at)
                VALUES (:id, :company, :handover, :sequence, :method, :type, :size, :sha, :encrypted, :by, :at)
                """).param("id", signature.id()).param("company", company).param("handover", handoverId).param("sequence", signature.sequence())
                .param("method", signature.method().name()).param("type", signature.contentType()).param("size", signature.sizeBytes())
                .param("sha", signature.sha256()).param("encrypted", signature.encrypted()).param("by", by)
                .param("at", signature.collectedAt().atOffset(ZoneOffset.UTC)).update();
    }

    private static final RowMapper<Handover> HANDOVER = (row, index) -> new Handover(uuid(row, "id"), type(row), person(row), row.getBoolean("previous"),
            uuid(row, "warehouse_id"), row.getString("warehouse_name"), uuid(row, "work_id"), row.getString("work_name"), date(row, "occurred_on"),
            row.getString("display_name"), instant(row, "recorded_at"), instant(row, "cancelled_at"), row.getString("cancel_reason"),
            row.getString("method") == null ? null : PpeSignatureMethod.valueOf(row.getString("method")), row.getString("content_type"),
            instant(row, "collected_at"));

    private static final RowMapper<Item> ITEM = (row, index) -> new Item(uuid(row, "id"), uuid(row, "handover_id"), date(row, "occurred_on"),
            row.getBoolean("cancelled"), type(row), person(row), uuid(row, "size_id"), row.getString("item_name"), row.getString("label"),
            PpeDeliveryUnit.valueOf(row.getString("delivery_unit")), row.getBoolean("has_ca"), row.getBoolean("must_return"),
            row.getObject("replacement_days", Integer.class), uuid(row, "lot_id"), uuid(row, "cost_work_id"), row.getBoolean("used"),
            row.getInt("quantity"), row.getInt("held"), row.getString("lot_code"), row.getString("ca_number"), date(row, "ca_expires_on"),
            date(row, "manufacturer_expires_on"));

    private static final RowMapper<Return> RETURN = (row, index) -> new Return(uuid(row, "id"), uuid(row, "handover_id"), date(row, "occurred_on"),
            row.getBoolean("cancelled"), uuid(row, "item_id"), row.getString("item_name"), row.getString("label"),
            PpeDeliveryUnit.valueOf(row.getString("delivery_unit")), row.getInt("quantity"), PpeReturnReason.valueOf(row.getString("reason")),
            PpeReturnDestination.valueOf(row.getString("destination")), row.getString("note"),
            row.getString("resolution") == null ? null : PpeReturnResolution.valueOf(row.getString("resolution")), uuid(row, "restocked_lot_id"),
            uuid(row, "warehouse_id"));

    private static UUID uuid(ResultSet row, String column) throws SQLException { return row.getObject(column, UUID.class); }

    private static LocalDate date(ResultSet row, String column) throws SQLException { return row.getObject(column, LocalDate.class); }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        var value = row.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static PpePersonType type(ResultSet row) throws SQLException {
        return uuid(row, "employee_id") == null ? PpePersonType.EXTERNAL : PpePersonType.EMPLOYEE;
    }

    private static UUID person(ResultSet row) throws SQLException {
        UUID employee = uuid(row, "employee_id");
        return employee == null ? uuid(row, "external_person_id") : employee;
    }
}
