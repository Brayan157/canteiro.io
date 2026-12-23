package com.renovar.canteiro.io.ppe.application;

import com.renovar.canteiro.io.access.application.TenantResourceNotFoundException;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.ppe.domain.PpeCatalogRepository;
import com.renovar.canteiro.io.ppe.domain.PpeItem;
import com.renovar.canteiro.io.ppe.domain.PpeMovementKind;
import com.renovar.canteiro.io.ppe.domain.PpeScope;
import com.renovar.canteiro.io.ppe.domain.PpeStockRepository;
import com.renovar.canteiro.io.ppe.domain.PpeStockRepository.Lot;
import com.renovar.canteiro.io.ppe.domain.PpeStockRepository.LowStockRow;
import com.renovar.canteiro.io.ppe.domain.PpeStockRepository.Movement;
import com.renovar.canteiro.io.ppe.domain.PpeStockRepository.MovementRow;
import com.renovar.canteiro.io.ppe.domain.PpeStockRepository.StockFilter;
import com.renovar.canteiro.io.ppe.domain.PpeStockRepository.StockRow;
import com.renovar.canteiro.io.ppe.domain.Warehouse;
import com.renovar.canteiro.io.shared.domain.BusinessCalendar;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Saldo por lote, contagem inicial e contagem. O saldo só muda por movimentação e nunca fica negativo. */
@Service
@RequiredArgsConstructor
public class PpeStockService {
    private final PpeAccess access;
    private final PpeCatalogRepository catalog;
    private final PpeStockRepository stock;
    private final AuditEventRecorder audit;
    private final BusinessCalendar calendar;
    private final Clock clock;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public StockPage stock(StockFilter filter, int page, int size) {
        var scope = access.read();
        return new StockPage(stock.stock(scope, filter, page, size), access.seesCosts(), calendar.today(scope.companyId()));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Page<MovementRow> movements(UUID warehouseId, UUID lotId, int page, int size) {
        return stock.movements(access.read(), warehouseId, lotId, page, size);
    }

    @Transactional(readOnly = true)
    public List<LowStockRow> belowMinimum() {
        return stock.belowMinimum(access.read());
    }

    /** Entrada do que já existia antes do sistema. Fica sem valor para não contar de novo uma compra já lançada. */
    @Transactional
    public void initialCount(UUID warehouseId, UUID operationId, List<InitialLine> lines) {
        var scope = access.require(AccessAction.ADJUST_PPE_STOCK);
        UUID company = scope.companyId();
        requireWarehouse(scope, warehouseId, true);
        if (replayed(company, operationId, List.of("INITIAL_COUNT", warehouseId, lines))) return;
        Instant now = clock.instant();
        LocalDate today = calendar.today(company);
        for (InitialLine line : lines) {
            var item = requireSize(company, line.sizeId());
            var identity = line.identity().normalized(item, false);
            var lot = new Lot(UUID.randomUUID(), line.sizeId(), null, identity.lotCode(), identity.caNumber(), identity.caExpiresOn(),
                    identity.manufacturerExpiresOn(), today, line.quantity(), null, null);
            stock.insertLot(company, lot, now);
            stock.insertMovement(company, new Movement(UUID.randomUUID(), operationId, PpeMovementKind.INITIAL_COUNT, warehouseId,
                    lot.id(), null, false, line.quantity(), today, null, scope.userId(), now));
        }
        audit.recordDirectAction(AuditModule.PPE, AuditAction.CREATE, "PpeStockCount", operationId, null,
                Map.of("initial", true, "lots", lines.size()), Map.of("warehouseId", warehouseId.toString()));
    }

    /** Compara o sistema com a prateleira. Se o saldo mudou desde que a pessoa contou, nada é gravado. */
    @Transactional
    public void count(UUID warehouseId, UUID operationId, String reason, List<CountLine> lines) {
        var scope = access.require(AccessAction.ADJUST_PPE_STOCK);
        UUID company = scope.companyId();
        requireWarehouse(scope, warehouseId, true);
        String explanation = PpeAccess.text(reason);
        if (replayed(company, operationId, java.util.Arrays.asList("COUNT", warehouseId, explanation, lines))) return;
        var counted = new HashSet<List<Object>>();
        Instant now = clock.instant();
        LocalDate today = calendar.today(company);
        int changed = 0;
        // Ordem fixa das travas: duas contagens simultâneas não se bloqueiam em círculo.
        for (CountLine line : lines.stream().sorted(Comparator.comparing(CountLine::lotId)).toList()) {
            if (!counted.add(java.util.Arrays.asList(line.lotId(), line.costWorkId(), line.used()))) throw PpeAccess.invalid("O mesmo lote aparece duas vezes na contagem.");
            var lot = stock.lockLot(company, line.lotId()).orElseThrow(() -> new TenantResourceNotFoundException("PPE lot"));
            if (lot.purchaseCancelled()) throw PpeAccess.conflict("PPE_PURCHASE_CANCELLED", "A compra deste lote foi cancelada.");
            int balance = stock.balance(company, line.lotId(), warehouseId, line.costWorkId(), line.used());
            if (balance == 0 && line.expectedQuantity() == 0) throw new TenantResourceNotFoundException("PPE stock balance");
            if (balance != line.expectedQuantity()) {
                throw PpeAccess.conflict("PPE_STOCK_CHANGED", "O saldo mudou enquanto você contava. Confira o saldo atual e conte de novo.");
            }
            int difference = line.countedQuantity() - balance;
            if (difference == 0) continue;
            if (explanation == null) throw PpeAccess.invalid("Informe o motivo da diferença.");
            changed++;
            stock.insertMovement(company, new Movement(UUID.randomUUID(), operationId, PpeMovementKind.ADJUSTMENT, warehouseId,
                    line.lotId(), line.costWorkId(), line.used(), difference, today, explanation, scope.userId(), now));
        }
        audit.recordDirectAction(AuditModule.PPE, AuditAction.UPDATE, "PpeStockCount", operationId, null,
                Map.of("lots", lines.size(), "differences", changed), Map.of("warehouseId", warehouseId.toString()));
    }

    /** Almoxarifado ativo e ao alcance; travado para não ser desativado durante a entrada. */
    Warehouse requireWarehouse(PpeScope scope, UUID id, boolean lock) {
        if (lock) catalog.lockWarehouse(scope.companyId(), id, false);
        var warehouse = catalog.warehouse(scope, id).orElseThrow(() -> new TenantResourceNotFoundException("Warehouse"));
        if (!warehouse.active()) throw PpeAccess.conflict("WAREHOUSE_INACTIVE", "Este almoxarifado está desativado.");
        return warehouse;
    }

    /** EPI e tamanho ativos; travados para o cadastro não mudar durante a entrada. */
    PpeItem requireSize(UUID company, UUID sizeId) {
        var found = catalog.itemBySize(company, sizeId).orElseThrow(() -> new TenantResourceNotFoundException("PPE size"));
        catalog.lockItem(company, found.id(), false);
        var item = catalog.item(company, found.id()).orElseThrow();
        if (!item.active() || item.sizes().stream().noneMatch(size -> size.id().equals(sizeId) && size.active())) {
            throw PpeAccess.conflict("PPE_ITEM_INACTIVE", item.name() + " está desativado ou perdeu este tamanho.");
        }
        return item;
    }

    /** Verdadeiro quando este mesmo pedido já foi gravado; outro pedido com a mesma chave é recusado. */
    boolean replayed(UUID company, UUID operationId, List<?> payload) {
        stock.lockOperation(company, operationId);
        String hash = access.fingerprint(payload);
        var previous = stock.operationHash(company, operationId);
        if (previous.isPresent()) {
            PpeAccess.requireSamePayload(previous.get(), hash);
            return true;
        }
        stock.saveOperation(company, operationId, hash, clock.instant());
        return false;
    }

    public record InitialLine(UUID sizeId, int quantity, PpeLotIdentity identity) { }

    public record CountLine(UUID lotId, UUID costWorkId, boolean used, int expectedQuantity, int countedQuantity) { }

    public record StockPage(Page<StockRow> rows, boolean costsVisible, LocalDate today) { }
}
