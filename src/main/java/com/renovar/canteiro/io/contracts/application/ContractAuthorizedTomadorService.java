package com.renovar.canteiro.io.contracts.application;

import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.application.TenantResourceNotFoundException;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.access.domain.ChangeAuthorizationMode;
import com.renovar.canteiro.io.access.domain.ChangeOperation;
import com.renovar.canteiro.io.contracts.domain.Contract;
import com.renovar.canteiro.io.contracts.domain.ContractAuthorizedTomador;
import com.renovar.canteiro.io.contracts.domain.ContractAuthorizedTomadorRepository;
import com.renovar.canteiro.io.contracts.domain.ContractRepository;
import com.renovar.canteiro.io.customers.domain.FinalCustomer;
import com.renovar.canteiro.io.customers.domain.FinalCustomerRepository;
import com.renovar.canteiro.io.governance.application.AuditEventRecorder;
import com.renovar.canteiro.io.governance.application.AuditPresentationService;
import com.renovar.canteiro.io.governance.domain.AuditAction;
import com.renovar.canteiro.io.governance.domain.AuditActorType;
import com.renovar.canteiro.io.governance.domain.AuditModule;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import com.renovar.canteiro.io.tenancy.application.TenantContextHolder;
import com.renovar.canteiro.io.works.domain.WorkRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Tomadores autorizados: empresas, além do cliente final da obra, que podem receber a NF de serviço do contrato.
 * Incluir ou revogar exige permissão direta de alteração do contrato (quem só pode solicitar é recusado) e fica na auditoria.
 */
@Service
@RequiredArgsConstructor
public class ContractAuthorizedTomadorService {

    private final TenantContextHolder tenants;
    private final AccessAuthorizationService authorization;
    private final ContractRepository contracts;
    private final WorkRepository works;
    private final FinalCustomerRepository customers;
    private final ContractAuthorizedTomadorRepository tomadores;
    private final AuditEventRecorder audit;
    private final AuditPresentationService presentation;
    private final Clock clock;

    @Transactional(readOnly = true)
    public List<View> list(UUID contractId) {
        authorization.requirePermission(AccessModule.CONTRACTS, AccessAction.READ);
        UUID companyId = tenants.requireCurrentTenant().companyId();
        requireContract(companyId, contractId);
        return tomadores.findByContract(companyId, contractId).stream().map(t -> view(companyId, t)).toList();
    }

    @Transactional
    public View authorize(UUID contractId, UUID finalCustomerId, String justification) {
        UUID companyId = requireDirectChange();
        Contract contract = requireContract(companyId, contractId);
        if (finalCustomerId == null) {
            throw new IllegalArgumentException("Escolha a empresa que vai receber a NF.");
        }
        FinalCustomer customer = customers.findByIdAndCompanyId(finalCustomerId, companyId)
                .orElseThrow(() -> new TenantResourceNotFoundException("Final customer"));
        if (!customer.isActive()) {
            throw conflict("Esta empresa está inativa no cadastro de clientes.", "TOMADOR_INACTIVE");
        }
        if (customer.getDocument() == null || customer.getDocument().isBlank()) {
            throw conflict("A empresa precisa ter CPF ou CNPJ no cadastro para ser conferida no XML.", "TOMADOR_WITHOUT_DOCUMENT");
        }
        UUID workCustomer = works.findByIdAndCompanyId(contract.getWorkId(), companyId)
                .orElseThrow(() -> new TenantResourceNotFoundException("Work")).getFinalCustomerId();
        if (finalCustomerId.equals(workCustomer)) {
            throw conflict("O cliente da obra já pode receber a NF; não precisa de autorização.", "TOMADOR_IS_WORK_CUSTOMER");
        }
        boolean already = tomadores.findActiveByContract(companyId, contractId).stream()
                .anyMatch(t -> t.getFinalCustomerId().equals(finalCustomerId));
        if (already) {
            throw conflict("Esta empresa já está autorizada neste contrato.", "TOMADOR_ALREADY_AUTHORIZED");
        }
        Instant now = clock.instant();
        ContractAuthorizedTomador saved = tomadores.save(ContractAuthorizedTomador.authorize(companyId, contractId, finalCustomerId,
                justification, tenants.requireCurrentTenant().userId(), now));
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("contractId", contractId.toString());
        after.put("finalCustomerId", finalCustomerId.toString());
        after.put("justification", saved.getJustification());
        audit.recordDirectAction(AuditModule.CONTRACTS, AuditAction.CREATE, "ContractAuthorizedTomador", saved.getId(),
                null, after, Map.of("origin", "direct", "operation", "authorize-invoice-tomador", "tomadorName", customer.getName()));
        return view(companyId, saved);
    }

