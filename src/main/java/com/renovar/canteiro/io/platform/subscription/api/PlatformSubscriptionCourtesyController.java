package com.renovar.canteiro.io.platform.subscription.api;

import com.renovar.canteiro.io.platform.subscription.application.SubscriptionCourtesyService;
import com.renovar.canteiro.io.platform.subscription.application.SubscriptionCourtesyService.ConvertCommand;
import com.renovar.canteiro.io.platform.subscription.application.SubscriptionCourtesyService.Courtesy;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionBillingRepository.BillingPeriod;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/platform/companies/{companyId}/courtesy")
@RequiredArgsConstructor
@Tag(name = "Platform subscriptions")
public class PlatformSubscriptionCourtesyController {
    private final SubscriptionCourtesyService service;

    @Schema(name = "SubscriptionCourtesyResponse", description = "Cortesia sem prazo. Com endedAt nulo ela está valendo; os campos seguintes descrevem a passagem para pagante.")
    public record CourtesyResponse(UUID id, String reason, Instant grantedAt,
                                   @Schema(types = {"string", "null"}, format = "date-time") Instant endedAt,
                                   @Schema(types = {"string", "null"}) String offerName,
                                   @Schema(types = {"string", "null"}, description = "MONTHLY ou ANNUAL.") String billingPeriod,
                                   @Schema(types = {"string", "null"}, format = "decimal", description = "Valor combinado por mês ou por ano, conforme billingPeriod.") String agreedAmount,
                                   @Schema(types = {"string", "null"}, format = "date") LocalDate firstChargeOn,
                                   @Schema(types = {"string", "null"}, format = "date-time", description = "Quando o e-mail da passagem foi enviado para a empresa.") Instant noticeSentAt) {
        public static CourtesyResponse from(Courtesy value) {
            return value == null ? null : new CourtesyResponse(value.id(), value.reason(), value.grantedAt(), value.endedAt(),
                    value.offerName(), value.billingPeriod() == null ? null : value.billingPeriod().name(),
                    CompanySubscriptionController.money(value.agreedAmount()), value.firstChargeOn(), value.noticeSentAt());
        }
    }

    @Schema(name = "GrantSubscriptionCourtesyRequest")
    public record GrantRequest(@Schema(maxLength = 500, requiredMode = Schema.RequiredMode.REQUIRED) String reason) { }

    @Schema(name = "ConvertSubscriptionCourtesyRequest", description = "Exatamente um entre planId e bundleId.")
    public record ConvertRequest(UUID planId, UUID bundleId,
                                 @Schema(requiredMode = Schema.RequiredMode.REQUIRED) BillingPeriod billingPeriod,
                                 @Schema(type = "string", format = "decimal", requiredMode = Schema.RequiredMode.REQUIRED,
                                         description = "Valor combinado do ciclo: por mês no mensal, por ano no anual.") BigDecimal amount,
                                 @Schema(requiredMode = Schema.RequiredMode.REQUIRED,
                                         description = "Vencimento da primeira fatura, de 5 dias a um ano a partir de hoje.") LocalDate firstChargeOn) { }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Grants an open-ended courtesy to the company",
            description = "Platform owner only. Full use with no charges or notices until the owner converts it. Open invoices are cancelled in the gateway and kept in history.")
    @ApiResponses({@ApiResponse(responseCode = "200", useReturnTypeSchema = true, description = "Granted"),
            @ApiResponse(responseCode = "400", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "401", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "404", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "409", ref = "#/components/responses/ProblemDetail")})
    public CourtesyResponse grant(@PathVariable UUID companyId, @RequestBody GrantRequest body) {
        return CourtesyResponse.from(service.grant(companyId, body.reason()));
    }

    @PostMapping(value = "/conversion", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Ends the courtesy and starts the paid subscription agreed with the company",
            description = "Platform owner only. Creates a new subscription with the chosen plan, agreed amount and first due date. Courtesy months are never charged; the company is notified by e-mail.")
    @ApiResponses({@ApiResponse(responseCode = "200", useReturnTypeSchema = true, description = "Converted"),
            @ApiResponse(responseCode = "400", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "401", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "404", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "409", ref = "#/components/responses/ProblemDetail")})
    public CourtesyResponse convert(@PathVariable UUID companyId, @RequestBody ConvertRequest body) {
        return CourtesyResponse.from(service.convert(companyId, new ConvertCommand(body.planId(), body.bundleId(),
                body.billingPeriod(), body.amount(), body.firstChargeOn())));
    }
}
