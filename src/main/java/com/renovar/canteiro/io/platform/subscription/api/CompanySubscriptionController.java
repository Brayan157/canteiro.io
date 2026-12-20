package com.renovar.canteiro.io.platform.subscription.api;

import com.renovar.canteiro.io.platform.subscription.application.SubscriptionBillingService;
import com.renovar.canteiro.io.platform.subscription.application.SubscriptionPriceAdjustmentService;
import com.renovar.canteiro.io.platform.subscription.domain.PlatformChargeStatus;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionAccessLevel;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionBillingRepository;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionStatus;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** "Minha assinatura": o assinante vê o plano, as faturas, paga pelo link e baixa o recibo. Continua disponível com a empresa bloqueada. */
@RestController
@RequestMapping("/api/v1/company/subscription")
@RequiredArgsConstructor
@Tag(name = "Company subscription")
public class CompanySubscriptionController {
    private final SubscriptionBillingService service;
    private final SubscriptionPriceAdjustmentService adjustments;

    @Schema(name = "CompanySubscriptionPriceChangeResponse", description = "Reajuste agendado que ainda vai valer.")
    public record PriceChangeResponse(UUID id, SubscriptionBillingRepository.BillingPeriod billingPeriod,
                                      @Schema(type = "string", format = "decimal") String currentAmount,
                                      @Schema(type = "string", format = "decimal") String newAmount,
                                      @Schema(description = "Primeiro vencimento com o novo valor; até a véspera dá para cancelar sem multa.") LocalDate effectiveOn,
                                      @Schema(description = "Leitura confirmada na fase atual (primeiro aviso ou, nos 7 dias antes, o lembrete).") boolean acknowledged,
                                      @Schema(description = "Está nos 7 dias antes da data: o aviso volta como lembrete, mesmo já lido antes.") boolean reminder,
                                      @Schema(description = "A pessoa logada é o dono da empresa e pode confirmar a leitura.") boolean canAcknowledge) {
        static PriceChangeResponse from(SubscriptionPriceAdjustmentService.CompanyNotice notice) {
            var value = notice.adjustment();
            return new PriceChangeResponse(value.id(), value.billingPeriod(), money(value.previousAmount()), money(value.newAmount()),
                    value.effectiveOn(), notice.acknowledged(), notice.reminder(), notice.canAcknowledge());
        }
    }

    @Schema(name = "CompanySubscriptionPlanResponse")
    public record PlanResponse(UUID id, SubscriptionStatus status, List<String> plans,
                               @Schema(type = "string", format = "decimal") String monthlyAmount,
                               @Schema(types = {"string", "null"}, format = "date") LocalDate trialStartedOn,
                               @Schema(types = {"string", "null"}, format = "date") LocalDate trialEndsOn,
                               @Schema(description = "Periodicidade em vigor hoje. monthlyAmount continua sendo a mensalidade da composição.")
                               SubscriptionBillingRepository.BillingPeriod billingPeriod,
                               @Schema(types = {"string", "null"}, format = "decimal", description = "Valor do ciclo anual em vigor, só no ANNUAL.")
                               String annualAmount,
                               @Schema(types = {"string", "null"}, format = "date", description = "Último dia em que o preço contratado está garantido: 12 meses a partir da primeira mensalidade. Nulo antes do teste começar e na cortesia.")
                               LocalDate priceGuaranteedUntil,
                               @Schema(description = "Está em cortesia: uso completo, sem cobrança e sem prazo. monthlyAmount não é cobrado.")
                               boolean courtesy,
                               @Schema(types = {"string", "null"}, format = "date", description = "Primeira cobrança combinada, para quem passou da cortesia para pagante. Substitui as datas de teste.")
                               LocalDate firstChargeOn) {
        static PlanResponse from(SubscriptionBillingRepository.SubscriptionOverview value) {
            // Na cortesia e na assinatura que nasceu dela não existe teste grátis a mostrar.
            boolean trial = !value.courtesy() && !value.fromCourtesy();
            return new PlanResponse(value.id(), value.status(), value.plans(), money(value.quotedAmount()),
                    trial ? value.trialStartedOn() : null, trial ? value.trialEndsOn() : null, value.billingPeriod(),
                    money(value.annualAmount()), value.courtesy() ? null : value.priceGuaranteedUntil(), value.courtesy(),
                    value.fromCourtesy() && !value.courtesy() ? value.trialEndsOn() : null);
        }
    }

