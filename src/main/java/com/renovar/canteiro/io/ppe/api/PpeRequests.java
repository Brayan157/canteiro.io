package com.renovar.canteiro.io.ppe.api;

import com.renovar.canteiro.io.payables.domain.PayablePaymentMethod;
import com.renovar.canteiro.io.ppe.application.PpeCatalogService.ItemData;
import com.renovar.canteiro.io.ppe.application.PpeCatalogService.SizeData;
import com.renovar.canteiro.io.ppe.application.PpeLotIdentity;
import com.renovar.canteiro.io.ppe.application.PpePurchaseCommand;
import com.renovar.canteiro.io.ppe.application.PpeStockService.CountLine;
import com.renovar.canteiro.io.ppe.application.PpeStockService.InitialLine;
import com.renovar.canteiro.io.ppe.domain.PpeDeliveryUnit;
import com.renovar.canteiro.io.ppe.domain.PpeKind;
import com.renovar.canteiro.io.ppe.domain.PpePaymentMode;
import com.renovar.canteiro.io.shared.api.json.StrictDecimalStringDeserializer;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.annotation.JsonDeserialize;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public final class PpeRequests {
    static final String MONEY = "^(0|[1-9][0-9]*)\\.[0-9]{2}$";

    private PpeRequests() { }

    public record WarehouseCreateRequest(@NotBlank @Size(max = 120) String name,
            @Schema(description = "Work where the warehouse is located. Null means outside any work.") UUID workId) { }

    public record WarehouseUpdateRequest(@NotNull @Min(0) Long expectedVersion, @NotBlank @Size(max = 120) String name, UUID workId,
            @NotNull Boolean active) { }

    public record PpeSizeRequest(@Schema(description = "Existing size identity on update; null creates a size.") UUID id,
            @NotBlank @Size(max = 30) String label) { }

    public record PpeItemCreateRequest(@NotBlank @Size(max = 150) String name, @NotNull PpeKind kind, @NotNull PpeDeliveryUnit deliveryUnit,
            @NotNull Boolean hasCa, @NotNull Boolean mustReturn, @Min(1) @Max(3650) Integer replacementDays,
            @NotNull @Size(max = 60) @Schema(description = "Empty when the item has no sizes.") List<@NotNull @Valid PpeSizeRequest> sizes) {
        ItemData toData() { return data(name, kind, deliveryUnit, hasCa, mustReturn, replacementDays, sizes); }
    }

    public record PpeItemUpdateRequest(@NotNull @Min(0) Long expectedVersion, @NotBlank @Size(max = 150) String name, @NotNull PpeKind kind,
            @NotNull PpeDeliveryUnit deliveryUnit, @NotNull Boolean hasCa, @NotNull Boolean mustReturn, @Min(1) @Max(3650) Integer replacementDays,
            @NotNull @Size(max = 60) List<@NotNull @Valid PpeSizeRequest> sizes, @NotNull Boolean active) {
        ItemData toData() { return data(name, kind, deliveryUnit, hasCa, mustReturn, replacementDays, sizes); }
    }

    public record PpeMinimumStockRequest(@NotNull UUID warehouseId,
            @Min(1) @Max(1000000) @Schema(description = "Null removes the minimum.") Integer minimumQuantity) { }

    public record PpeInitialCountRequest(@NotNull UUID operationId, @NotEmpty @Size(max = 100) List<@NotNull @Valid Line> lines) {
        @Schema(name = "PpeInitialCountLineRequest")
        public record Line(@NotNull UUID sizeId, @NotNull @Min(1) @Max(1000000) Integer quantity, @Size(max = 60) String lotCode,
                @Size(max = 20) String caNumber, LocalDate caExpiresOn, LocalDate manufacturerExpiresOn) { }

        List<InitialLine> toLines() {
            return lines.stream().map(line -> new InitialLine(line.sizeId(), line.quantity(),
                    new PpeLotIdentity(line.lotCode(), line.caNumber(), line.caExpiresOn(), line.manufacturerExpiresOn()))).toList();
        }
    }

    public record PpeStockCountRequest(@NotNull UUID operationId,
            @Size(max = 500) @Schema(description = "Required when any counted quantity differs from the balance.") String reason,
            @NotEmpty @Size(max = 200) List<@NotNull @Valid Line> lines) {
        @Schema(name = "PpeStockCountLineRequest")
        public record Line(@NotNull UUID lotId, @Schema(description = "Cost owner exactly as returned by the stock row; null is the general stock.") UUID costWorkId,
                @Schema(description = "As returned by the stock row; absent means new material.") Boolean used,
                @NotNull @Min(0) @Max(1000000) @Schema(description = "Balance the person saw. A different current balance returns 409 and saves nothing.") Integer expectedQuantity,
                @NotNull @Min(0) @Max(1000000) Integer countedQuantity) { }

        List<CountLine> toLines() {
            return lines.stream().map(line -> new CountLine(line.lotId(), line.costWorkId(), Boolean.TRUE.equals(line.used()), line.expectedQuantity(), line.countedQuantity())).toList();
        }
    }

    public record PpePurchaseCreateRequest(@NotNull UUID operationId, @NotNull UUID warehouseId,
            @Schema(description = "Cost owner. Null is the general company stock, even when the warehouse is inside a work.") UUID costWorkId,
            UUID supplierId, @Size(max = 255) @Schema(description = "Free name when the supplier is not registered. Exactly one of supplierId and supplierName.") String supplierName,
            @NotNull LocalDate boughtOn, @NotBlank @Size(max = 150) String boughtBy, @Size(max = 60) String documentNumber,
            @NotBlank @Pattern(regexp = MONEY) @Digits(integer = 13, fraction = 2) @JsonDeserialize(using = StrictDecimalStringDeserializer.class)
            @Schema(type = "string", format = "decimal", pattern = MONEY, example = "0.00") String freightAmount,
            @NotBlank @Pattern(regexp = MONEY) @Digits(integer = 13, fraction = 2) @JsonDeserialize(using = StrictDecimalStringDeserializer.class)
            @Schema(type = "string", format = "decimal", pattern = MONEY, example = "0.00") String discountAmount,
            @NotEmpty @Size(max = 100) List<@NotNull @Valid Line> lines,
            @Valid @Schema(description = "Null leaves the purchase awaiting finance.") PpePurchasePaymentRequest payment) {
        @Schema(name = "PpePurchaseLineRequest")
        public record Line(@NotNull UUID sizeId,
                @NotNull @Min(1) @Max(1000000) @Schema(description = "Delivery units (pieces or pairs), already converted from boxes.") Integer quantity,
                @NotBlank @Pattern(regexp = MONEY) @Digits(integer = 13, fraction = 2) @JsonDeserialize(using = StrictDecimalStringDeserializer.class)
                @Schema(type = "string", format = "decimal", pattern = MONEY, example = "150.00", description = "Total of the line, before freight and discount.") String amount,
                @Size(max = 60) String lotCode, @Size(max = 20) String caNumber, LocalDate caExpiresOn, LocalDate manufacturerExpiresOn) { }

        PpePurchaseCommand toCommand() {
            return new PpePurchaseCommand(operationId, warehouseId, costWorkId, supplierId, supplierName, boughtOn, boughtBy, documentNumber,
                    new BigDecimal(freightAmount), new BigDecimal(discountAmount),
                    lines.stream().map(line -> new PpePurchaseCommand.Line(line.sizeId(), line.quantity(), new BigDecimal(line.amount()),
                            new PpeLotIdentity(line.lotCode(), line.caNumber(), line.caExpiresOn(), line.manufacturerExpiresOn()))).toList(),
                    payment == null ? null : payment.toChoice());
        }
    }

    public record PpePurchasePaymentRequest(
            @Schema(description = "Identifies the payment chosen after the purchase, so a resend does not create another payable.") UUID operationId,
            @NotNull @Schema(description = "PAID creates the payable and its settlement; TO_PAY creates open titles; EXISTING links a registered payable.") PpePaymentMode mode,
            LocalDate paidOn, PayablePaymentMethod paymentMethod, @Size(max = 60) List<@NotNull @Valid Installment> installments,
            UUID payableId, @Size(max = 1000) String justification) {
        @Schema(name = "PpePurchaseInstallmentRequest")
        public record Installment(@NotNull LocalDate dueOn,
                @NotBlank @Pattern(regexp = MONEY) @Digits(integer = 13, fraction = 2) @JsonDeserialize(using = StrictDecimalStringDeserializer.class)
                @Schema(type = "string", format = "decimal", pattern = MONEY, example = "150.00") String amount) { }

        PpePurchaseCommand.Payment toChoice() {
            return new PpePurchaseCommand.Payment(operationId, mode, paidOn, paymentMethod, installments == null ? List.of() : installments.stream()
                    .map(line -> new PpePurchaseCommand.Installment(line.dueOn(), new BigDecimal(line.amount()))).toList(), payableId, justification);
        }
    }

    public record PpePurchaseCancelRequest(@NotBlank @Size(max = 500) String reason) { }

    private static ItemData data(String name, PpeKind kind, PpeDeliveryUnit unit, boolean hasCa, boolean mustReturn, Integer days,
                                 List<PpeSizeRequest> sizes) {
        return new ItemData(name, kind, unit, hasCa, mustReturn, days, sizes.stream().map(size -> new SizeData(size.id(), size.label())).toList());
    }
}
