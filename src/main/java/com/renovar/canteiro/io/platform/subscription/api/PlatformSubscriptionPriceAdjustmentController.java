package com.renovar.canteiro.io.platform.subscription.api;

import com.renovar.canteiro.io.platform.subscription.application.SubscriptionPriceAdjustmentService;
import com.renovar.canteiro.io.platform.subscription.application.SubscriptionPriceAdjustmentService.Adjustment;
import com.renovar.canteiro.io.platform.subscription.application.SubscriptionPriceAdjustmentService.Block;
import com.renovar.canteiro.io.platform.subscription.application.SubscriptionPriceAdjustmentService.Review;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionBillingRepository.BillingPeriod;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionStatus;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/platform/subscriptions")
@RequiredArgsConstructor
@Tag(name = "Platform subscriptions")
public class PlatformSubscriptionPriceAdjustmentController {
    private final SubscriptionPriceAdjustmentService service;

    @Schema(name = "SubscriptionPriceAdjustmentResponse")
    public record AdjustmentResponse(UUID id, UUID subscriptionId, BillingPeriod billingPeriod,
                                     @Schema(type = "string", format = "decimal") String previousAmount,
                                     @Schema(type = "string", format = "decimal") String newAmount,
                                     @Schema(description = "Primeiro vencimento com o novo valor.") LocalDate effectiveOn,
                                     Instant scheduledAt,
                                     @Schema(types = {"string", "null"}, format = "date-time") Instant noticeSentAt,
                                     @Schema(types = {"string", "null"}, format = "date-time") Instant reminderSentAt,
                                     @Schema(types = {"string", "null"}, format = "date-time", description = "Quando o dono da empresa confirmou a leitura na tela.") Instant acknowledgedAt,
                                     @Schema(types = {"string", "null"}, format = "date-time", description = "Quando o dono confirmou a leitura do lembrete, nos 7 dias antes da data.") Instant reminderAcknowledgedAt,
                                     @Schema(types = {"string", "null"}, format = "date-time") Instant cancelledAt,
                                     @Schema(types = {"string", "null"}) String cancellationReason) {
        static AdjustmentResponse from(Adjustment value) {
            return value == null ? null : new AdjustmentResponse(value.id(), value.subscriptionId(), value.billingPeriod(),
                    CompanySubscriptionController.money(value.previousAmount()), CompanySubscriptionController.money(value.newAmount()),
                    value.effectiveOn(), value.scheduledAt(), value.noticeSentAt(), value.reminderSentAt(), value.acknowledgedAt(), value.reminderAcknowledgedAt(),
                    value.cancelledAt(), value.cancellationReason());
        }
    }

    @Schema(name = "SubscriptionPriceReviewResponse")
    public record ReviewResponse(UUID subscriptionId, UUID companyId, String companyName, SubscriptionStatus status,
                                 BillingPeriod billingPeriod, List<String> plans,
                                 @Schema(types = {"string", "null"}, format = "decimal", description = "Valor do ciclo em vigor hoje.") String currentAmount,
                                 @Schema(types = {"string", "null"}, format = "decimal", description = "Preço de tabela da mesma composição e periodicidade.") String tableAmount,
                                 @Schema(types = {"string", "null"}, format = "date") LocalDate priceGuaranteedUntil,
                                 @Schema(description = "Primeira data possível do reajuste: dia seguinte à garantia ou 60 dias a partir de hoje, o que vier depois.") LocalDate earliestEffectiveOn,
                                 @Schema(description = "A garantia termina dentro dos próximos 60 dias.") boolean guaranteeEndsSoon,
                                 @Schema(types = {"string", "null"}, description = "Motivo que impede agendar agora; nulo quando pode agendar.") Block block,
                                 @Schema(nullable = true) AdjustmentResponse pendingAdjustment) {
        static ReviewResponse from(Review value) {
            return new ReviewResponse(value.subscriptionId(), value.companyId(), value.companyName(), value.status(), value.billingPeriod(),
                    value.plans(), CompanySubscriptionController.money(value.currentAmount()), CompanySubscriptionController.money(value.tableAmount()),
                    value.priceGuaranteedUntil(), value.earliestEffectiveOn(), value.guaranteeEndsSoon(), value.block(),
                    AdjustmentResponse.from(value.pending()));
        }
    }

    @Schema(name = "ScheduleSubscriptionPriceAdjustmentRequest")
    public record ScheduleRequest(@Schema(type = "string", format = "decimal", description = "Preço de tabela mostrado na revisão; se mudou, a API recusa com 409.")
                                  BigDecimal expectedNewAmount) { }

    @Schema(name = "CancelSubscriptionPriceAdjustmentRequest")
    public record CancelRequest(String reason) { }

    @GetMapping(value = "/price-review", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Lists current subscriptions with their price, table price, price guarantee and scheduled adjustment",
            description = "Platform owner only. Ordered by the end of the price guarantee.")
    @ApiResponses({@ApiResponse(responseCode = "200", useReturnTypeSchema = true, description = "Review"),
            @ApiResponse(responseCode = "401", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail")})
    public ResponseEntity<List<ReviewResponse>> review() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.review().stream().map(ReviewResponse::from).toList());
    }

    @PostMapping(value = "/{subscriptionId}/price-adjustments", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Schedules the subscriber's move to the table price after the guarantee and 60 days of notice",
            description = "Platform owner only. The subscriber is notified by e-mail and on screen; the new price applies to cycles due on or after effectiveOn.")
    @ApiResponses({@ApiResponse(responseCode = "200", useReturnTypeSchema = true, description = "Scheduled"),
            @ApiResponse(responseCode = "400", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "401", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "404", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "409", ref = "#/components/responses/ProblemDetail")})
    public ReviewResponse schedule(@PathVariable UUID subscriptionId, @RequestBody ScheduleRequest body) {
        return ReviewResponse.from(service.schedule(subscriptionId, body == null ? null : body.expectedNewAmount()));
    }

    @PostMapping(value = "/price-adjustments/{adjustmentId}/cancellation", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Cancels a scheduled adjustment before it applies", description = "Platform owner only. The subscriber is told by e-mail if the notice had been sent.")
    @ApiResponses({@ApiResponse(responseCode = "200", useReturnTypeSchema = true, description = "Cancelled"),
            @ApiResponse(responseCode = "400", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "401", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "404", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "409", ref = "#/components/responses/ProblemDetail")})
    public AdjustmentResponse cancel(@PathVariable UUID adjustmentId, @RequestBody CancelRequest body) {
        return AdjustmentResponse.from(service.cancel(adjustmentId, body == null ? null : body.reason()));
    }
}
