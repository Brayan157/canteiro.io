package com.renovar.canteiro.io.ppe.application;

import com.renovar.canteiro.io.access.application.TenantResourceNotFoundException;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.ppe.application.PpeHandoverCommand.Delivery;
import com.renovar.canteiro.io.ppe.application.PpeHandoverCommand.Previous;
import com.renovar.canteiro.io.ppe.application.PpeHandoverCommand.Returned;
import com.renovar.canteiro.io.ppe.domain.PpeCatalogRepository;
import com.renovar.canteiro.io.ppe.domain.PpeDeliveryBlock;
import com.renovar.canteiro.io.ppe.domain.PpeHandoverRepository;
import com.renovar.canteiro.io.ppe.domain.PpeHandoverRepository.Handover;
import com.renovar.canteiro.io.ppe.domain.PpeHandoverRepository.Item;
import com.renovar.canteiro.io.ppe.domain.PpeHandoverRepository.NewHandover;
import com.renovar.canteiro.io.ppe.domain.PpeHandoverRepository.NewItem;
import com.renovar.canteiro.io.ppe.domain.PpeHandoverRepository.NewReturn;
import com.renovar.canteiro.io.ppe.domain.PpeHandoverRepository.Return;
import com.renovar.canteiro.io.ppe.domain.PpeHandoverRepository.WaitingReturn;
import com.renovar.canteiro.io.ppe.domain.PpeMovementKind;
import com.renovar.canteiro.io.ppe.domain.PpePeopleRepository;
import com.renovar.canteiro.io.ppe.domain.PpePeopleRepository.Person;
import com.renovar.canteiro.io.ppe.domain.PpePersonType;
import com.renovar.canteiro.io.ppe.domain.PpeReturnDestination;
import com.renovar.canteiro.io.ppe.domain.PpeReturnReason;
import com.renovar.canteiro.io.ppe.domain.PpeReturnResolution;
import com.renovar.canteiro.io.ppe.domain.PpeScope;
import com.renovar.canteiro.io.ppe.domain.PpeStockRepository;
import com.renovar.canteiro.io.ppe.domain.PpeStockRepository.Lot;
import com.renovar.canteiro.io.ppe.domain.PpeStockRepository.LotState;
import com.renovar.canteiro.io.ppe.domain.PpeStockRepository.Movement;
import com.renovar.canteiro.io.shared.domain.BusinessCalendar;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Entrega, troca e devolução. Travas sempre na mesma ordem: operação, almoxarifado, ato, itens entregues e lotes.
 */
@Service
@RequiredArgsConstructor
public class PpeHandoverService {
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private final PpeAccess access;
    private final PpeStockService stockService;
    private final PpePeopleService peopleService;
    private final PpePeopleRepository people;
    private final PpeCatalogRepository catalog;
    private final PpeStockRepository stock;
    private final PpeHandoverRepository handovers;
    private final AuditEventRecorder audit;
    private final BusinessCalendar calendar;
    private final Clock clock;

