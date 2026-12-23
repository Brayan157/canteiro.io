package com.renovar.canteiro.io.ppe.api;

import com.renovar.canteiro.io.ppe.application.PpePurchaseService.Detail;
import com.renovar.canteiro.io.ppe.domain.PpeCatalogRepository.Option;
import com.renovar.canteiro.io.ppe.domain.PpeDeliveryBlock;
import com.renovar.canteiro.io.ppe.domain.PpeDeliveryUnit;
import com.renovar.canteiro.io.ppe.domain.PpeItem;
import com.renovar.canteiro.io.ppe.domain.PpeKind;
import com.renovar.canteiro.io.ppe.domain.PpeLotCosting;
import com.renovar.canteiro.io.ppe.domain.PpeMovementKind;
import com.renovar.canteiro.io.ppe.domain.PpePaymentMode;
import com.renovar.canteiro.io.ppe.domain.PpePaymentStatus;
import com.renovar.canteiro.io.ppe.domain.PpePurchaseRepository.Purchase;
import com.renovar.canteiro.io.ppe.domain.PpePurchaseRepository.PurchaseLot;
import com.renovar.canteiro.io.ppe.domain.PpeStockRepository.LowStockRow;
import com.renovar.canteiro.io.ppe.domain.PpeStockRepository.MovementRow;
import com.renovar.canteiro.io.ppe.domain.PpeStockRepository.StockRow;
import com.renovar.canteiro.io.ppe.domain.Warehouse;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public final class PpeResponses {
    private PpeResponses() { }

    public record PpeOptionResponse(UUID id, String name) {
        static PpeOptionResponse from(Option option) { return new PpeOptionResponse(option.id(), option.name()); }
    }

    public record WarehouseResponse(UUID id, String name, UUID workId, String workName, boolean active, long version) {
        static WarehouseResponse from(Warehouse w) { return new WarehouseResponse(w.id(), w.name(), w.workId(), w.workName(), w.active(), w.version()); }
    }

    public record PpeSizeResponse(UUID id, @Schema(nullable = true, description = "Null for the single size of an item without sizes.") String label, boolean active) { }

    public record PpeMinimumStockResponse(UUID warehouseId, int minimumQuantity) { }

    public record PpeItemResponse(UUID id, String name, PpeKind kind, PpeDeliveryUnit deliveryUnit, boolean hasCa, boolean mustReturn,
            Integer replacementDays, boolean active, long version, List<PpeSizeResponse> sizes, List<PpeMinimumStockResponse> minimums,
            @Schema(description = "Changes whenever the photo changes. Null when the item has no photo.") UUID photoId) {
        static PpeItemResponse from(PpeItem i) {
            return new PpeItemResponse(i.id(), i.name(), i.kind(), i.deliveryUnit(), i.hasCa(), i.mustReturn(), i.replacementDays(), i.active(), i.version(),
                    i.sizes().stream().map(s -> new PpeSizeResponse(s.id(), s.label(), s.active())).toList(),
                    i.minimums().stream().map(m -> new PpeMinimumStockResponse(m.warehouseId(), m.quantity())).toList(), i.photoId());
        }
    }

    @Schema(description = "One balance: lot, warehouse and cost owner. costWorkId null is the general company stock.")
    public record PpeStockResponse(UUID lotId, UUID warehouseId, String warehouseName, UUID itemId, String itemName, PpeDeliveryUnit deliveryUnit,
            boolean hasCa, String sizeLabel, String lotCode, String caNumber, LocalDate caExpiresOn, LocalDate manufacturerExpiresOn, LocalDate enteredOn,
            UUID purchaseId, UUID costWorkId, String costWorkName,
            @Schema(description = "Returned by someone and cleaned. A separate balance, always in the general stock and without value: the cost was already counted.") boolean used,
            int quantity, PpeDeliveryBlock deliveryBlock,
            @Schema(description = "False for an initial count or used material: it has no value, which is not zero.") boolean hasValue, @Schema(type = "string", format = "decimal", pattern = PpeRequests.MONEY, example = "150.00", nullable = true, description = "Null without PPE.VIEW_PPE_COSTS or when the lot has no value.") String amount) {
        static PpeStockResponse from(StockRow r, boolean costs, LocalDate today) {
            return new PpeStockResponse(r.lotId(), r.warehouseId(), r.warehouseName(), r.itemId(), r.itemName(), r.deliveryUnit(), r.hasCa(), r.sizeLabel(),
                    r.lotCode(), r.caNumber(), r.caExpiresOn(), r.manufacturerExpiresOn(), r.enteredOn(), r.purchaseId(), r.costWorkId(), r.costWorkName(),
                    r.used(), r.quantity(), PpeDeliveryBlock.of(r.purchaseId() != null, r.enteredOn(), r.caExpiresOn(), r.manufacturerExpiresOn(), today),
                    r.lotTotalCost() != null && !r.used(), r.used() ? null : money(PpeLotCosting.remaining(r.lotTotalCost(), r.lotQuantity(), r.quantity()), costs));
        }
    }

    public record PpeMovementResponse(UUID id, PpeMovementKind kind, String warehouseName, String itemName, String sizeLabel, String lotCode, String caNumber,
            boolean used, int quantity, LocalDate occurredOn, String reason, String recordedByName, Instant recordedAt) {
        static PpeMovementResponse from(MovementRow r) {
            return new PpeMovementResponse(r.id(), r.kind(), r.warehouseName(), r.itemName(), r.sizeLabel(), r.lotCode(), r.caNumber(), r.used(), r.quantity(),
                    r.occurredOn(), r.reason(), r.recordedByName(), r.recordedAt());
        }
    }

    public record PpeLowStockResponse(UUID warehouseId, String warehouseName, UUID itemId, String itemName, int quantity, int minimumQuantity) {
        static PpeLowStockResponse from(LowStockRow r) {
            return new PpeLowStockResponse(r.warehouseId(), r.warehouseName(), r.itemId(), r.itemName(), r.quantity(), r.minimumQuantity());
        }
    }

    public record PpePurchaseSummaryResponse(UUID id, UUID warehouseId, String warehouseName, UUID costWorkId, String costWorkName, String supplierName,
            LocalDate boughtOn, String boughtBy, String documentNumber, PpePaymentMode paymentMode, PpePaymentStatus paymentStatus, boolean cancelled,
            @Schema(type = "string", format = "decimal", pattern = PpeRequests.MONEY, example = "150.00", nullable = true, description = "Null without PPE.VIEW_PPE_COSTS or when the lot has no value.") String totalAmount) {
        static PpePurchaseSummaryResponse from(Purchase p, boolean costs) {
            return new PpePurchaseSummaryResponse(p.id(), p.warehouseId(), p.warehouseName(), p.costWorkId(), p.costWorkName(), p.supplierName(), p.boughtOn(),
                    p.boughtBy(), p.documentNumber(), p.paymentMode(), p.paymentStatus(), p.cancelledAt() != null, money(p.totalAmount(), costs));
        }
    }

    public record PpePurchaseLotResponse(UUID lotId, UUID itemId, String itemName, PpeDeliveryUnit deliveryUnit, String sizeLabel, String lotCode, String caNumber,
            LocalDate caExpiresOn, LocalDate manufacturerExpiresOn, int quantity, PpeDeliveryBlock deliveryBlock, @Schema(type = "string", format = "decimal", pattern = PpeRequests.MONEY, example = "150.00", nullable = true, description = "Null without PPE.VIEW_PPE_COSTS or when the lot has no value.") String itemsAmount,
            @Schema(type = "string", format = "decimal", pattern = PpeRequests.MONEY, example = "150.00", nullable = true, description = "Null without PPE.VIEW_PPE_COSTS or when the lot has no value.") String totalCost) {
        static PpePurchaseLotResponse from(PurchaseLot l, LocalDate boughtOn, LocalDate today, boolean costs) {
            return new PpePurchaseLotResponse(l.lotId(), l.itemId(), l.itemName(), l.deliveryUnit(), l.sizeLabel(), l.lotCode(), l.caNumber(), l.caExpiresOn(),
                    l.manufacturerExpiresOn(), l.quantity(), PpeDeliveryBlock.of(true, boughtOn, l.caExpiresOn(), l.manufacturerExpiresOn(), today),
                    money(l.itemsAmount(), costs), money(l.totalCost(), costs));
        }
    }

    @Schema(description = "paymentStatus is always read from payables. payableId opens the first title of the linked payable.")
    public record PpePurchaseResponse(UUID id, UUID warehouseId, String warehouseName, UUID costWorkId, String costWorkName, UUID supplierId, String supplierName,
            LocalDate boughtOn, String boughtBy, String documentNumber, PpePaymentMode paymentMode, PpePaymentStatus paymentStatus, UUID payableId,
            @Schema(description = "Payment date informed with PAID; the settlement in payables is the official payment.") LocalDate paidOn,
            boolean cancelled, String cancelReason, @Schema(type = "string", format = "decimal", pattern = PpeRequests.MONEY, example = "150.00", nullable = true, description = "Null without PPE.VIEW_PPE_COSTS or when the lot has no value.") String itemsAmount, @Schema(type = "string", format = "decimal", pattern = PpeRequests.MONEY, example = "150.00", nullable = true, description = "Null without PPE.VIEW_PPE_COSTS or when the lot has no value.") String freightAmount, @Schema(type = "string", format = "decimal", pattern = PpeRequests.MONEY, example = "150.00", nullable = true, description = "Null without PPE.VIEW_PPE_COSTS or when the lot has no value.") String discountAmount, @Schema(type = "string", format = "decimal", pattern = PpeRequests.MONEY, example = "150.00", nullable = true, description = "Null without PPE.VIEW_PPE_COSTS or when the lot has no value.") String totalAmount,
            List<PpePurchaseLotResponse> lots) {
        static PpePurchaseResponse from(Detail d) {
            var p = d.purchase();
            boolean costs = d.costsVisible();
            return new PpePurchaseResponse(p.id(), p.warehouseId(), p.warehouseName(), p.costWorkId(), p.costWorkName(), p.supplierId(), p.supplierName(),
                    p.boughtOn(), p.boughtBy(), p.documentNumber(), p.paymentMode(), p.paymentStatus(), p.payableId(), p.paidOn(), p.cancelledAt() != null,
                    p.cancelReason(), money(p.itemsAmount(), costs), money(p.freightAmount(), costs), money(p.discountAmount(), costs), money(p.totalAmount(), costs),
                    d.lots().stream().map(lot -> PpePurchaseLotResponse.from(lot, p.boughtOn(), d.today(), costs)).toList());
        }
    }

    private static String money(BigDecimal value, boolean visible) {
        return value == null || !visible ? null : value.setScale(2, java.math.RoundingMode.UNNECESSARY).toPlainString();
    }
}
