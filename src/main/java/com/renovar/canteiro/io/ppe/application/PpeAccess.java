package com.renovar.canteiro.io.ppe.application;

import com.renovar.canteiro.io.access.application.AccessAuthorizationService;
import com.renovar.canteiro.io.access.domain.AccessAction;
import com.renovar.canteiro.io.access.domain.AccessModule;
import com.renovar.canteiro.io.ppe.domain.PpeCatalogRepository;
import com.renovar.canteiro.io.ppe.domain.PpeScope;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import com.renovar.canteiro.io.tenancy.application.TenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.UUID;

/**
 * Permissão e alcance do módulo de EPI. O estoque não tem etapa de aprovação: quem tem a permissão faz e vale na hora.
 */
@Component
@RequiredArgsConstructor
class PpeAccess {
    private final AccessAuthorizationService authorization;
    private final TenantContextHolder tenants;
    private final Clock clock;
    private final ObjectMapper json;

    PpeScope read() {
        authorization.requirePermission(AccessModule.PPE, AccessAction.READ);
        var tenant = tenants.requireCurrentTenant();
        return new PpeScope(tenant.companyId(), tenant.userId(),
                authorization.hasPermission(AccessModule.PPE, AccessAction.ACCESS_ALL_WAREHOUSES), clock.instant());
    }

    PpeScope require(AccessAction action) {
        var scope = read();
        authorization.requirePermission(AccessModule.PPE, action);
        return scope;
    }

    boolean seesCosts() {
        return authorization.hasPermission(AccessModule.PPE, AccessAction.VIEW_PPE_COSTS);
    }

    void requireWork(PpeCatalogRepository catalog, PpeScope scope, UUID workId) {
        if (workId != null && !catalog.workReachable(scope, workId)) {
            throw invalid("Escolha uma obra liberada para você.");
        }
    }

    String fingerprint(Object command) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(json.writeValueAsString(command).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 não está disponível.", impossible);
        }
    }

    static void requireSamePayload(String previous, String current) {
        if (!previous.equals(current)) throw conflict("PPE_OPERATION_CONFLICT", "Esta operação já foi enviada com outros dados.");
    }

    static ApiException conflict(String reason, String message) {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.BUSINESS_RULE_VIOLATION, message, java.util.List.of(), reason);
    }

    static ApiException invalid(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_FAILED, message);
    }

    static ApiException stale() {
        return conflict("PPE_VERSION_CONFLICT", "Este cadastro foi alterado por outra pessoa. Recarregue a página.");
    }

    /** Fora de 2000 a 2100 é erro de digitação, como o ano 0026. */
    static void requirePlausible(LocalDate... dates) {
        for (LocalDate date : dates) {
            if (date != null && (date.getYear() < 2000 || date.getYear() > 2100)) throw invalid("Confira o ano das datas. Use quatro números, como 2026.");
        }
    }

    static String text(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
