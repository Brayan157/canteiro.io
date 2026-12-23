package com.renovar.canteiro.io.ppe.application;

import com.renovar.canteiro.io.access.application.TenantResourceNotFoundException;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.ppe.domain.PpeCatalogRepository;
import com.renovar.canteiro.io.ppe.domain.PpeDeliveryUnit;
import com.renovar.canteiro.io.ppe.domain.PpeItem;
import com.renovar.canteiro.io.ppe.domain.PpeKind;
import com.renovar.canteiro.io.ppe.domain.PpeScope;
import com.renovar.canteiro.io.ppe.domain.Warehouse;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Almoxarifados, EPIs, tamanhos e estoque mínimo. */
@Service
@RequiredArgsConstructor
public class PpeCatalogService {
    private static final int SUPPLIER_LIMIT = 50;

    private final PpeAccess access;
    private final PpeCatalogRepository catalog;
    private final AuditEventRecorder audit;
    private final Clock clock;

    @Transactional(readOnly = true)
    public List<Warehouse> warehouses() {
        return catalog.warehouses(access.read());
    }

    @Transactional
    public Warehouse createWarehouse(String name, UUID workId) {
        var scope = access.require(AccessAction.MANAGE_PPE_CATALOG);
        requireReach(scope, workId);
        var warehouse = new Warehouse(UUID.randomUUID(), name.strip(), workId, null, true, 0);
        requireFreeName(catalog.warehouseNameTaken(scope.companyId(), warehouse.name(), null), "um almoxarifado");
        catalog.insertWarehouse(scope.companyId(), warehouse, clock.instant());
        audit.recordDirectAction(AuditModule.PPE, AuditAction.CREATE, "Warehouse", warehouse.id(), null, snapshot(warehouse), null);
        return catalog.warehouse(scope, warehouse.id()).orElseThrow();
    }

    @Transactional
    public Warehouse updateWarehouse(UUID id, long expectedVersion, String name, UUID workId, boolean active) {
        var scope = access.require(AccessAction.MANAGE_PPE_CATALOG);
        catalog.lockWarehouse(scope.companyId(), id, true);
        var before = catalog.warehouse(scope, id).orElseThrow(() -> new TenantResourceNotFoundException("Warehouse"));
        if (before.version() != expectedVersion) throw PpeAccess.stale();
        if (!Objects.equals(before.workId(), workId)) {
            requireReach(scope, workId);
            if (catalog.warehouseHasMovements(scope.companyId(), id)) {
                throw PpeAccess.conflict("WAREHOUSE_IN_USE", "Este almoxarifado já tem movimentações. Para mudar a obra, crie outro.");
            }
        }
        if (before.active() && !active && catalog.warehouseHasBalance(scope.companyId(), id)) {
            throw PpeAccess.conflict("WAREHOUSE_HAS_STOCK", "Este almoxarifado ainda tem saldo. Acerte o estoque antes de desativar.");
        }
        var after = new Warehouse(id, name.strip(), workId, null, active, expectedVersion);
        requireFreeName(catalog.warehouseNameTaken(scope.companyId(), after.name(), id), "um almoxarifado");
        if (!catalog.updateWarehouse(scope.companyId(), after)) throw PpeAccess.stale();
        audit.recordDirectAction(AuditModule.PPE, change(before.active(), active), "Warehouse", id, snapshot(before), snapshot(after), null);
        return catalog.warehouse(scope, id).orElseThrow();
    }

    @Transactional(readOnly = true)
    public Page<PpeItem> items(String search, Boolean active, int page, int size) {
        var scope = access.read();
        var visible = visibleWarehouses(scope);
        return catalog.items(scope.companyId(), search, active, page, size).map(item -> withVisibleMinimums(item, visible));
    }

