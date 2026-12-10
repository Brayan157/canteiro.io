package com.renovar.canteiro.io.platform.subscription.api;

import com.renovar.canteiro.io.platform.subscription.application.SubscriptionBillingCycleService;
import com.renovar.canteiro.io.platform.subscription.application.SubscriptionBillingService;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionAccessLevel;
import com.renovar.canteiro.io.platform.subscription.domain.SubscriptionBillingRepository.ManualPayment;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static com.renovar.canteiro.io.platform.subscription.api.CompanySubscriptionController.file;
import static com.renovar.canteiro.io.platform.subscription.api.CompanySubscriptionController.money;

/** Operação da cobrança dos assinantes pelo dono da plataforma: pagamento por fora, recibo, inadimplência e ciclo mensal. */
@RestController
@RequestMapping("/api/v1/platform/subscriptions")
@RequiredArgsConstructor
@Tag(name = "Platform subscriptions")
public class PlatformSubscriptionBillingController {
    private final SubscriptionBillingService service;
    private final SubscriptionBillingCycleService cycle;

    @Schema(name = "PlatformManualPaymentResponse")
    public record ManualPaymentResponse(UUID id, UUID chargeId, LocalDate receivedOn, @Schema(type = "string", format = "decimal") String amount,
                                        String paymentMethod, @Schema(types = {"string", "null"}) String note, boolean hasProof,
                                        @Schema(types = {"string", "null"}) String proofFilename, boolean gatewaySynced,
                                        UUID recordedByUserId, Instant createdAt) {
        static ManualPaymentResponse from(ManualPayment value) {
            return new ManualPaymentResponse(value.id(), value.chargeId(), value.receivedOn(), money(value.amount()), value.paymentMethod(),
                    value.note(), value.hasProof(), value.proofFilename(), value.gatewaySynced(), value.recordedByUserId(), value.createdAt());
        }
    }

    @Schema(name = "SubscriptionDelinquencyAgingResponse")
    public record AgingResponse(@Schema(type = "string", format = "decimal") String upTo30, @Schema(type = "string", format = "decimal") String from31To60,
                                @Schema(type = "string", format = "decimal") String from61To90, @Schema(type = "string", format = "decimal") String over90) {
        static AgingResponse from(SubscriptionBillingService.Aging value) {
            return new AgingResponse(money(value.upTo30()), money(value.from31To60()), money(value.from61To90()), money(value.over90()));
        }
    }

    @Schema(name = "SubscriptionDelinquentChargeResponse")
    public record ChargeResponse(UUID chargeId, LocalDate dueDate, long daysOverdue, @Schema(type = "string", format = "decimal") String amount) { }

    @Schema(name = "SubscriptionDelinquentCompanyResponse")
    public record CompanyResponse(UUID companyId, String companyName, String companyDocument, String companyEmail,
                                  SubscriptionAccessLevel accessLevel, @Schema(types = {"string", "null"}, format = "date-time") Instant trustUnlockExpiresAt,
                                  int charges, @Schema(type = "string", format = "decimal") String outstandingAmount, LocalDate oldestDueDate,
                                  long maxDaysOverdue, AgingResponse aging, List<ChargeResponse> items) { }

    @Schema(name = "SubscriptionDelinquencyResponse")
    public record DelinquencyResponse(LocalDate asOf, int companies, @Schema(type = "string", format = "decimal") String outstandingAmount,
                                      AgingResponse aging, List<CompanyResponse> items) { }

    @Schema(name = "SubscriptionBillingCycleRunResponse")
    public record CycleRunResponse(LocalDate runOn, int evaluated, int created, int failed, List<String> failedSubscriptionIds) { }

    @PostMapping(value = "/charges/{chargeId}/manual-payments", consumes = MediaType.MULTIPART_FORM_DATA_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Records an invoice paid outside the gateway, with optional proof, and releases company access",
            description = "Platform owner only. Amount must equal the invoice. When the invoice came from the configured gateway, it is confirmed there first (Asaas receiveInCash); if the gateway refuses, nothing is recorded (502). Immutable and audited.")
    @ApiResponses({@ApiResponse(responseCode = "201", useReturnTypeSchema = true, description = "Recorded"),
            @ApiResponse(responseCode = "400", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "401", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "404", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "409", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "415", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "502", ref = "#/components/responses/ProblemDetail")})
    public ResponseEntity<ManualPaymentResponse> recordManualPayment(@PathVariable UUID chargeId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate receivedOn,
            @RequestParam BigDecimal amount, @RequestParam String paymentMethod,
            @RequestParam(required = false) String note, @RequestParam(required = false) MultipartFile file) throws IOException {
        var payment = service.recordManualPayment(new SubscriptionBillingService.RecordManualPaymentCommand(chargeId, receivedOn, amount,
                paymentMethod, note, file == null ? null : file.getOriginalFilename(), file == null ? null : file.getContentType(),
                file == null || file.isEmpty() ? null : file.getBytes()));
        return ResponseEntity.status(HttpStatus.CREATED).body(ManualPaymentResponse.from(payment));
    }

