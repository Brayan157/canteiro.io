package com.renovar.canteiro.io.platform.company.api;

import com.renovar.canteiro.io.platform.company.application.CompanyOnboardingCommand;
import com.renovar.canteiro.io.platform.company.application.CompanyOnboardingService;
import com.renovar.canteiro.io.platform.subscription.application.SubscriptionCourtesyService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.persistence.EntityManager;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequiredArgsConstructor
public class PlatformCourtesyOnboardingController {
    private final CompanyOnboardingService onboarding;
    private final SubscriptionCourtesyService courtesy;
    private final EntityManager entities;

    public record CourtesyCompanyRequest(@NotBlank String corporateName, String tradeName, @NotBlank String document,
                                         @NotBlank @Email String email, String phone, String address,
                                         @NotBlank @Email String ownerEmail, @NotEmpty List<@NotNull UUID> planIds,
                                         @NotBlank @Size(max = 250) String reason) { }

    public record CourtesyCompanyResponse(UUID companyId, UUID ownerUserId, String ownerEmail) { }

    @PostMapping("/api/v1/platform/companies/courtesy")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Dono da plataforma cadastra empresa em cortesia e convida o proprietário")
    @Transactional
    public CourtesyCompanyResponse onboardCourtesy(@Valid @RequestBody CourtesyCompanyRequest input) {
        courtesy.requirePlatformOwner();
        var result = onboarding.onboard(new CompanyOnboardingCommand(input.corporateName(), input.tradeName(),
                input.document(), input.email(), input.phone(), input.address(), null, input.ownerEmail(),
                input.planIds(), null, null));
        // A concessão lê o cadastro recém-criado por JDBC dentro da mesma transação.
        entities.flush();
        courtesy.grant(result.companyId(), input.reason());
        return new CourtesyCompanyResponse(result.companyId(), result.ownerUserId(), result.ownerEmail());
    }
}
