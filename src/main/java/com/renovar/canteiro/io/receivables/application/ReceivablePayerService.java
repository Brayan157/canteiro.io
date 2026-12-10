package com.renovar.canteiro.io.receivables.application;

import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.application.TenantResourceNotFoundException;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.access.domain.ChangeAuthorizationMode;
import com.renovar.canteiro.io.access.domain.ChangeOperation;
import com.renovar.canteiro.io.contracts.application.ContractAuthorizedTomadorService;
import com.renovar.canteiro.io.customers.domain.FinalCustomerRepository;
import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.receivables.domain.ReceivablePayerTarget;
import com.renovar.canteiro.io.receivables.domain.ReceivableReadProjection;
import com.renovar.canteiro.io.receivables.domain.ReceivableRepository;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import com.renovar.canteiro.io.tenancy.application.TenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Quem paga o título. Vazio = cliente da obra. Quando a NF vai para uma empresa autorizada no contrato,
 * o título passa a ser cobrado dela. Quem tem alçada direta troca sem pedido de aprovação; tudo fica na auditoria.
 */
@Service
@RequiredArgsConstructor
public class ReceivablePayerService {
    public static final String SOURCE_INVOICE_XML = "INVOICE_XML";
    public static final String SOURCE_MANUAL = "MANUAL";

    private final TenantContextHolder tenants;
    private final AccessAuthorizationService authorization;
    private final ReceivableRepository receivables;
    private final ContractAuthorizedTomadorService tomadores;
    private final FinalCustomerRepository customers;
    private final AuditEventRecorder audit;

    @Transactional
    public ReceivableReadProjection change(UUID receivableId, UUID customerId, String justification) {
        authorization.requirePermission(AccessModule.RECEIVABLES, AccessAction.READ);
        if (authorization.requireChangeAuthorization(AccessModule.RECEIVABLES, ChangeOperation.UPDATE) != ChangeAuthorizationMode.DIRECT) {
            throw new AccessDeniedException("Trocar quem paga o título exige permissão direta de alterar contas a receber.");
        }
        UUID companyId = tenants.requireCurrentTenant().companyId();
        String reason = justification == null ? "" : justification.strip();
        if (reason.length() < 10 || reason.length() > 500) {
            throw new IllegalArgumentException("Explique a troca do pagador em 10 a 500 caracteres.");
        }
        ReceivablePayerTarget target = receivables.findPayerTarget(companyId, receivableId)
                .orElseThrow(() -> new TenantResourceNotFoundException("Receivable"));
        if (target.closedForChanges()) {
            throw conflict("Título cancelado ou renegociado não muda de pagador.", "RECEIVABLE_PAYER_CLOSED");
        }
        UUID payer = null;
        if (customerId != null && !customerId.equals(target.workCustomerId())) {
            boolean authorized = tomadores.activeTomadores(companyId, target.contractId()).values().stream()
                    .anyMatch(t -> t.customerId().equals(customerId));
            if (!authorized) {
                throw conflict("Só o cliente da obra ou uma empresa autorizada a receber NF deste contrato pode pagar o título.",
                        "RECEIVABLE_PAYER_NOT_AUTHORIZED");
            }
            payer = customerId;
        }
        if (!Objects.equals(payer, target.payerCustomerId())) {
            receivables.updatePayer(companyId, receivableId, payer, SOURCE_MANUAL);
            record(companyId, target, payer, "change-receivable-payer", Map.of("justification", reason));
        }
        return receivables.findReadByIdAndCompanyId(receivableId, companyId)
                .orElseThrow(() -> new TenantResourceNotFoundException("Receivable"));
    }

    /**
     * Ao confirmar o XML: se a NF foi para uma empresa autorizada no contrato, os títulos dessa NF passam a ser pagos por ela.
     * Não desfaz uma troca feita à mão. A permissão já foi checada por quem confirmou o XML.
     */
    @Transactional
    public int followInvoice(UUID companyId, UUID contractId, UUID invoiceId, String customerDocument) {
        if (customerDocument == null || customerDocument.isBlank()) return 0;
        var tomador = tomadores.activeTomadores(companyId, contractId).get(ContractAuthorizedTomadorService.normalize(customerDocument));
        if (tomador == null) return 0;
        int changed = 0;
        List<ReceivablePayerTarget> targets = receivables.findPayerTargetsByInvoice(companyId, invoiceId);
        for (ReceivablePayerTarget target : targets) {
            if (SOURCE_MANUAL.equals(target.payerSource()) || tomador.customerId().equals(target.payerCustomerId())) continue;
            receivables.updatePayer(companyId, target.receivableId(), tomador.customerId(), SOURCE_INVOICE_XML);
            record(companyId, target, tomador.customerId(), "receivable-payer-from-invoice", Map.of("invoiceId", invoiceId.toString()));
            changed++;
        }
        return changed;
    }

    private void record(UUID companyId, ReceivablePayerTarget target, UUID newPayer, String operation, Map<String, Object> extra) {
        String before = name(companyId, target.payerCustomerId() == null ? target.workCustomerId() : target.payerCustomerId());
        String after = name(companyId, newPayer == null ? target.workCustomerId() : newPayer);
        Map<String, Object> beforeData = new HashMap<>();
        beforeData.put("payerName", before);
        Map<String, Object> afterData = new HashMap<>();
        afterData.put("payerName", after);
        Map<String, Object> metadata = new HashMap<>(extra);
        metadata.put("origin", "direct");
        metadata.put("operation", operation);
        metadata.put("payerName", after);
        if (target.reference() != null) metadata.put("receivableReference", target.reference());
        audit.recordDirectAction(AuditModule.RECEIVABLES, AuditAction.UPDATE, "Receivable", target.receivableId(),
                beforeData, afterData, metadata);
    }

    private String name(UUID companyId, UUID customerId) {
        return customers.findByIdAndCompanyId(customerId, companyId).map(c -> c.getName()).orElse("cliente");
    }

    private ApiException conflict(String message, String reason) {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION, message, List.of(), reason);
    }
}