    @GetMapping(value = "/charges/{chargeId}/manual-payment", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Reads the manual payment of an invoice", description = "Platform owner only.")
    @ApiResponses({@ApiResponse(responseCode = "200", useReturnTypeSchema = true, description = "Manual payment"),
            @ApiResponse(responseCode = "401", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "404", ref = "#/components/responses/ProblemDetail")})
    public ManualPaymentResponse manualPayment(@PathVariable UUID chargeId) {
        return ManualPaymentResponse.from(service.manualPayment(chargeId));
    }

    @GetMapping("/charges/{chargeId}/manual-payment/proof")
    @Operation(summary = "Downloads the proof of a manual payment", description = "Platform owner only. Checks size and SHA-256.")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "File", content = {
            @Content(mediaType = "application/pdf", schema = @Schema(type = "string", format = "binary")),
            @Content(mediaType = "image/jpeg", schema = @Schema(type = "string", format = "binary")),
            @Content(mediaType = "image/png", schema = @Schema(type = "string", format = "binary"))}),
            @ApiResponse(responseCode = "401", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "404", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "503", ref = "#/components/responses/ProblemDetail")})
    public ResponseEntity<byte[]> manualPaymentProof(@PathVariable UUID chargeId) {
        return file(service.manualPaymentProof(chargeId));
    }

    @GetMapping("/charges/{chargeId}/receipt")
    @Operation(summary = "Downloads the PDF receipt of a paid invoice", description = "Platform owner only. Unpaid invoices return 409.")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "PDF", content = @Content(mediaType = "application/pdf", schema = @Schema(type = "string", format = "binary"))),
            @ApiResponse(responseCode = "401", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "404", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "409", ref = "#/components/responses/ProblemDetail")})
    public ResponseEntity<byte[]> receipt(@PathVariable UUID chargeId) {
        return file(service.platformReceipt(chargeId));
    }

    @GetMapping(value = "/delinquency", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Subscribers with overdue invoices: amount, days late, aging buckets and current access",
            description = "Platform owner only. Invoices with a manual payment are not counted.")
    @ApiResponses({@ApiResponse(responseCode = "200", useReturnTypeSchema = true, description = "Delinquency"),
            @ApiResponse(responseCode = "401", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail")})
    public ResponseEntity<DelinquencyResponse> delinquency() {
        var report = service.delinquency();
        var body = new DelinquencyResponse(report.asOf(), report.companies(), money(report.outstandingAmount()), AgingResponse.from(report.aging()),
                report.items().stream().map(company -> new CompanyResponse(company.companyId(), company.companyName(), company.companyDocument(),
                        company.companyEmail(), company.accessLevel(), company.trustUnlockExpiresAt(), company.charges(),
                        money(company.outstandingAmount()), company.oldestDueDate(), company.maxDaysOverdue(), AgingResponse.from(company.aging()),
                        company.items().stream().map(item -> new ChargeResponse(item.chargeId(), item.dueDate(), item.daysOverdue(), money(item.amount()))).toList()))
                        .toList());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    @PostMapping(value = "/billing-cycle/run", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Runs the monthly subscription billing now (also runs daily)",
            description = "Platform owner only. Creates at most one invoice per subscription and month in the gateway, 10 days before the due date. 409 PAYMENT_GATEWAY_NOT_CONFIGURED without a gateway.")
    @ApiResponses({@ApiResponse(responseCode = "200", useReturnTypeSchema = true, description = "Run result"),
            @ApiResponse(responseCode = "401", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "409", ref = "#/components/responses/ProblemDetail")})
    public CycleRunResponse runBillingCycle() {
        service.requirePlatformOwner();
        var result = cycle.generateDueCharges();
        return new CycleRunResponse(result.runOn(), result.evaluated(), result.created(), result.failed(), result.failures());
    }
}
