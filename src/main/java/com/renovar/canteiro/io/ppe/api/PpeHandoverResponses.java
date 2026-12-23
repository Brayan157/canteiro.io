package com.renovar.canteiro.io.ppe.api;

import com.renovar.canteiro.io.ppe.application.PpeHandoverService.HandoverView;
import com.renovar.canteiro.io.ppe.application.PpePeopleService.PersonDetail;
import com.renovar.canteiro.io.ppe.domain.PpeDeliveryUnit;
import com.renovar.canteiro.io.ppe.domain.PpeHandoverRepository.Item;
import com.renovar.canteiro.io.ppe.domain.PpeHandoverRepository.Return;
import com.renovar.canteiro.io.ppe.domain.PpeHandoverRepository.WaitingReturn;
import com.renovar.canteiro.io.ppe.domain.PpePeopleRepository.Person;
import com.renovar.canteiro.io.ppe.domain.PpePeopleRepository.PersonRow;
import com.renovar.canteiro.io.ppe.domain.PpePersonType;
import com.renovar.canteiro.io.ppe.domain.PpeReturnDestination;
import com.renovar.canteiro.io.ppe.domain.PpeReturnReason;
import com.renovar.canteiro.io.ppe.domain.PpeReturnResolution;
import com.renovar.canteiro.io.ppe.domain.PpeSignatureMethod;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public final class PpeHandoverResponses {
    private PpeHandoverResponses() { }

    @Schema(description = "Only what the sheet shows. Never document, pay or health data. version exists only for EXTERNAL.")
    public record PpePersonResponse(PpePersonType type, UUID id, String name, String registrationNumber, String jobTitle, String employerName,
            UUID workId, String workName, boolean active, Long version) {
        static PpePersonResponse from(Person p) {
            return new PpePersonResponse(p.type(), p.id(), p.name(), p.registrationNumber(), p.jobTitle(), p.employerName(), p.workId(), p.workName(),
                    p.active(), p.version());
        }
    }

    public record PpePersonSummaryResponse(PpePersonResponse person, @Schema(description = "Delivered lines not fully returned.") int heldItems,
            int pendingSignatures) {
        static PpePersonSummaryResponse from(PersonRow row) {
            return new PpePersonSummaryResponse(PpePersonResponse.from(row.person()), row.heldItems(), row.pendingSignatures());
        }
    }

    public record PpePersonDetailResponse(PpePersonResponse person, List<PpeHandoverItemResponse> heldItems,
            @Schema(description = "Company business date, to compare with replaceBy.") LocalDate today) {
        static PpePersonDetailResponse from(PersonDetail detail) {
            return new PpePersonDetailResponse(PpePersonResponse.from(detail.person()),
                    detail.held().stream().map(item -> PpeHandoverItemResponse.from(item, List.of())).toList(), detail.today());
        }
    }

    public record PpeHandoverItemResponse(UUID id, UUID handoverId, LocalDate deliveredOn, String itemName, String sizeLabel, PpeDeliveryUnit deliveryUnit,
            boolean hasCa, boolean mustReturn, boolean used, int quantity, @Schema(description = "Still with the person.") int heldQuantity, String lotCode,
            String caNumber, LocalDate caExpiresOn, LocalDate manufacturerExpiresOn,
            @Schema(description = "Earliest of the company replacement term and the manufacturer expiry. Null when neither exists.") LocalDate replaceBy,
            List<PpeHandoverReturnResponse> returns) {
        static PpeHandoverItemResponse from(Item i, List<Return> returns) {
            return new PpeHandoverItemResponse(i.id(), i.handoverId(), i.occurredOn(), i.itemName(), i.sizeLabel(), i.deliveryUnit(), i.hasCa(), i.mustReturn(),
                    i.used(), i.quantity(), i.held(), i.lotCode(), i.caNumber(), i.caExpiresOn(), i.manufacturerExpiresOn(), i.replaceBy(),
                    returns.stream().map(PpeHandoverReturnResponse::from).toList());
        }
    }

    public record PpeHandoverReturnResponse(UUID id, UUID handoverId, UUID itemId, String itemName, String sizeLabel, PpeDeliveryUnit deliveryUnit,
            int quantity, LocalDate returnedOn, PpeReturnReason reason, PpeReturnDestination destination, String note,
            @Schema(description = "Null while RETURNED material waits for cleaning confirmation.") PpeReturnResolution resolution) {
        static PpeHandoverReturnResponse from(Return r) {
            return new PpeHandoverReturnResponse(r.id(), r.handoverId(), r.itemId(), r.itemName(), r.sizeLabel(), r.deliveryUnit(), r.quantity(), r.occurredOn(),
                    r.reason(), r.destination(), r.note(), r.resolution());
        }
    }

    @Schema(description = "items were delivered in this act, each with its later returns. returns were recorded in this act. signatureMethod null means pending.")
    public record PpeHandoverResponse(UUID id, PpePersonResponse person, boolean previous, UUID warehouseId, String warehouseName, UUID workId, String workName,
            LocalDate occurredOn, String recordedByName, Instant recordedAt, Instant cancelledAt, String cancelReason, PpeSignatureMethod signatureMethod,
            String signatureContentType, Instant signedAt, List<PpeHandoverItemResponse> items, List<PpeHandoverReturnResponse> returns) {
        static PpeHandoverResponse from(HandoverView view) {
            var h = view.handover();
            return new PpeHandoverResponse(h.id(), PpePersonResponse.from(view.person()), h.previous(), h.warehouseId(), h.warehouseName(), h.workId(), h.workName(),
                    h.occurredOn(), h.recordedByName(), h.recordedAt(), h.cancelledAt(), h.cancelReason(), h.signatureMethod(), h.signatureContentType(), h.signedAt(),
                    view.items().stream().map(item -> PpeHandoverItemResponse.from(item.item(), item.returns())).toList(),
                    view.returns().stream().map(PpeHandoverReturnResponse::from).toList());
        }
    }

    public record PpeWaitingReturnResponse(UUID id, String personName, String itemName, String sizeLabel, PpeDeliveryUnit deliveryUnit, int quantity,
            LocalDate returnedOn, String warehouseName, String note) {
        static PpeWaitingReturnResponse from(WaitingReturn r) {
            return new PpeWaitingReturnResponse(r.id(), r.personName(), r.itemName(), r.sizeLabel(), r.deliveryUnit(), r.quantity(), r.returnedOn(),
                    r.warehouseName(), r.note());
        }
    }

    public record PpeItemPhotoResponse(UUID photoId) { }
}
