package com.renovar.canteiro.io.ppe.domain;

import org.springframework.data.domain.Page;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Atos de entrega e devolução. Nada é apagado: o erro é cancelado com motivo. */
public interface PpeHandoverRepository {
    void insert(UUID company, NewHandover handover);
    void insertItem(UUID company, UUID handoverId, int position, NewItem item);
    void insertReturn(UUID company, UUID handoverId, NewReturn returned);
    Optional<UUID> byOperation(UUID company, UUID operationId);

    Optional<Handover> handover(UUID company, UUID id);
    /** Trava o ato. Assinar, conferir a devolução e cancelar passam por aqui. */
    void lockHandover(UUID company, UUID id);
    void cancel(UUID company, UUID id, UUID by, Instant at, String reason);
    Page<Handover> handovers(UUID company, PpePersonType type, UUID personId, int page, int size);
    /** Atos válidos da pessoa: todos, ou os que tiveram entrega ou devolução no período. */
    List<Handover> forSheet(UUID company, PpePersonType type, UUID personId, LocalDate from, LocalDate through);

    /** Trava os itens entregues em ordem fixa e devolve quanto ainda está com a pessoa. */
    List<Item> lockItems(UUID company, Collection<UUID> itemIds);
    List<Item> itemsOf(UUID company, Collection<UUID> handoverIds);
    List<Item> held(UUID company, PpePersonType type, UUID personId);
    /** Devoluções destes itens (só de atos válidos) e devoluções registradas nestes atos. */
    List<Return> returnsOf(UUID company, Collection<UUID> itemIds, Collection<UUID> handoverIds);
    Optional<Return> returned(UUID company, UUID returnId);
    Page<WaitingReturn> awaitingCleaning(PpeScope scope, int page, int size);
    void resolve(UUID company, UUID returnId, PpeReturnResolution resolution, UUID lotId, UUID by, Instant at);

    Optional<Signature> signature(UUID company, UUID handoverId);
    void insertSignature(UUID company, UUID handoverId, Signature signature, UUID by);

    record NewHandover(UUID id, UUID operationId, PpePersonType personType, UUID personId, boolean previous, UUID warehouseId,
                       UUID workId, LocalDate occurredOn, UUID recordedBy, Instant recordedAt) { }

    /** Com lote, o CA e as validades vêm dele; sem lote, é o que a pessoa já tinha e vêm da identidade. */
    record NewItem(UUID id, UUID sizeId, UUID lotId, UUID costWorkId, boolean used, int quantity, String lotCode, String caNumber,
                   LocalDate caExpiresOn, LocalDate manufacturerExpiresOn) { }

    record NewReturn(UUID id, UUID itemId, int quantity, PpeReturnReason reason, PpeReturnDestination destination, String note) { }

    record Handover(UUID id, PpePersonType personType, UUID personId, boolean previous, UUID warehouseId, String warehouseName,
                    UUID workId, String workName, LocalDate occurredOn, String recordedByName, Instant recordedAt, Instant cancelledAt,
                    String cancelReason, PpeSignatureMethod signatureMethod, String signatureContentType, Instant signedAt) {
        public boolean cancelled() { return cancelledAt != null; }
    }

    record Item(UUID id, UUID handoverId, LocalDate occurredOn, boolean cancelled, PpePersonType personType, UUID personId, UUID sizeId,
                String itemName, String sizeLabel, PpeDeliveryUnit deliveryUnit, boolean hasCa, boolean mustReturn, Integer replacementDays,
                UUID lotId, UUID costWorkId, boolean used, int quantity, int held, String lotCode, String caNumber, LocalDate caExpiresOn,
                LocalDate manufacturerExpiresOn) {
        /** O que chegar primeiro: prazo de troca da empresa ou validade do fabricante. */
        public LocalDate replaceBy() {
            LocalDate term = replacementDays == null ? null : occurredOn.plusDays(replacementDays);
            if (term == null) return manufacturerExpiresOn;
            return manufacturerExpiresOn == null || term.isBefore(manufacturerExpiresOn) ? term : manufacturerExpiresOn;
        }
    }

    record Return(UUID id, UUID handoverId, LocalDate occurredOn, boolean cancelled, UUID itemId, String itemName, String sizeLabel,
                  PpeDeliveryUnit deliveryUnit, int quantity, PpeReturnReason reason, PpeReturnDestination destination, String note,
                  PpeReturnResolution resolution, UUID restockedLotId, UUID warehouseId) { }

    record WaitingReturn(UUID id, String personName, String itemName, String sizeLabel, PpeDeliveryUnit deliveryUnit, int quantity,
                         LocalDate returnedOn, String warehouseName, String note) { }

    record Signature(UUID id, int sequence, PpeSignatureMethod method, String contentType, int sizeBytes, String sha256, boolean encrypted,
                     Instant collectedAt) { }
}
