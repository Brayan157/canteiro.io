package com.renovar.canteiro.io.ppe.application;

import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.application.TenantResourceNotFoundException;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.access.domain.ChangeOperation;
import com.renovar.canteiro.io.payables.application.PayableCreateCommand;
import com.renovar.canteiro.io.payables.application.PayableService;
import com.renovar.canteiro.io.payables.application.PayableSettlementCommand;
import com.renovar.canteiro.io.payables.application.PayableSettlementService;
import com.renovar.canteiro.io.payables.domain.PayableFinancialScope;
import com.renovar.canteiro.io.payables.domain.PayableRepository;
import com.renovar.canteiro.io.ppe.domain.PpePaymentMode;
import com.renovar.canteiro.io.ppe.domain.PpePurchaseRepository;
import com.renovar.canteiro.io.ppe.domain.PpePurchaseRepository.Payment;
import com.renovar.canteiro.io.ppe.domain.PpePurchaseRepository.Purchase;
import com.renovar.canteiro.io.ppe.domain.PpeScope;
import com.renovar.canteiro.io.shared.domain.BusinessCalendar;
import com.renovar.canteiro.io.shared.domain.CurrencyCode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Leva a compra ao contas a pagar pelas operações oficiais dele, na mesma transação. As permissões, a aprovação e a
 * auditoria da conta são as do próprio contas a pagar. Compra de obra vira gasto da obra; estoque geral, da empresa.
 */
@Component
@RequiredArgsConstructor
class PpePurchasePayment {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private final PayableService payables;
    private final PayableSettlementService settlements;
    private final PayableRepository titles;
    private final PpePurchaseRepository purchases;
    private final AccessAuthorizationService authorization;
    private final BusinessCalendar calendar;
    private final Clock clock;

    void register(PpeScope scope, Purchase purchase, PpePurchaseCommand.Payment choice) {
        if (choice.mode() == PpePaymentMode.EXISTING) linkExisting(scope, purchase, choice);
        else createPayable(scope, purchase, choice);
    }

