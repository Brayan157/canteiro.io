package com.renovar.canteiro.io.platform.subscription.api;

import com.renovar.canteiro.io.platform.subscription.application.LicenseService;
import com.renovar.canteiro.io.platform.subscription.application.LicenseService.PlanLicense;
import com.renovar.canteiro.io.platform.subscription.application.LicenseService.Usage;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class LicenseController {
    private final LicenseService service;

    public record PlanLicenseRequest(@Positive Integer userLimit, @NotBlank @Size(max = 250) String reason) {}
    public record CourtesyLicenseRequest(@Positive Integer userLimit, @NotNull Boolean customized,
                                         @NotBlank @Size(max = 250) String reason) {}

    @GetMapping("/catalog/licenses")
    @Operation(summary = "Limites de usuários dos planos ativos. Nulo significa ilimitado.")
    public List<PlanLicense> catalog() {
        return service.plans(false);
    }

    @GetMapping("/platform/plans/licenses")
    @Operation(summary = "Limites de todos os planos para o proprietário da plataforma")
    public List<PlanLicense> plans() {
        return service.plans(true);
    }

    @PutMapping("/platform/plans/{planId}/licenses")
    @Operation(summary = "Atualiza a capacidade para novas contratações")
    public PlanLicense update(@PathVariable UUID planId, @Valid @RequestBody PlanLicenseRequest request) {
        return service.setPlan(planId, request.userLimit(), request.reason());
    }

    @GetMapping("/company/subscription/licenses")
    @Operation(summary = "Licenças ocupadas e capacidade contratada da empresa autenticada")
    public Usage current() {
        return service.current();
    }

    @GetMapping("/platform/companies/{companyId}/licenses")
    @Operation(summary = "Consulta licenças da empresa pelo proprietário da plataforma")
    public Usage company(@PathVariable UUID companyId) {
        return service.company(companyId);
    }

    @PutMapping("/platform/companies/{companyId}/licenses")
    @Operation(summary = "Personaliza ou restaura o limite da cortesia vigente")
    public Usage customize(@PathVariable UUID companyId, @Valid @RequestBody CourtesyLicenseRequest request) {
        return service.customize(companyId, request.userLimit(), request.customized(), request.reason());
    }
}
