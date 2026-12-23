package com.renovar.canteiro.io.ppe.domain;

import org.springframework.data.domain.Page;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PpeStockRepository {
    void lockOperation(UUID company, UUID operationId);
    Optional<String> operationHash(UUID company, UUID operationId);
    void saveOperation(UUID company, UUID operationId, String hash, Instant at);

    void insertLot(UUID company, Lot lot, Instant at);
    void insertMovement(UUID company, Movement movement);
    /** Trava o lote. Todo cálculo de saldo para gravar vem depois desta trava. */
    Optional<LotState> lockLot(UUID company, UUID lotId);
    int balance(UUID company, UUID lotId, UUID warehouseId, UUID costWorkId, boolean used);

    Page<StockRow> stock(PpeScope scope, StockFilter filter, int page, int size);
    Page<MovementRow> movements(PpeScope scope, UUID warehouseId, UUID lotId, int page, int size);
    List<LowStockRow> belowMinimum(PpeScope scope);

    record Lot(UUID id, UUID sizeId, UUID purchaseId, String lotCode, String caNumber, LocalDate caExpiresOn,
               LocalDate manufacturerExpiresOn, LocalDate enteredOn, int quantity, BigDecimal itemsAmount, BigDecimal totalCost) { }

    record LotState(UUID id, UUID sizeId, String itemName, UUID purchaseId, boolean purchaseCancelled, UUID costWorkId, String costWorkName,
                    LocalDate enteredOn, LocalDate caExpiresOn, LocalDate manufacturerExpiresOn) { }

    /** used: já passou por alguém. É um saldo à parte, sempre do estoque geral e sem valor. */
    record Movement(UUID id, UUID operationId, PpeMovementKind kind, UUID warehouseId, UUID lotId, UUID costWorkId, boolean used,
                    int quantity, LocalDate occurredOn, String reason, UUID recordedBy, Instant recordedAt) { }

    record StockFilter(UUID warehouseId, UUID itemId, String search, boolean includeEmpty) { }

    record StockRow(UUID lotId, UUID warehouseId, String warehouseName, UUID itemId, String itemName, PpeDeliveryUnit deliveryUnit,
                    boolean hasCa, String sizeLabel, String lotCode, String caNumber, LocalDate caExpiresOn,
                    LocalDate manufacturerExpiresOn, LocalDate enteredOn, UUID purchaseId, UUID costWorkId, String costWorkName,
                    boolean used, int quantity, int lotQuantity, BigDecimal lotTotalCost) { }

    record MovementRow(UUID id, PpeMovementKind kind, String warehouseName, String itemName, String sizeLabel, String lotCode,
                       String caNumber, boolean used, int quantity, LocalDate occurredOn, String reason, String recordedByName, Instant recordedAt) { }

    record LowStockRow(UUID warehouseId, String warehouseName, UUID itemId, String itemName, int quantity, int minimumQuantity) { }
}
