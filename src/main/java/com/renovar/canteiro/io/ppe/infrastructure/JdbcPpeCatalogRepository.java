package com.renovar.canteiro.io.ppe.infrastructure;

import com.renovar.canteiro.io.ppe.domain.PpeCatalogRepository;
import com.renovar.canteiro.io.ppe.domain.PpeDeliveryUnit;
import com.renovar.canteiro.io.ppe.domain.PpeItem;
import com.renovar.canteiro.io.ppe.domain.PpeKind;
import com.renovar.canteiro.io.ppe.domain.PpeScope;
import com.renovar.canteiro.io.ppe.domain.Warehouse;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.renovar.canteiro.io.ppe.infrastructure.PpeSql.GRANTED_WORKS;
import static com.renovar.canteiro.io.ppe.infrastructure.PpeSql.WAREHOUSE_IN_SCOPE;
import static com.renovar.canteiro.io.ppe.infrastructure.PpeSql.like;
import static com.renovar.canteiro.io.ppe.infrastructure.PpeSql.scoped;

@Repository
@RequiredArgsConstructor
class JdbcPpeCatalogRepository implements PpeCatalogRepository {
    private static final RowMapper<Warehouse> WAREHOUSE = (row, index) -> new Warehouse(row.getObject("id", UUID.class),
            row.getString("name"), row.getObject("work_id", UUID.class), row.getString("work_name"),
            row.getBoolean("active"), row.getLong("version"));
    private static final RowMapper<Option> OPTION = (row, index) -> new Option(row.getObject("id", UUID.class), row.getString("name"));
    private static final String WAREHOUSES = """
            SELECT w.id, w.name, w.work_id, o.name AS work_name, w.active, w.version
            FROM warehouse w LEFT JOIN obra o ON o.id = w.work_id AND o.company_id = w.company_id
            WHERE w.company_id = :company AND """ + " " + WAREHOUSE_IN_SCOPE;
    private static final String ITEMS = """
            SELECT id, name, kind, delivery_unit, has_ca, must_return, replacement_days, active, version
            FROM ppe_item i WHERE company_id = :company
            """;

    private final JdbcClient jdbc;

    @Override
    public List<Warehouse> warehouses(PpeScope scope) {
        return scoped(jdbc, WAREHOUSES + " ORDER BY w.active DESC, LOWER(w.name), w.id", scope).query(WAREHOUSE).list();
    }

    @Override
    public Optional<Warehouse> warehouse(PpeScope scope, UUID id) {
        return scoped(jdbc, WAREHOUSES + " AND w.id = :id", scope).param("id", id).query(WAREHOUSE).optional();
    }

    @Override
    public boolean warehouseNameTaken(UUID company, String name, UUID except) {
        return nameTaken("warehouse", company, name, except);
    }

    @Override
    public void insertWarehouse(UUID company, Warehouse warehouse, Instant at) {
        jdbc.sql("""
                INSERT INTO warehouse (id, company_id, name, work_id, active, created_at)
                VALUES (:id, :company, :name, :work, TRUE, :at)
                """).param("id", warehouse.id()).param("company", company).param("name", warehouse.name())
                .param("work", warehouse.workId()).param("at", at.atOffset(ZoneOffset.UTC)).update();
    }

    @Override
    public boolean updateWarehouse(UUID company, Warehouse warehouse) {
        return jdbc.sql("""
                UPDATE warehouse SET name = :name, work_id = :work, active = :active, version = version + 1
                WHERE company_id = :company AND id = :id AND version = :version
                """).param("name", warehouse.name()).param("work", warehouse.workId()).param("active", warehouse.active())
                .param("company", company).param("id", warehouse.id()).param("version", warehouse.version()).update() == 1;
    }

    @Override
    public void lockWarehouse(UUID company, UUID id, boolean forChange) {
        lockRow("warehouse", company, id, forChange);
    }

    @Override
    public boolean warehouseHasMovements(UUID company, UUID id) {
        return exists("SELECT EXISTS (SELECT 1 FROM ppe_stock_movement WHERE company_id = :company AND warehouse_id = :id)", company, id);
    }