    @Transactional
    public View revoke(UUID contractId, UUID authorizationId) {
        UUID companyId = requireDirectChange();
        requireContract(companyId, contractId);
        ContractAuthorizedTomador tomador = tomadores.findById(companyId, contractId, authorizationId)
                .orElseThrow(() -> new TenantResourceNotFoundException("Authorized tomador"));
        if (!tomador.isActive()) {
            throw conflict("Esta autorização já foi revogada.", "TOMADOR_ALREADY_REVOKED");
        }
        tomador.revoke(tenants.requireCurrentTenant().userId(), clock.instant());
        String tomadorName = customers.findByIdAndCompanyId(tomador.getFinalCustomerId(), companyId).map(FinalCustomer::getName).orElse("empresa");
        ContractAuthorizedTomador saved = tomadores.save(tomador);
        audit.recordDirectAction(AuditModule.CONTRACTS, AuditAction.CANCEL, "ContractAuthorizedTomador", saved.getId(),
                Map.of("finalCustomerId", saved.getFinalCustomerId().toString()), null,
                Map.of("origin", "direct", "operation", "revoke-invoice-tomador", "tomadorName", tomadorName));
        return view(companyId, saved);
    }

    /** Documentos (só dígitos/letras, maiúsculos) das empresas autorizadas hoje, com o nome de cadastro. Sem checagem de permissão. */
    @Transactional(readOnly = true)
    public Map<String, String> activeDocuments(UUID companyId, UUID contractId) {
        Map<String, String> documents = new LinkedHashMap<>();
        tomadores.findActiveByContract(companyId, contractId).forEach(t -> customers.findByIdAndCompanyId(t.getFinalCustomerId(), companyId)
                .filter(c -> c.getDocument() != null)
                .ifPresent(c -> documents.put(normalize(c.getDocument()), c.getName())));
        return documents;
    }

    /** Empresas autorizadas hoje, por documento normalizado. Sem checagem de permissão. */
    @Transactional(readOnly = true)
    public Map<String, ActiveTomador> activeTomadores(UUID companyId, UUID contractId) {
        Map<String, ActiveTomador> result = new LinkedHashMap<>();
        tomadores.findActiveByContract(companyId, contractId).forEach(t -> customers.findByIdAndCompanyId(t.getFinalCustomerId(), companyId)
                .filter(c -> c.getDocument() != null)
                .ifPresent(c -> result.put(normalize(c.getDocument()), new ActiveTomador(c.getId(), c.getName()))));
        return result;
    }

    public record ActiveTomador(UUID customerId, String name) { }

    public static String normalize(String document) {
        return document.replaceAll("[^A-Za-z0-9]", "").toUpperCase(Locale.ROOT);
    }

    private UUID requireDirectChange() {
        authorization.requirePermission(AccessModule.CONTRACTS, AccessAction.READ);
        if (authorization.requireChangeAuthorization(AccessModule.CONTRACTS, ChangeOperation.UPDATE) != ChangeAuthorizationMode.DIRECT) {
            throw new AccessDeniedException("Autorizar outra empresa a receber a NF exige permissão direta de alteração do contrato.");
        }
        return tenants.requireCurrentTenant().companyId();
    }

    private Contract requireContract(UUID companyId, UUID contractId) {
        return contracts.findByIdAndCompanyId(contractId, companyId).orElseThrow(() -> new TenantResourceNotFoundException("Contract"));
    }

    private ApiException conflict(String message, String reason) {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION, message, List.of(), reason);
    }

    private View view(UUID companyId, ContractAuthorizedTomador t) {
        FinalCustomer customer = customers.findByIdAndCompanyId(t.getFinalCustomerId(), companyId).orElse(null);
        return new View(t.getId(), t.getFinalCustomerId(), customer == null ? null : customer.getName(),
                customer == null ? null : customer.getDocument(), t.getJustification(),
                presentation.resolveActorDisplayName(companyId, t.getCreatedBy(), AuditActorType.COMPANY_USER, null), t.getCreatedAt(),
                t.getRevokedBy() == null ? null : presentation.resolveActorDisplayName(companyId, t.getRevokedBy(), AuditActorType.COMPANY_USER, null),
                t.getRevokedAt(), t.isActive());
    }

    public record View(UUID id, UUID finalCustomerId, String customerName, String customerDocument, String justification,
                       String authorizedBy, Instant authorizedAt, String revokedBy, Instant revokedAt, boolean active) { }
}