    @Transactional
    public Registered register(PpeHandoverCommand command) {
        var scope = access.require(AccessAction.DELIVER_PPE);
        UUID company = scope.companyId();
        if (stockService.replayed(company, command.operationId(), Arrays.asList("HANDOVER", command))) {
            UUID existing = handovers.byOperation(company, command.operationId())
                    .orElseThrow(() -> PpeAccess.conflict("PPE_OPERATION_CONFLICT", "Esta operação já foi enviada com outros dados."));
            return new Registered(view(scope, require(scope, existing)), true);
        }
        LocalDate today = calendar.today(company);
        requireCoherent(command, today);
        if (command.warehouseId() != null) stockService.requireWarehouse(scope, command.warehouseId(), true);
        people.lockPerson(company, command.personType(), command.personId());
        var person = peopleService.require(scope, command.personType(), command.personId());
        boolean delivers = !command.deliveries().isEmpty() || !command.previous().isEmpty();
        if (delivers && !person.active()) throw PpeAccess.conflict("PPE_PERSON_INACTIVE", person.name() + " está inativo e não pode receber EPI.");
        if (command.workId() == null && !scope.allWarehouses()) throw PpeAccess.invalid("Escolha a obra.");
        access.requireWork(catalog, scope, command.workId());

        Instant now = clock.instant();
        UUID id = UUID.randomUUID();
        requireReturnable(company, command);
        handovers.insert(company, new NewHandover(id, command.operationId(), command.personType(), command.personId(), !command.previous().isEmpty(),
                command.warehouseId(), command.workId(), command.occurredOn(), scope.userId(), now));
        deliver(scope, id, command, now);
        for (int index = 0; index < command.previous().size(); index++) {
            handovers.insertItem(company, id, index, previousItem(company, command.previous().get(index)));
        }
        for (Returned line : command.returns()) {
            handovers.insertReturn(company, id, new NewReturn(UUID.randomUUID(), line.itemId(), line.quantity(), line.reason(), line.destination(),
                    PpeAccess.text(line.note())));
        }
        audit.recordDirectAction(AuditModule.PPE, AuditAction.CREATE, "PpeHandover", id, null,
                Map.of("person", person.name(), "delivered", command.deliveries().size() + command.previous().size(), "returned", command.returns().size(),
                        "previous", !command.previous().isEmpty(), "occurredOn", command.occurredOn().toString()), null);
        return new Registered(view(scope, require(scope, id)), false);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public HandoverView detail(UUID id) {
        var scope = access.read();
        return view(scope, require(scope, id));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Page<HandoverView> history(PpePersonType type, UUID personId, int page, int size) {
        var scope = access.read();
        var person = peopleService.require(scope, type, personId);
        var rows = handovers.handovers(scope.companyId(), type, personId, page, size);
        var views = views(scope.companyId(), rows.getContent(), Map.of(personId, person)).iterator();
        return rows.map(row -> views.next());
    }

    /** Erro de lançamento: o estoque volta ao que era e o ato continua no histórico, fora da ficha. */
    @Transactional
    public HandoverView cancel(UUID id, String reason) {
        var scope = access.require(AccessAction.DELIVER_PPE);
        UUID company = scope.companyId();
        String explanation = reason.strip();
        UUID warehouse = require(scope, id).warehouseId();
        if (warehouse != null) catalog.lockWarehouse(company, warehouse, false);
        handovers.lockHandover(company, id);
        var handover = require(scope, id);
        if (handover.cancelled()) {
            if (explanation.equals(handover.cancelReason())) return view(scope, handover);
            throw PpeAccess.conflict("PPE_HANDOVER_CANCELLED", "Este registro já foi cancelado.");
        }
        var returned = handovers.returnsOf(company, List.of(), List.of(id));
        var delivered = handovers.itemsOf(company, List.of(id));
        var locked = new HashSet<UUID>();
        delivered.forEach(item -> locked.add(item.id()));
        returned.forEach(line -> locked.add(line.itemId()));
        var current = handovers.lockItems(company, locked);
        if (current.stream().anyMatch(item -> item.handoverId().equals(id) && item.held() < item.quantity())) {
            throw PpeAccess.conflict("PPE_HANDOVER_HAS_RETURNS", "Um EPI desta entrega já foi devolvido em outro registro. Cancele a devolução primeiro.");
        }
        var restocked = returned.stream().filter(line -> line.resolution() == PpeReturnResolution.RESTOCKED).toList();
        var stocked = delivered.stream().filter(item -> item.lotId() != null).toList();
        if (warehouse != null && (!stocked.isEmpty() || !restocked.isEmpty())) stockService.requireWarehouse(scope, warehouse, false);
        java.util.stream.Stream.concat(stocked.stream().map(Item::lotId), restocked.stream().map(Return::restockedLotId)).distinct().sorted()
                .forEach(lot -> stock.lockLot(company, lot));
        Instant now = clock.instant();
        LocalDate today = calendar.today(company);
        for (Item item : stocked) {
            stock.insertMovement(company, new Movement(UUID.randomUUID(), id, PpeMovementKind.DELIVERY_CANCEL, warehouse, item.lotId(), item.costWorkId(),
                    item.used(), item.quantity(), today, explanation, scope.userId(), now));
        }
        for (Return line : restocked) {
            if (stock.balance(company, line.restockedLotId(), warehouse, null, true) < line.quantity()) {
                throw PpeAccess.conflict("PPE_RETURN_ALREADY_USED", line.itemName() + " devolvido aqui já saiu do estoque de novo. Este registro não pode ser cancelado.");
            }
            stock.insertMovement(company, new Movement(UUID.randomUUID(), id, PpeMovementKind.RETURN_CANCEL, warehouse, line.restockedLotId(), null,
                    true, -line.quantity(), today, explanation, scope.userId(), now));
        }
        handovers.cancel(company, id, scope.userId(), now, explanation);
        audit.recordDirectAction(AuditModule.PPE, AuditAction.CANCEL, "PpeHandover", id, null,
                Map.of("delivered", delivered.size(), "returned", returned.size(), "reason", explanation), null);
        return view(scope, require(scope, id));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Page<WaitingReturn> awaitingCleaning(int page, int size) {
        return handovers.awaitingCleaning(access.read(), page, size);
    }

    /** Alguém conferiu o que voltou: higienizado e de volta ao estoque como usado, ou descartado. */
    @Transactional
    public void resolve(UUID returnId, PpeReturnResolution resolution) {
        var scope = access.require(AccessAction.DELIVER_PPE);
        UUID company = scope.companyId();
        var found = requireReturn(company, returnId);
        catalog.warehouse(scope, found.warehouseId()).orElseThrow(() -> new TenantResourceNotFoundException("PPE return"));
        stockService.requireWarehouse(scope, found.warehouseId(), true);
        handovers.lockHandover(company, found.handoverId());
        var returned = requireReturn(company, returnId);
        if (returned.cancelled()) throw PpeAccess.conflict("PPE_HANDOVER_CANCELLED", "Esta devolução foi cancelada.");
        if (returned.resolution() == resolution) return;
        if (returned.resolution() != null) throw PpeAccess.conflict("PPE_RETURN_RESOLVED", "Outra pessoa já conferiu esta devolução.");
        Instant now = clock.instant();
        LocalDate today = calendar.today(company);
        UUID lot = resolution == PpeReturnResolution.RESTOCKED ? usedLot(company, returned, today, now) : null;
        if (lot != null) {
            stock.lockLot(company, lot);
            stock.insertMovement(company, new Movement(UUID.randomUUID(), returnId, PpeMovementKind.RETURN, returned.warehouseId(), lot, null, true,
                    returned.quantity(), today, null, scope.userId(), now));
        }
        handovers.resolve(company, returnId, resolution, lot, scope.userId(), now);
        audit.recordDirectAction(AuditModule.PPE, AuditAction.UPDATE, "PpeReturn", returnId, null,
                Map.of("resolution", resolution.name(), "quantity", returned.quantity()), null);
    }

    /** Ato existente de uma pessoa ao alcance do usuário. */
    Handover require(PpeScope scope, UUID id) {
        var handover = handovers.handover(scope.companyId(), id).orElseThrow(() -> new TenantResourceNotFoundException("PPE handover"));
        peopleService.require(scope, handover.personType(), handover.personId());
        return handover;
    }

    HandoverView view(PpeScope scope, Handover handover) {
        var person = peopleService.require(scope, handover.personType(), handover.personId());
        return views(scope.companyId(), List.of(handover), Map.of(person.id(), person)).getFirst();
    }

    List<HandoverView> views(UUID company, List<Handover> rows, Map<UUID, Person> persons) {
        var ids = rows.stream().map(Handover::id).toList();
        var items = handovers.itemsOf(company, ids);
        var returns = handovers.returnsOf(company, items.stream().map(Item::id).toList(), ids);
        return rows.stream().map(row -> new HandoverView(row, persons.get(row.personId()),
                items.stream().filter(item -> item.handoverId().equals(row.id())).map(item -> new ItemView(item,
                        returns.stream().filter(line -> line.itemId().equals(item.id()) && !line.cancelled()).toList())).toList(),
                returns.stream().filter(line -> line.handoverId().equals(row.id())).toList())).toList();
    }

    private void deliver(PpeScope scope, UUID id, PpeHandoverCommand command, Instant now) {
        UUID company = scope.companyId();
        // Ordem fixa das travas: duas entregas simultâneas não se bloqueiam em círculo.
        Map<UUID, LotState> lots = command.deliveries().stream().map(Delivery::lotId).distinct().sorted()
                .map(lot -> stock.lockLot(company, lot).orElseThrow(() -> new TenantResourceNotFoundException("PPE lot")))
                .collect(Collectors.toMap(LotState::id, Function.identity()));
        for (int index = 0; index < command.deliveries().size(); index++) {
            Delivery line = command.deliveries().get(index);
            var lot = lots.get(line.lotId());
            requireDeliverable(lot, line, command);
            int balance = stock.balance(company, line.lotId(), command.warehouseId(), line.costWorkId(), line.used());
            if (balance < line.quantity()) {
                throw PpeAccess.conflict("PPE_STOCK_INSUFFICIENT", balance == 0 ? "Não há mais saldo de " + lot.itemName() + " neste almoxarifado."
                        : "Só há " + balance + " de " + lot.itemName() + " neste almoxarifado.");
            }
            handovers.insertItem(company, id, index, new NewItem(UUID.randomUUID(), lot.sizeId(), lot.id(), line.costWorkId(), line.used(), line.quantity(),
                    null, null, null, null));
            stock.insertMovement(company, new Movement(UUID.randomUUID(), id, PpeMovementKind.DELIVERY, command.warehouseId(), lot.id(), line.costWorkId(),
                    line.used(), -line.quantity(), command.occurredOn(), null, scope.userId(), now));
        }
    }

    private static void requireDeliverable(LotState lot, Delivery line, PpeHandoverCommand command) {
        if (lot.purchaseCancelled()) throw PpeAccess.conflict("PPE_PURCHASE_CANCELLED", "A compra deste lote de " + lot.itemName() + " foi cancelada.");
        if (command.occurredOn().isBefore(lot.enteredOn())) {
            throw PpeAccess.invalid(lot.itemName() + " entrou no estoque em " + DAY.format(lot.enteredOn()) + ". A entrega não pode ser antes disso.");
        }
        var block = PpeDeliveryBlock.of(lot.purchaseId() != null, lot.enteredOn(), lot.caExpiresOn(), lot.manufacturerExpiresOn(), command.occurredOn());
        if (block == PpeDeliveryBlock.MANUFACTURER_EXPIRED) {
            throw PpeAccess.conflict("PPE_LOT_BLOCKED", lot.itemName() + " venceu em " + DAY.format(lot.manufacturerExpiresOn()) + " e não pode ser entregue.");
        }
        if (block != null) throw PpeAccess.conflict("PPE_LOT_BLOCKED", "O CA de " + lot.itemName() + " já estava vencido na compra. Este lote não pode ser entregue.");
        if (line.costWorkId() != null && !line.costWorkId().equals(command.workId())) {
            throw PpeAccess.conflict("PPE_COST_WORK_MISMATCH", lot.itemName() + " foi comprado para "
                    + (lot.costWorkName() == null ? "outra obra" : "a obra " + lot.costWorkName()) + ". Escolha essa obra ou use outro lote.");
        }
    }

    private void requireReturnable(UUID company, PpeHandoverCommand command) {
        var items = handovers.lockItems(company, command.returns().stream().map(Returned::itemId).collect(Collectors.toSet())).stream()
                .collect(Collectors.toMap(Item::id, Function.identity()));
        command.returns().stream().collect(Collectors.groupingBy(Returned::itemId, Collectors.summingInt(Returned::quantity))).forEach((itemId, quantity) -> {
            var item = items.get(itemId);
            if (item == null || item.cancelled() || item.personType() != command.personType() || !item.personId().equals(command.personId())) {
                throw new TenantResourceNotFoundException("PPE delivered item");
            }
            if (item.held() < quantity) {
                throw PpeAccess.conflict("PPE_RETURN_EXCEEDS_HELD", item.held() == 0 ? item.itemName() + " já foi devolvido."
                        : "A pessoa está com " + item.held() + " de " + item.itemName() + ". Não dá para devolver mais que isso.");
            }
            if (command.occurredOn().isBefore(item.occurredOn())) {
                throw PpeAccess.invalid(item.itemName() + " foi entregue em " + DAY.format(item.occurredOn()) + ". A devolução não pode ser antes disso.");
            }
        });
    }

    private NewItem previousItem(UUID company, Previous line) {
        var identity = line.identity().normalized(stockService.requireSize(company, line.sizeId()), false);
        return new NewItem(UUID.randomUUID(), line.sizeId(), null, null, false, line.quantity(), identity.lotCode(), identity.caNumber(),
                identity.caExpiresOn(), identity.manufacturerExpiresOn());
    }

    /** O usado volta ao lote de origem. O que a pessoa já tinha não veio de um lote: entra em um novo, sem valor. */
    private UUID usedLot(UUID company, Return returned, LocalDate today, Instant now) {
        var item = handovers.lockItems(company, List.of(returned.itemId())).getFirst();
        if (item.lotId() != null) return item.lotId();
        stockService.requireSize(company, item.sizeId());
        var lot = new Lot(UUID.randomUUID(), item.sizeId(), null, item.lotCode(), item.caNumber(), item.caExpiresOn(), item.manufacturerExpiresOn(),
                today, returned.quantity(), null, null);
        stock.insertLot(company, lot, now);
        return lot.id();
    }

    private Return requireReturn(UUID company, UUID id) {
        return handovers.returned(company, id).filter(line -> line.destination() == PpeReturnDestination.RETURNED)
                .orElseThrow(() -> new TenantResourceNotFoundException("PPE return"));
    }

    private static void requireCoherent(PpeHandoverCommand command, LocalDate today) {
        PpeAccess.requirePlausible(command.occurredOn());
        if (command.occurredOn().isAfter(today)) throw PpeAccess.invalid("A data não pode ser no futuro.");
        if (command.deliveries().isEmpty() && command.previous().isEmpty() && command.returns().isEmpty()) {
            throw PpeAccess.invalid("Escolha pelo menos um EPI.");
        }
        if (!command.previous().isEmpty() && (!command.deliveries().isEmpty() || !command.returns().isEmpty() || command.warehouseId() != null)) {
            throw PpeAccess.invalid("Lance o que a pessoa já tinha separado das entregas do estoque.");
        }
        boolean goesBack = command.returns().stream().anyMatch(line -> line.destination() == PpeReturnDestination.RETURNED);
        if (command.warehouseId() == null && (!command.deliveries().isEmpty() || goesBack)) throw PpeAccess.invalid("Escolha o almoxarifado.");
        requireDistinct(command.deliveries().stream().map(line -> Arrays.asList(line.lotId(), line.costWorkId(), line.used())).toList());
        for (Returned line : command.returns()) {
            if ((line.reason() == PpeReturnReason.LOSS) != (line.destination() == PpeReturnDestination.LOST)) {
                throw PpeAccess.invalid("Quando o motivo é perda, o destino é perdido.");
            }
        }
    }

    private static void requireDistinct(Collection<?> values) {
        if (new HashSet<>(values).size() != values.size()) throw PpeAccess.invalid("O mesmo lote aparece duas vezes. Junte as quantidades.");
    }

    public record ItemView(Item item, List<Return> returns) { }

    /** {@code returns} são as devoluções registradas neste ato; em cada item estão as que ele teve depois. */
    public record HandoverView(Handover handover, Person person, List<ItemView> items, List<Return> returns) { }

    public record Registered(HandoverView view, boolean replay) { }
}