    @Override
    public boolean warehouseHasBalance(UUID company, UUID id) {
        return exists("""
                SELECT EXISTS (SELECT 1 FROM ppe_stock_movement WHERE company_id = :company AND warehouse_id = :id
                    GROUP BY lot_id, cost_work_id HAVING SUM(quantity) > 0)
                """, company, id);
    }

    @Override
    public Page<PpeItem> items(UUID company, String search, Boolean active, int page, int size) {
        String filter = """
                 AND (CAST(:search AS TEXT) IS NULL OR LOWER(i.name) LIKE :search)
                 AND (CAST(:active AS BOOLEAN) IS NULL OR i.active = :active)
                """;
        var items = jdbc.sql(ITEMS + filter + " ORDER BY LOWER(name), id LIMIT :size OFFSET :offset")
                .param("company", company).param("search", like(search)).param("active", active)
                .param("size", size).param("offset", (long) page * size).query(itemMapper()).list();
        long total = jdbc.sql("SELECT COUNT(*) FROM ppe_item i WHERE company_id = :company" + filter)
                .param("company", company).param("search", like(search)).param("active", active).query(Long.class).single();
        return new PageImpl<>(withDetails(company, items), PageRequest.of(page, size), total);
    }

    @Override
    public Optional<PpeItem> item(UUID company, UUID id) {
        return withDetails(company, jdbc.sql(ITEMS + " AND id = :id").param("company", company).param("id", id)
                .query(itemMapper()).list()).stream().findFirst();
    }

    @Override
    public Optional<PpeItem> itemBySize(UUID company, UUID sizeId) {
        return jdbc.sql("SELECT item_id FROM ppe_item_size WHERE company_id = :company AND id = :id")
                .param("company", company).param("id", sizeId).query(UUID.class).optional().flatMap(id -> item(company, id));
    }

    @Override
    public boolean itemNameTaken(UUID company, String name, UUID except) {
        return nameTaken("ppe_item", company, name, except);
    }

    @Override
    public void insertItem(UUID company, PpeItem item, Instant at) {
        jdbc.sql("""
                INSERT INTO ppe_item (id, company_id, name, kind, delivery_unit, has_ca, must_return, replacement_days, active, created_at)
                VALUES (:id, :company, :name, :kind, :unit, :hasCa, :mustReturn, :days, TRUE, :at)
                """).param("id", item.id()).param("company", company).param("name", item.name()).param("kind", item.kind().name())
                .param("unit", item.deliveryUnit().name()).param("hasCa", item.hasCa()).param("mustReturn", item.mustReturn())
                .param("days", item.replacementDays()).param("at", at.atOffset(ZoneOffset.UTC)).update();
    }

    @Override
    public boolean updateItem(UUID company, PpeItem item) {
        return jdbc.sql("""
                UPDATE ppe_item SET name = :name, kind = :kind, delivery_unit = :unit, has_ca = :hasCa, must_return = :mustReturn,
                    replacement_days = :days, active = :active, version = version + 1
                WHERE company_id = :company AND id = :id AND version = :version
                """).param("name", item.name()).param("kind", item.kind().name()).param("unit", item.deliveryUnit().name())
                .param("hasCa", item.hasCa()).param("mustReturn", item.mustReturn()).param("days", item.replacementDays())
                .param("active", item.active()).param("company", company).param("id", item.id()).param("version", item.version())
                .update() == 1;
    }

    @Override
    public void saveSize(UUID company, UUID itemId, PpeItem.Size size, int position) {
        jdbc.sql("""
                INSERT INTO ppe_item_size (id, company_id, item_id, label, position, active)
                VALUES (:id, :company, :item, :label, :position, :active)
                ON CONFLICT (id) DO UPDATE SET label = EXCLUDED.label, position = EXCLUDED.position, active = EXCLUDED.active
                WHERE ppe_item_size.company_id = EXCLUDED.company_id AND ppe_item_size.item_id = EXCLUDED.item_id
                """).param("id", size.id()).param("company", company).param("item", itemId).param("label", size.label())
                .param("position", position).param("active", size.active()).update();
    }

    @Override
    public void lockItem(UUID company, UUID id, boolean forChange) {
        lockRow("ppe_item", company, id, forChange);
    }