    @Transactional
    public PpeItem createItem(ItemData data) {
        var scope = access.require(AccessAction.MANAGE_PPE_CATALOG);
        UUID company = scope.companyId();
        var item = new PpeItem(UUID.randomUUID(), data.name().strip(), data.kind(), data.deliveryUnit(), data.hasCa(),
                data.mustReturn(), data.replacementDays(), true, 0, List.of(), List.of());
        requireFreeName(catalog.itemNameTaken(company, item.name(), null), "um EPI");
        if (data.sizes().stream().anyMatch(size -> size.id() != null)) throw PpeAccess.invalid("Um EPI novo não tem tamanhos cadastrados.");
        catalog.insertItem(company, item, clock.instant());
        var labels = labels(data.sizes());
        if (labels.isEmpty()) labels = java.util.Collections.singletonList(null);
        for (int position = 0; position < labels.size(); position++) {
            catalog.saveSize(company, item.id(), new PpeItem.Size(UUID.randomUUID(), labels.get(position), true), position);
        }
        audit.recordDirectAction(AuditModule.PPE, AuditAction.CREATE, "PpeItem", item.id(), null, snapshot(item), null);
        return catalog.item(company, item.id()).orElseThrow();
    }

    @Transactional
    public PpeItem updateItem(UUID id, long expectedVersion, ItemData data, boolean active) {
        var scope = access.require(AccessAction.MANAGE_PPE_CATALOG);
        UUID company = scope.companyId();
        catalog.lockItem(company, id, true);
        var before = catalog.item(company, id).orElseThrow(() -> new TenantResourceNotFoundException("PPE item"));
        if (before.version() != expectedVersion) throw PpeAccess.stale();
        if ((before.hasCa() != data.hasCa() || before.deliveryUnit() != data.deliveryUnit()) && catalog.itemHasLots(company, id)) {
            throw PpeAccess.conflict("PPE_ITEM_IN_USE", "Este EPI já teve entrada no estoque. A unidade e o uso de CA não mudam mais.");
        }
        if (before.active() && !active && before.sizes().stream().anyMatch(size -> catalog.sizeHasBalance(company, size.id()))) {
            throw PpeAccess.conflict("PPE_ITEM_HAS_STOCK", "Este EPI ainda tem saldo. Acerte o estoque antes de desativar.");
        }
        var after = new PpeItem(id, data.name().strip(), data.kind(), data.deliveryUnit(), data.hasCa(), data.mustReturn(),
                data.replacementDays(), active, expectedVersion, List.of(), List.of());
        requireFreeName(catalog.itemNameTaken(company, after.name(), id), "um EPI");
        if (!catalog.updateItem(company, after)) throw PpeAccess.stale();
        saveSizes(company, before, data.sizes());
        audit.recordDirectAction(AuditModule.PPE, change(before.active(), active), "PpeItem", id, snapshot(before), snapshot(after), null);
        return withVisibleMinimums(catalog.item(company, id).orElseThrow(), visibleWarehouses(scope));
    }

    @Transactional
    public PpeItem setMinimum(UUID itemId, UUID warehouseId, Integer quantity) {
        var scope = access.require(AccessAction.MANAGE_PPE_CATALOG);
        catalog.warehouse(scope, warehouseId).orElseThrow(() -> new TenantResourceNotFoundException("Warehouse"));
        catalog.item(scope.companyId(), itemId).orElseThrow(() -> new TenantResourceNotFoundException("PPE item"));
        catalog.setMinimum(scope.companyId(), warehouseId, itemId, quantity);
        audit.recordDirectAction(AuditModule.PPE, AuditAction.UPDATE, "PpeItem", itemId, null,
                quantity == null ? Map.of("minimumRemoved", true) : Map.of("minimumQuantity", quantity),
                Map.of("warehouseId", warehouseId.toString()));
        return withVisibleMinimums(catalog.item(scope.companyId(), itemId).orElseThrow(), visibleWarehouses(scope));
    }

    /** Obras que a pessoa pode escolher, só com nome, sem exigir acesso ao módulo de obras. */
    @Transactional(readOnly = true)
    public List<PpeCatalogRepository.Option> works() {
        return catalog.works(access.read());
    }

    /** Nome dos fornecedores ativos para quem registra compra, sem documento, contato ou dados de pagamento. */
    @Transactional(readOnly = true)
    public List<PpeCatalogRepository.Option> suppliers(String search) {
        return catalog.suppliers(access.require(AccessAction.MANAGE_PPE_PURCHASES).companyId(), search, SUPPLIER_LIMIT);
    }

