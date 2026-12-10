package com.renovar.canteiro.io.contracts.api;

import com.renovar.canteiro.io.contracts.application.ContractAuthorizedTomadorService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/company/contracts/{contractId}/authorized-tomadores")
@Tag(name = "Contracts")
public class ContractAuthorizedTomadorController {

    private final ContractAuthorizedTomadorService service;

    @GetMapping
    @Operation(summary = "Lists the companies authorized to receive this contract's service invoices",
            description = "Requires CONTRACTS.READ. The work's final customer is always accepted and is not listed. Revoked authorizations stay in the list with revokedAt.")
    public List<ContractAuthorizedTomadorService.View> list(@PathVariable UUID contractId) {
        return service.list(contractId);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Authorizes another registered customer to receive this contract's service invoices",
            description = "Requires direct CONTRACTS.UPDATE (request-only users get 403). The customer must be active, have a document and differ from the work's customer. A justification of 10 to 500 characters is mandatory and the action is audited.")
    public ContractAuthorizedTomadorService.View authorize(@PathVariable UUID contractId, @RequestBody AuthorizeRequest request) {
        return service.authorize(contractId, request.finalCustomerId(), request.justification());
    }

    @PostMapping("/{authorizationId}/revoke")
    @Operation(summary = "Revokes an invoice tomador authorization",
            description = "Requires direct CONTRACTS.UPDATE. The record is kept with who revoked it and when; the action is audited.")
    public ContractAuthorizedTomadorService.View revoke(@PathVariable UUID contractId, @PathVariable UUID authorizationId) {
        return service.revoke(contractId, authorizationId);
    }

    public record AuthorizeRequest(UUID finalCustomerId, String justification) { }
}