    @Override
    public boolean itemHasLots(UUID company, UUID itemId) {
        return exists("""
                SELECT EXISTS (SELECT 1 FROM ppe_lot l JOIN ppe_item_size s ON s.id = l.size_id AND s.company_id = l.company_id
                    WHERE l.company_id = :company AND s.item_id = :id)
                """, company, itemId);
    }

    @Override
    public boolean sizeHasBalance(UUID company, UUID sizeId) {
        return exists("""
                SELECT EXISTS (SELECT 1 FROM ppe_stock_movement m JOIN ppe_lot l ON l.id = m.lot_id AND l.company_id = m.company_id
                    WHERE m.company_id = :company AND l.size_id = :id
                    GROUP BY m.lot_id, m.warehouse_id, m.cost_work_id HAVING SUM(m.quantity) > 0)
                """, company, sizeId);
    }

    @Override
    public void setMinimum(UUID company, UUID warehouseId, UUID itemId, Integer quantity) {
        if (quantity == null) {
            jdbc.sql("DELETE FROM ppe_minimum_stock WHERE company_id = :company AND warehouse_id = :warehouse AND item_id = :item")
                    .param("company", company).param("warehouse", warehouseId).param("item", itemId).update();
            return;
        }
        jdbc.sql("""
                INSERT INTO ppe_minimum_stock (company_id, warehouse_id, item_id, minimum_quantity)
                VALUES (:company, :warehouse, :item, :quantity)
                ON CONFLICT (company_id, warehouse_id, item_id) DO UPDATE SET minimum_quantity = EXCLUDED.minimum_quantity
                """).param("company", company).param("warehouse", warehouseId).param("item", itemId).param("quantity", quantity).update();
    }

    @Override
    public List<Option> works(PpeScope scope) {
        return scoped(jdbc, "SELECT o.id, o.name FROM obra o WHERE o.company_id = :company AND (:all OR o.id IN " + GRANTED_WORKS
                + ") AND o.status NOT IN ('CANCELLED') ORDER BY LOWER(o.name), o.id", scope).query(OPTION).list();
    }

    @Override
    public boolean workReachable(PpeScope scope, UUID workId) {
        return scoped(jdbc, "SELECT EXISTS (SELECT 1 FROM obra o WHERE o.company_id = :company AND o.id = :id AND (:all OR o.id IN "
                + GRANTED_WORKS + "))", scope).param("id", workId).query(Boolean.class).single();
    }

    @Override
    public List<Option> suppliers(UUID company, String search, int limit) {
        return jdbc.sql("""
                SELECT id, name FROM supplier WHERE company_id = :company AND active
                    AND (CAST(:search AS TEXT) IS NULL OR LOWER(name) LIKE :search) ORDER BY LOWER(name), id LIMIT :limit
                """).param("company", company).param("search", like(search)).param("limit", limit).query(OPTION).list();
    }

    @Override
    public Optional<Boolean> lockSupplier(UUID company, UUID supplierId) {
        return jdbc.sql("SELECT active FROM supplier WHERE company_id = :company AND id = :id FOR SHARE")
                .param("company", company).param("id", supplierId).query(Boolean.class).optional();
    }

    @Override
    public Optional<Photo> photo(UUID company, UUID itemId) {
        return jdbc.sql("SELECT file_id, content_type, size_bytes, sha256 FROM ppe_item_photo WHERE company_id = :company AND item_id = :item")
                .param("company", company).param("item", itemId)
                .query((row, index) -> new Photo(row.getObject("file_id", UUID.class), row.getString("content_type"), row.getInt("size_bytes"),
                        row.getString("sha256"))).optional();
    }

    @Override
    public void savePhoto(UUID company, UUID itemId, Photo photo, UUID by, Instant at) {
        jdbc.sql("""
                INSERT INTO ppe_item_photo (item_id, company_id, file_id, content_type, size_bytes, sha256, uploaded_by, uploaded_at)
                VALUES (:item, :company, :file, :type, :size, :sha, :by, :at)
                ON CONFLICT (item_id) DO UPDATE SET file_id = EXCLUDED.file_id, content_type = EXCLUDED.content_type,
                    size_bytes = EXCLUDED.size_bytes, sha256 = EXCLUDED.sha256, uploaded_by = EXCLUDED.uploaded_by, uploaded_at = EXCLUDED.uploaded_at
                WHERE ppe_item_photo.company_id = EXCLUDED.company_id
                """).param("item", itemId).param("company", company).param("file", photo.fileId()).param("type", photo.contentType())
                .param("size", photo.sizeBytes()).param("sha", photo.sha256()).param("by", by).param("at", at.atOffset(ZoneOffset.UTC)).update();
    }