    private void createPayable(PpeScope scope, Purchase purchase, PpePurchaseCommand.Payment choice) {
        UUID company = scope.companyId();
        boolean paid = choice.mode() == PpePaymentMode.PAID;
        if (choice.payableId() != null) throw PpeAccess.invalid("Escolha criar a conta ou ligar a uma que já existe.");
        PpeAccess.requirePlausible(choice.paidOn());
        choice.installments().forEach(installment -> PpeAccess.requirePlausible(installment.dueOn()));
        List<PpePurchaseCommand.Installment> installments;
        if (paid) {
            if (choice.paidOn() == null || choice.paymentMethod() == null) throw PpeAccess.invalid("Informe a data e a forma do pagamento.");
            if (choice.paidOn().isAfter(calendar.today(company))) throw PpeAccess.invalid("A data do pagamento não pode ser futura.");
            if (!choice.installments().isEmpty()) throw PpeAccess.invalid("Compra já paga não tem parcelas em aberto.");
            installments = List.of(new PpePurchaseCommand.Installment(choice.paidOn(), purchase.totalAmount()));
        } else {
            if (choice.paidOn() != null || choice.paymentMethod() != null) throw PpeAccess.invalid("Conta em aberto não tem data nem forma de pagamento.");
            if (choice.installments().isEmpty()) throw PpeAccess.invalid("Informe o vencimento.");
            installments = choice.installments();
            var sum = installments.stream().map(PpePurchaseCommand.Installment::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
            if (sum.compareTo(purchase.totalAmount()) != 0) throw PpeAccess.invalid("A soma das parcelas precisa ser igual ao total da compra.");
        }
        String label = purchase.documentNumber() == null ? "Compra de EPI de " + purchase.boughtOn().format(DATE)
                : "Compra de EPI, nota " + purchase.documentNumber();
        var lines = new ArrayList<PayableCreateCommand.Title>();
        for (int index = 0; index < installments.size(); index++) {
            var installment = installments.get(index);
            String reference = installments.size() == 1 ? label : label + " (" + (index + 1) + "/" + installments.size() + ")";
            lines.add(new PayableCreateCommand.Title(reference, purchase.supplierId() == null ? "Fornecedor: " + purchase.supplierName() : null,
                    purchase.boughtOn(), installment.dueOn(), installment.amount()));
        }
        UUID operation = choice.operationId() == null ? UUID.randomUUID() : choice.operationId();
        purchases.insertPayment(company, purchase.id(), new Payment(choice.mode(), operation, null, choice.paidOn(),
                paid ? choice.paymentMethod().name() : null, scope.userId()), clock.instant());
        var result = payables.create(new PayableCreateCommand(operation,
                purchase.costWorkId() == null ? PayableFinancialScope.COMPANY : PayableFinancialScope.WORK, purchase.costWorkId(), null,
                purchase.supplierId(), purchases.epiCategory(company).orElse(null), CurrencyCode.BRL, lines, PpeAccess.text(choice.justification())));
        if (result.replay()) throw PpeAccess.conflict("PPE_OPERATION_CONFLICT", "Esta operação já foi usada em outra conta a pagar.");
        if (!paid || result.financialGroupId() == null || !maySettle()) return;
        var title = payables.createdGroupPositions(result.financialGroupId()).getFirst().payable();
        settlements.submit(new PayableSettlementCommand(UUID.randomUUID(), title.getId(), null, title.getOriginalAmount(),
                choice.paidOn(), choice.paymentMethod(), PpeAccess.text(choice.justification())));
    }

    private void linkExisting(PpeScope scope, Purchase purchase, PpePurchaseCommand.Payment choice) {
        UUID company = scope.companyId();
        authorization.requirePermission(AccessModule.PAYABLES, AccessAction.READ);
        authorization.requireChangeAuthorization(AccessModule.PAYABLES, ChangeOperation.CREATE);
        if (choice.payableId() == null) throw PpeAccess.invalid("Escolha a conta que já está lançada.");
        if (choice.paidOn() != null || choice.paymentMethod() != null || !choice.installments().isEmpty()) {
            throw PpeAccess.invalid("A conta que já existe mantém as próprias datas e pagamentos.");
        }
        var title = titles.findByIdAndCompanyId(choice.payableId(), company).orElseThrow(() -> new TenantResourceNotFoundException("Payable"));
        purchases.lockFinancialGroup(company, title.getFinancialGroupId());
        if (title.getTaxObligationId() != null) throw PpeAccess.conflict("PAYABLE_NOT_LINKABLE", "Uma conta de imposto não pode ser ligada a uma compra.");
        if (title.getCurrency() != CurrencyCode.BRL) throw PpeAccess.conflict("PAYABLE_NOT_LINKABLE", "A compra é em reais e a conta está em outra moeda.");
        if (!Objects.equals(title.getWorkId(), purchase.costWorkId())) {
            throw PpeAccess.conflict("PAYABLE_WORK_MISMATCH", purchase.costWorkId() == null
                    ? "Esta conta é de uma obra, mas a compra foi para o estoque geral."
                    : "Esta conta não é da obra que recebeu a compra.");
        }
        if (title.getSupplierId() != null && purchase.supplierId() != null && !title.getSupplierId().equals(purchase.supplierId())) {
            throw PpeAccess.conflict("PAYABLE_SUPPLIER_MISMATCH", "Esta conta é de outro fornecedor.");
        }
        var available = purchases.groupAmount(company, title.getFinancialGroupId())
                .subtract(purchases.linkedAmount(company, title.getFinancialGroupId(), purchase.id()));
        if (purchase.totalAmount().compareTo(available) > 0) {
            throw PpeAccess.conflict("PAYABLE_AMOUNT_EXCEEDED", "As compras ligadas a esta conta passariam do valor dela.");
        }
        purchases.insertPayment(company, purchase.id(), new Payment(PpePaymentMode.EXISTING, null, title.getFinancialGroupId(), null, null,
                scope.userId()), clock.instant());
    }

    /** Cancela a conta que nasceu com a compra, se nada foi pago. Conta que já existia só deixa de estar ligada. */
    void release(PpeScope scope, Purchase purchase, String reason) {
        if (purchase.paymentMode() == null || purchase.paymentMode() == PpePaymentMode.EXISTING || purchase.financialGroupId() == null) return;
        purchases.lockFinancialGroup(scope.companyId(), purchase.financialGroupId());
        if (purchases.linkedAmount(scope.companyId(), purchase.financialGroupId(), purchase.id()).signum() > 0) {
            throw PpeAccess.conflict("PAYABLE_SHARED", "A conta desta compra também está ligada a outra compra.");
        }
        payables.cancelUnpaidGroup(purchase.financialGroupId(), reason);
    }

    private boolean maySettle() {
        return authorization.hasPermission(AccessModule.PAYABLES, AccessAction.READ)
                && authorization.changeAuthorizationIfAllowed(AccessModule.PAYABLES, ChangeOperation.CREATE).isPresent();
    }
}