    @Schema(name = "CompanySubscriptionChargeResponse")
    public record ChargeResponse(UUID id, LocalDate dueDate, @Schema(type = "string", format = "decimal") String amount,
                                 PlatformChargeStatus status, String billingMethod,
                                 @Schema(types = {"string", "null"}, description = "Página de pagamento do gateway, só para fatura em aberto.") String paymentUrl,
                                 @Schema(types = {"string", "null"}, format = "date") LocalDate paidOn,
                                 boolean paidManually, boolean receiptAvailable) { }

    @Schema(name = "CompanySubscriptionResponse")
    public record OverviewResponse(@Schema(nullable = true) PlanResponse subscription, SubscriptionAccessLevel accessLevel,
                                   List<ChargeResponse> charges,
                                   @Schema(nullable = true) PriceChangeResponse scheduledPriceChange) { }

    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Shows the company plan, access level and the last 36 invoices with payment links",
            description = "Requires COMPANY.READ. Available even while the company is blocked for overdue invoices, so it can pay.")
    @ApiResponses({@ApiResponse(responseCode = "200", useReturnTypeSchema = true, description = "Subscription"),
            @ApiResponse(responseCode = "401", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail")})
    public ResponseEntity<OverviewResponse> overview() {
        var overview = service.companyOverview();
        var plan = overview.subscription() == null ? null : PlanResponse.from(overview.subscription());
        var body = new OverviewResponse(plan, overview.accessLevel(), overview.charges().stream().map(charge -> new ChargeResponse(charge.id(),
                charge.dueDate(), money(charge.amount()), charge.status(), charge.billingMethod(), charge.paymentUrl(), charge.paidOn(),
                charge.paidManually(), charge.receiptAvailable())).toList(),
                adjustments.companyNotice().map(PriceChangeResponse::from).orElse(null));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    @PostMapping(value = "/price-adjustments/{adjustmentId}/acknowledgement", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "The company owner confirms having read the scheduled price adjustment",
            description = "Requires COMPANY.READ and company ownership. Idempotent; records who read it and when.")
    @ApiResponses({@ApiResponse(responseCode = "200", useReturnTypeSchema = true, description = "Acknowledged"),
            @ApiResponse(responseCode = "401", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "404", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "409", ref = "#/components/responses/ProblemDetail")})
    public PriceChangeResponse acknowledge(@PathVariable UUID adjustmentId) {
        return PriceChangeResponse.from(adjustments.acknowledge(adjustmentId));
    }

    @GetMapping("/charges/{chargeId}/receipt")
    @Operation(summary = "Downloads the PDF receipt of a paid invoice", description = "Requires COMPANY.READ. Unpaid invoices return 409. Audited as EXPORT.")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "PDF", content = @Content(mediaType = "application/pdf", schema = @Schema(type = "string", format = "binary"))),
            @ApiResponse(responseCode = "401", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "404", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "409", ref = "#/components/responses/ProblemDetail")})
    public ResponseEntity<byte[]> receipt(@PathVariable UUID chargeId) {
        return file(service.companyReceipt(chargeId));
    }

    static String money(BigDecimal value) {
        return value == null ? null : value.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    static ResponseEntity<byte[]> file(SubscriptionBillingService.File file) {
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(file.contentType())).contentLength(file.content().length)
                .cacheControl(CacheControl.noStore()).header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(file.filename(), StandardCharsets.UTF_8).build().toString())
                .body(file.content());
    }
}