    private void saveSizes(UUID company, PpeItem before, List<SizeData> requested) {
        labels(requested);
        Map<UUID, PpeItem.Size> existing = before.sizes().stream().collect(Collectors.toMap(PpeItem.Size::id, Function.identity()));
        // O tamanho retirado e adicionado de novo com o mesmo nome volta a ser o original, com o histórico dele.
        Map<String, PpeItem.Size> byLabel = before.sizes().stream().collect(Collectors.toMap(size -> key(size.label()), Function.identity()));
        List<PpeItem.Size> next = new ArrayList<>();
        var wanted = requested.isEmpty() ? java.util.Collections.singletonList(new SizeData(null, null)) : requested;
        var used = new HashSet<UUID>();
        for (SizeData size : wanted) {
            if (size.id() != null && !existing.containsKey(size.id())) throw new TenantResourceNotFoundException("PPE size");
            var match = size.id() != null ? existing.get(size.id()) : byLabel.get(key(size.label()));
            UUID id = match == null ? UUID.randomUUID() : match.id();
            if (!used.add(id)) throw PpeAccess.invalid("Há tamanhos repetidos.");
            next.add(new PpeItem.Size(id, PpeAccess.text(size.label()), true));
        }
        for (PpeItem.Size size : before.sizes()) {
            if (used.contains(size.id()) || !size.active()) continue;
            if (catalog.sizeHasBalance(company, size.id())) {
                throw PpeAccess.conflict("PPE_SIZE_HAS_STOCK", size.label() == null
                        ? "Este EPI ainda tem saldo sem tamanho. Acerte o estoque antes de criar tamanhos."
                        : "O tamanho " + size.label() + " ainda tem saldo e não pode ser retirado.");
            }
            catalog.saveSize(company, before.id(), new PpeItem.Size(size.id(), size.label(), false), 999);
        }
        for (int position = 0; position < next.size(); position++) catalog.saveSize(company, before.id(), next.get(position), position);
    }

    private static List<String> labels(List<SizeData> sizes) {
        var seen = new HashSet<String>();
        var labels = new ArrayList<String>();
        for (SizeData size : sizes) {
            String label = PpeAccess.text(size.label());
            if (label == null) throw PpeAccess.invalid("Informe o nome de cada tamanho.");
            if (!seen.add(key(label))) throw PpeAccess.invalid("Há tamanhos repetidos.");
            labels.add(label);
        }
        return labels;
    }

    private static String key(String label) {
        return label == null ? "" : label.strip().toLowerCase(Locale.ROOT);
    }

    private void requireReach(PpeScope scope, UUID workId) {
        if (workId == null && !scope.allWarehouses()) {
            throw PpeAccess.invalid("Você só pode usar almoxarifados das obras liberadas para você. Escolha a obra.");
        }
        access.requireWork(catalog, scope, workId);
    }

    private java.util.Set<UUID> visibleWarehouses(PpeScope scope) {
        return catalog.warehouses(scope).stream().map(Warehouse::id).collect(Collectors.toSet());
    }

    private static PpeItem withVisibleMinimums(PpeItem item, java.util.Set<UUID> visible) {
        return new PpeItem(item.id(), item.name(), item.kind(), item.deliveryUnit(), item.hasCa(), item.mustReturn(),
                item.replacementDays(), item.active(), item.version(), item.sizes(),
                item.minimums().stream().filter(minimum -> visible.contains(minimum.warehouseId())).toList(), item.photoId());
    }

    private static void requireFreeName(boolean taken, String what) {
        if (taken) throw PpeAccess.conflict("PPE_NAME_TAKEN", "Já existe " + what + " com este nome.");
    }

    private static AuditAction change(boolean before, boolean after) {
        return before == after ? AuditAction.UPDATE : after ? AuditAction.REACTIVATE : AuditAction.DEACTIVATE;
    }

    private static Map<String, Object> snapshot(Warehouse warehouse) {
        return Map.of("name", warehouse.name(), "active", warehouse.active(), "insideWork", warehouse.workId() != null);
    }

    private static Map<String, Object> snapshot(PpeItem item) {
        return Map.of("name", item.name(), "active", item.active(), "kind", item.kind().name(), "hasCa", item.hasCa(),
                "mustReturn", item.mustReturn());
    }

    public record SizeData(UUID id, String label) { }

    public record ItemData(String name, PpeKind kind, PpeDeliveryUnit deliveryUnit, boolean hasCa, boolean mustReturn,
                           Integer replacementDays, List<SizeData> sizes) { }
}
