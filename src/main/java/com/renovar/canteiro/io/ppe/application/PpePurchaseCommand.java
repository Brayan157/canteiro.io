package com.renovar.canteiro.io.ppe.application;

import com.renovar.canteiro.io.payables.domain.PayablePaymentMethod;
import com.renovar.canteiro.io.ppe.domain.PpePaymentMode;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** costWorkId nulo é estoque geral. payment nulo deixa a compra aguardando o financeiro. */
public record PpePurchaseCommand(UUID operationId, UUID warehouseId, UUID costWorkId, UUID supplierId, String supplierName,
                                 LocalDate boughtOn, String boughtBy, String documentNumber, BigDecimal freight,
                                 BigDecimal discount, List<Line> lines, Payment payment) {
    public record Line(UUID sizeId, int quantity, BigDecimal amount, PpeLotIdentity identity) { }

    /** operationId identifica o pagamento escolhido depois da compra; na própria compra pode ser nulo. */
    public record Payment(UUID operationId, PpePaymentMode mode, LocalDate paidOn, PayablePaymentMethod paymentMethod,
                          List<Installment> installments, UUID payableId, String justification) { }

    public record Installment(LocalDate dueOn, BigDecimal amount) { }
}
