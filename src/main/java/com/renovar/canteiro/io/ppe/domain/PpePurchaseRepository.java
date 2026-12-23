package com.renovar.canteiro.io.ppe.domain;

import org.springframework.data.domain.Page;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PpePurchaseRepository {
    Optional<Operation> findOperation(UUID company, UUID operationId);
    void insert(UUID company, Purchase purchase, UUID operationId, String payloadHash);
    /** Trava a compra para escolher o pagamento ou cancelar. */
    boolean lock(UUID company, UUID purchaseId);
    void cancel(UUID company, UUID purchaseId, UUID by, Instant at, String reason);
    void insertPayment(UUID company, UUID purchaseId, Payment payment, Instant at);
    Optional<Payment> currentPayment(UUID company, UUID purchaseId);

    Page<Purchase> list(PpeScope scope, Filter filter, int page, int size);
    Optional<Purchase> find(PpeScope scope, UUID purchaseId);
    List<PurchaseLot> lots(UUID company, UUID purchaseId);
    boolean hasOtherMovements(UUID company, UUID purchaseId);

    void lockFinancialGroup(UUID company, UUID groupId);
    /** Soma das compras ativas ligadas à conta, criada por uma delas ou escolhida como existente. */
    BigDecimal linkedAmount(UUID company, UUID groupId, UUID exceptPurchase);
    /** Valor das parcelas válidas da conta. */
    BigDecimal groupAmount(UUID company, UUID groupId);

    /** Categoria financeira ativa de código EPI, quando a empresa tem uma. */
    Optional<UUID> epiCategory(UUID company);

    record Operation(UUID purchaseId, String payloadHash) { }

    record Purchase(UUID id, UUID warehouseId, String warehouseName, UUID costWorkId, String costWorkName, UUID supplierId,
                    String supplierName, LocalDate boughtOn, String boughtBy, String documentNumber, BigDecimal itemsAmount,
                    BigDecimal freightAmount, BigDecimal discountAmount, BigDecimal totalAmount, UUID recordedBy,
                    Instant recordedAt, Instant cancelledAt, String cancelReason, PpePaymentMode paymentMode,
                    PpePaymentStatus paymentStatus, UUID financialGroupId, UUID payableId, LocalDate paidOn) { }

    record Payment(PpePaymentMode mode, UUID payableOperationId, UUID financialGroupId, LocalDate paidOn,
                   String paymentMethod, UUID recordedBy) { }

    record PurchaseLot(UUID lotId, UUID itemId, String itemName, PpeDeliveryUnit deliveryUnit, String sizeLabel, String lotCode,
                       String caNumber, LocalDate caExpiresOn, LocalDate manufacturerExpiresOn, int quantity,
                       BigDecimal itemsAmount, BigDecimal totalCost) { }

    record Filter(UUID warehouseId, LocalDate from, LocalDate to, Boolean pendingPayment) { }
}