    @Override
    public void deletePhoto(UUID company, UUID itemId) {
        jdbc.sql("DELETE FROM ppe_item_photo WHERE company_id = :company AND item_id = :item").param("company", company).param("item", itemId).update();
    }

    private List<PpeItem> withDetails(UUID company, List<PpeItem> items) {
        if (items.isEmpty()) return items;
        var ids = items.stream().map(PpeItem::id).toList();
        Map<UUID, List<PpeItem.Size>> sizes = jdbc.sql("""
                SELECT item_id, id, label, active FROM ppe_item_size WHERE company_id = :company AND item_id IN (:ids)
                ORDER BY position, id
                """).param("company", company).param("ids", ids)
                .query((row, index) -> Map.entry(row.getObject("item_id", UUID.class),
                        new PpeItem.Size(row.getObject("id", UUID.class), row.getString("label"), row.getBoolean("active"))))
                .list().stream().collect(Collectors.groupingBy(Map.Entry::getKey, Collectors.mapping(Map.Entry::getValue, Collectors.toList())));
        Map<UUID, List<PpeItem.Minimum>> minimums = jdbc.sql("""
                SELECT item_id, warehouse_id, minimum_quantity FROM ppe_minimum_stock WHERE company_id = :company AND item_id IN (:ids)
                ORDER BY warehouse_id
                """).param("company", company).param("ids", ids)
                .query((row, index) -> Map.entry(row.getObject("item_id", UUID.class),
                        new PpeItem.Minimum(row.getObject("warehouse_id", UUID.class), row.getInt("minimum_quantity"))))
                .list().stream().collect(Collectors.groupingBy(Map.Entry::getKey, Collectors.mapping(Map.Entry::getValue, Collectors.toList())));
        Map<UUID, UUID> photos = jdbc.sql("SELECT item_id, file_id FROM ppe_item_photo WHERE company_id = :company AND item_id IN (:ids)")
                .param("company", company).param("ids", ids)
                .query((row, index) -> Map.entry(row.getObject("item_id", UUID.class), row.getObject("file_id", UUID.class)))
                .list().stream().collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
        return items.stream().map(item -> new PpeItem(item.id(), item.name(), item.kind(), item.deliveryUnit(), item.hasCa(),
                item.mustReturn(), item.replacementDays(), item.active(), item.version(),
                sizes.getOrDefault(item.id(), List.of()), minimums.getOrDefault(item.id(), List.of()), photos.get(item.id()))).toList();
    }

    private static RowMapper<PpeItem> itemMapper() {
        return (row, index) -> new PpeItem(row.getObject("id", UUID.class), row.getString("name"), PpeKind.valueOf(row.getString("kind")),
                PpeDeliveryUnit.valueOf(row.getString("delivery_unit")), row.getBoolean("has_ca"), row.getBoolean("must_return"),
                row.getObject("replacement_days", Integer.class), row.getBoolean("active"), row.getLong("version"), List.of(), List.of());
    }

    private boolean nameTaken(String table, UUID company, String name, UUID except) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM " + table + " WHERE company_id = :company AND LOWER(BTRIM(name)) = LOWER(BTRIM(:name))"
                        + " AND (CAST(:except AS UUID) IS NULL OR id <> :except))")
                .param("company", company).param("name", name).param("except", except).query(Boolean.class).single();
    }

    private void lockRow(String table, UUID company, UUID id, boolean forChange) {
        jdbc.sql("SELECT id FROM " + table + " WHERE company_id = :company AND id = :id FOR " + (forChange ? "UPDATE" : "SHARE"))
                .param("company", company).param("id", id).query(UUID.class).optional();
    }

    private boolean exists(String sql, UUID company, UUID id) {
        return jdbc.sql(sql).param("company", company).param("id", id).query(Boolean.class).single();
    }
}
