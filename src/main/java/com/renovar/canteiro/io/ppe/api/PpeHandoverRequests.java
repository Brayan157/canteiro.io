package com.renovar.canteiro.io.ppe.api;

import com.renovar.canteiro.io.ppe.application.PpeHandoverCommand;
import com.renovar.canteiro.io.ppe.application.PpeLotIdentity;
import com.renovar.canteiro.io.ppe.application.PpePeopleService.ExternalData;
import com.renovar.canteiro.io.ppe.domain.PpePersonType;
import com.renovar.canteiro.io.ppe.domain.PpeReturnDestination;
import com.renovar.canteiro.io.ppe.domain.PpeReturnReason;
import com.renovar.canteiro.io.ppe.domain.PpeReturnResolution;
import com.renovar.canteiro.io.ppe.domain.PpeSignatureMethod;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public final class PpeHandoverRequests {
    private PpeHandoverRequests() { }

    public record PpeExternalPersonCreateRequest(@NotBlank @Size(max = 150) String name, @Size(max = 150) String jobTitle,
            @Size(max = 150) @Schema(description = "Company the person works for, when outsourced.") String employerName,
            @Schema(description = "Required without PPE.ACCESS_ALL_WAREHOUSES.") UUID workId) {
        ExternalData toData() { return new ExternalData(name, jobTitle, employerName, workId); }
    }

    public record PpeExternalPersonUpdateRequest(@NotNull @Min(0) Long expectedVersion, @NotBlank @Size(max = 150) String name,
            @Size(max = 150) String jobTitle, @Size(max = 150) String employerName, UUID workId, @NotNull Boolean active) {
        ExternalData toData() { return new ExternalData(name, jobTitle, employerName, workId); }
    }

    @Schema(description = "One act with one person. Send deliveries and returns together for an exchange. previousItems records what the person "
            + "already had before the system: no warehouse, no stock change, and it cannot be mixed with the other lists.")
    public record PpeHandoverCreateRequest(@NotNull UUID operationId, @NotNull PpePersonType personType, @NotNull UUID personId,
            @Schema(description = "Required to deliver or to receive something back in good condition.") UUID warehouseId,
            @Schema(description = "Required without PPE.ACCESS_ALL_WAREHOUSES.") UUID workId, @NotNull LocalDate occurredOn,
            @Size(max = 50) List<@NotNull @Valid PpeDeliveryLineRequest> deliveries, @Size(max = 50) List<@NotNull @Valid PpePreviousItemRequest> previousItems,
            @Size(max = 50) List<@NotNull @Valid PpeReturnLineRequest> returns) {
        PpeHandoverCommand toCommand() {
            return new PpeHandoverCommand(operationId, personType, personId, warehouseId, workId, occurredOn,
                    list(deliveries).stream().map(line -> new PpeHandoverCommand.Delivery(line.lotId(), line.costWorkId(), Boolean.TRUE.equals(line.used()),
                            line.quantity())).toList(),
                    list(previousItems).stream().map(line -> new PpeHandoverCommand.Previous(line.sizeId(), line.quantity(),
                            new PpeLotIdentity(line.lotCode(), line.caNumber(), line.caExpiresOn(), line.manufacturerExpiresOn()))).toList(),
                    list(returns).stream().map(line -> new PpeHandoverCommand.Returned(line.itemId(), line.quantity(), line.reason(), line.destination(),
                            line.note())).toList());
        }
    }

    public record PpeDeliveryLineRequest(@NotNull UUID lotId, @Schema(description = "As returned by the stock row.") UUID costWorkId,
            @Schema(description = "As returned by the stock row; absent means new material.") Boolean used, @NotNull @Min(1) @Max(10000) Integer quantity) { }

    public record PpePreviousItemRequest(@NotNull UUID sizeId, @NotNull @Min(1) @Max(10000) Integer quantity, @Size(max = 60) String lotCode,
            @Size(max = 20) String caNumber, LocalDate caExpiresOn, LocalDate manufacturerExpiresOn) { }

    public record PpeReturnLineRequest(@NotNull @Schema(description = "Delivered item, from the person's held items.") UUID itemId,
            @NotNull @Min(1) @Max(10000) Integer quantity, @NotNull PpeReturnReason reason,
            @NotNull @Schema(description = "RETURNED waits for someone to confirm it is clean. LOST is used only with reason LOSS.") PpeReturnDestination destination,
            @Size(max = 500) String note) { }

    public record PpeHandoverCancelRequest(@NotBlank @Size(max = 500) String reason) { }

    public record PpeReturnResolveRequest(@NotNull @Schema(description = "RESTOCKED confirms it is clean and puts it back as used stock.")
            PpeReturnResolution resolution) { }

    public record PpeSignatureUploadRequest(@NotNull PpeSignatureMethod method, @NotNull @Schema(type = "string", format = "binary") MultipartFile file) { }

    public record PpeItemPhotoUploadRequest(@NotNull @Schema(type = "string", format = "binary") MultipartFile file) { }

    private static <T> List<T> list(List<T> values) { return values == null ? List.of() : values; }
}
