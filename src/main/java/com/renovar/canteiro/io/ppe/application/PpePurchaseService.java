package com.renovar.canteiro.io.ppe.application;

import com.renovar.canteiro.io.access.application.TenantResourceNotFoundException;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.ppe.domain.PpeCatalogRepository;
import com.renovar.canteiro.io.ppe.domain.PpeLotCosting;
import com.renovar.canteiro.io.ppe.domain.PpeMovementKind;
import com.renovar.canteiro.io.ppe.domain.PpePaymentMode;
import com.renovar.canteiro.io.ppe.domain.PpePaymentStatus;
import com.renovar.canteiro.io.ppe.domain.PpePurchaseRepository;
import com.renovar.canteiro.io.ppe.domain.PpePurchaseRepository.Filter;
import com.renovar.canteiro.io.ppe.domain.PpePurchaseRepository.Purchase;
import com.renovar.canteiro.io.ppe.domain.PpePurchaseRepository.PurchaseLot;
import com.renovar.canteiro.io.ppe.domain.PpeScope;
import com.renovar.canteiro.io.ppe.domain.PpeStockRepository;
import com.renovar.canteiro.io.ppe.domain.PpeStockRepository.Lot;
import com.renovar.canteiro.io.ppe.domain.PpeStockRepository.Movement;
import com.renovar.canteiro.io.shared.domain.BusinessCalendar;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Compra por lote: o material entra no estoque na hora e o valor segue para o contas a pagar. */
@Service
@RequiredArgsConstructor
public class PpePurchaseService {
    private final PpeAccess access;
    private final PpeCatalogRepository catalog;
    private final PpeStockRepository stock;
    private final PpePurchaseRepository purchases;
    private final PpeStockService stockService;
    private final PpePurchasePayment payment;
    private final AuditEventRecorder audit;
    private final BusinessCalendar calendar;
    private final Clock clock;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PurchasePage list(Filter filter, int page, int size) {
        return new PurchasePage(purchases.list(access.read(), filter, page, size), access.seesCosts());
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Detail detail(UUID id) {
        return detail(access.read(), id, false);
    }

    @Transactional
    public Detail register(PpePurchaseCommand command) {
        var scope = access.require(AccessAction.MANAGE_PPE_PURCHASES);
        UUID company = scope.companyId();
        stock.lockOperation(company, command.operationId());
        String hash = access.fingerprint(command);
        var previous = purchases.findOperation(company, command.operationId());
        if (previous.isPresent()) {
            PpeAccess.requireSamePayload(previous.get().payloadHash(), hash);
            return detail(scope, previous.get().purchaseId(), true);
        }
        stockService.requireWarehouse(scope, command.warehouseId(), true);
        access.requireWork(catalog, scope, command.costWorkId());
        LocalDate today = calendar.today(company);
        PpeAccess.requirePlausible(command.boughtOn());
        if (command.boughtOn().isAfter(today)) throw PpeAccess.invalid("A data da compra não pode ser futura.");
        String supplierName = PpeAccess.text(command.supplierName());
        if ((command.supplierId() == null) == (supplierName == null)) throw PpeAccess.invalid("Escolha um fornecedor cadastrado ou escreva o nome dele.");
        if (command.supplierId() != null && !catalog.lockSupplier(company, command.supplierId())
                .orElseThrow(() -> new TenantResourceNotFoundException("Supplier"))) {
            throw PpeAccess.conflict("SUPPLIER_INACTIVE", "O fornecedor está inativo.");
        }
        BigDecimal items = command.lines().stream().map(PpePurchaseCommand.Line::amount).reduce(BigDecimal.ZERO.setScale(2), BigDecimal::add);
        BigDecimal total = items.add(command.freight()).subtract(command.discount());
        if (items.signum() <= 0 || total.signum() <= 0) throw PpeAccess.invalid("O total da compra precisa ser maior que zero.");
        Instant now = clock.instant();
        var purchase = new Purchase(UUID.randomUUID(), command.warehouseId(), null, command.costWorkId(), null, command.supplierId(),
                supplierName, command.boughtOn(), command.boughtBy().strip(), PpeAccess.text(command.documentNumber()), items,
                command.freight(), command.discount(), total, scope.userId(), now, null, null, null, PpePaymentStatus.AWAITING_FINANCE,
                null, null, null);
        purchases.insert(company, purchase, command.operationId(), hash);
        insertLots(scope, purchase, command, now);
        audit.recordDirectAction(AuditModule.PPE, AuditAction.CREATE, "PpePurchase", purchase.id(), null,
                Map.of("boughtOn", purchase.boughtOn().toString(), "lots", command.lines().size(), "forWork", purchase.costWorkId() != null,
                        "awaitingFinance", command.payment() == null), Map.of("warehouseId", command.warehouseId().toString()));
        if (command.payment() != null) payment.register(scope, purchase, command.payment());
        return detail(scope, purchase.id(), false);
    }

    /** O escritório completa o pagamento da compra que ficou aguardando ou cuja conta foi recusada. */
    @Transactional
    public Detail completePayment(UUID purchaseId, PpePurchaseCommand.Payment choice) {
        var scope = access.require(AccessAction.VIEW_PPE_COSTS);
        var purchase = lock(scope, purchaseId);
        if (isSamePayment(scope, purchase, choice)) return detail(scope, purchaseId, true);
        if (purchase.cancelledAt() != null) throw PpeAccess.conflict("PPE_PURCHASE_CANCELLED", "Esta compra foi cancelada.");
        if (!purchase.paymentStatus().acceptsPayment()) throw PpeAccess.conflict("PPE_PAYMENT_ALREADY_SET", "O pagamento desta compra já foi informado.");
        payment.register(scope, purchase, choice);
        audit.recordDirectAction(AuditModule.PPE, AuditAction.UPDATE, "PpePurchase", purchaseId, Map.of("paymentStatus", purchase.paymentStatus().name()),
                Map.of("paymentMode", choice.mode().name()), null);
        return detail(scope, purchaseId, false);
    }

    /** Só enquanto nada saiu do lote e nada foi pago. Fora disso, usa-se acerto de estoque e o contas a pagar. */
    @Transactional
    public Detail cancel(UUID purchaseId, String reason) {
        var scope = access.require(AccessAction.MANAGE_PPE_PURCHASES);
        UUID company = scope.companyId();
        var purchase = lock(scope, purchaseId);
        String explanation = reason.strip();
        if (purchase.cancelledAt() != null) {
            if (explanation.equals(purchase.cancelReason())) return detail(scope, purchaseId, true);
            throw PpeAccess.conflict("PPE_PURCHASE_CANCELLED", "Esta compra já foi cancelada.");
        }
        if (purchase.paymentStatus() == PpePaymentStatus.AWAITING_APPROVAL) {
            throw PpeAccess.conflict("PPE_PAYABLE_PENDING", "A conta desta compra aguarda aprovação. Decida a solicitação antes de cancelar.");
        }
        var lots = purchases.lots(company, purchaseId).stream().sorted(Comparator.comparing(PurchaseLot::lotId)).toList();
        lots.forEach(lot -> stock.lockLot(company, lot.lotId()));
        if (purchases.hasOtherMovements(company, purchaseId)) {
            throw PpeAccess.conflict("PPE_LOT_ALREADY_USED", "O estoque desta compra já foi movimentado. Use a contagem para acertar.");
        }
        payment.release(scope, purchase, explanation);
        Instant now = clock.instant();
        purchases.cancel(company, purchaseId, scope.userId(), now, explanation);
        UUID operation = UUID.randomUUID();
        LocalDate today = calendar.today(company);
        lots.forEach(lot -> stock.insertMovement(company, new Movement(UUID.randomUUID(), operation, PpeMovementKind.PURCHASE_CANCEL,
                purchase.warehouseId(), lot.lotId(), purchase.costWorkId(), false, -lot.quantity(), today, explanation, scope.userId(), now)));
        audit.recordDirectAction(AuditModule.PPE, AuditAction.CANCEL, "PpePurchase", purchaseId, null,
                Map.of("lots", lots.size(), "payableCancelled", purchase.financialGroupId() != null
                        && purchase.paymentMode() != PpePaymentMode.EXISTING), null);
        return detail(scope, purchaseId, false);
    }

    private void insertLots(PpeScope scope, Purchase purchase, PpePurchaseCommand command, Instant now) {
        UUID company = scope.companyId();
        var costs = PpeLotCosting.distribute(purchase.totalAmount(), command.lines().stream().map(PpePurchaseCommand.Line::amount).toList());
        for (int index = 0; index < command.lines().size(); index++) {
            var line = command.lines().get(index);
            var item = stockService.requireSize(company, line.sizeId());
            var identity = line.identity().normalized(item, true);
            var lot = new Lot(UUID.randomUUID(), line.sizeId(), purchase.id(), identity.lotCode(), identity.caNumber(), identity.caExpiresOn(),
                    identity.manufacturerExpiresOn(), purchase.boughtOn(), line.quantity(), line.amount(), costs.get(index));
            stock.insertLot(company, lot, now);
            stock.insertMovement(company, new Movement(UUID.randomUUID(), command.operationId(), PpeMovementKind.PURCHASE,
                    purchase.warehouseId(), lot.id(), purchase.costWorkId(), false, line.quantity(), purchase.boughtOn(), null, scope.userId(), now));
        }
    }

    private Purchase lock(PpeScope scope, UUID purchaseId) {
        purchases.lock(scope.companyId(), purchaseId);
        return purchases.find(scope, purchaseId).orElseThrow(() -> new TenantResourceNotFoundException("PPE purchase"));
    }

    private boolean isSamePayment(PpeScope scope, Purchase purchase, PpePurchaseCommand.Payment choice) {
        if (choice.mode() == PpePaymentMode.EXISTING || choice.operationId() == null) return false;
        return purchases.currentPayment(scope.companyId(), purchase.id())
                .filter(current -> choice.operationId().equals(current.payableOperationId())).isPresent();
    }

    private Detail detail(PpeScope scope, UUID id, boolean replay) {
        var purchase = purchases.find(scope, id).orElseThrow(() -> new TenantResourceNotFoundException("PPE purchase"));
        return new Detail(purchase, purchases.lots(scope.companyId(), id), access.seesCosts(), calendar.today(scope.companyId()), replay);
    }

    public record PurchasePage(Page<Purchase> rows, boolean costsVisible) { }

    public record Detail(Purchase purchase, List<PurchaseLot> lots, boolean costsVisible, LocalDate today, boolean replay) { }
}
