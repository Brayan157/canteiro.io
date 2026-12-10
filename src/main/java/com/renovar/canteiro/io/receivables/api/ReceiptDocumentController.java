package com.renovar.canteiro.io.receivables.api;

import com.renovar.canteiro.io.receivables.application.ReceivableDelinquencyService;
import com.renovar.canteiro.io.receivables.application.ReceivableReceiptDocumentService;
import com.renovar.canteiro.io.receivables.domain.ReceiptDocumentRepository.Attachment;
import com.renovar.canteiro.io.receivables.domain.ReceiptDocumentRepository.BankAccount;
import com.renovar.canteiro.io.shared.domain.CurrencyCode;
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
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@RestController
@RequiredArgsConstructor
@Tag(name = "Receivables")
public class ReceiptDocumentController {
    private static final String RECEIVABLES = "/api/v1/company/receivables";
    private final ReceivableReceiptDocumentService service;
    private final ReceivableDelinquencyService delinquency;

    @Schema(name = "CompanyBankAccountResponse")
    public record BankAccountResponse(UUID id, String label, @Schema(types = {"string", "null"}) String bankName,
                                      @Schema(types = {"string", "null"}) String branch,
                                      @Schema(types = {"string", "null"}) String accountNumber, boolean active,
                                      String description, Instant createdAt) {
        static BankAccountResponse from(BankAccount value) {
            return value == null ? null : new BankAccountResponse(value.id(), value.label(), value.bankName(), value.branch(),
                    value.accountNumber(), value.active(), value.description(), value.createdAt());
        }
    }

    @Schema(name = "CreateCompanyBankAccountRequest")
    public record CreateBankAccountRequest(@Schema(minLength = 2, maxLength = 80, example = "Itaú principal") String label,
                                           @Schema(types = {"string", "null"}, maxLength = 80) String bankName,
                                           @Schema(types = {"string", "null"}, maxLength = 20) String branch,
                                           @Schema(types = {"string", "null"}, maxLength = 30) String accountNumber) { }

    @Schema(name = "ReceiptAttachmentResponse")
    public record AttachmentResponse(UUID id, UUID settlementId, String originalFilename, String contentType, int contentSize,
                                     String sha256, Instant createdAt) {
        static AttachmentResponse from(Attachment value) {
            return new AttachmentResponse(value.id(), value.settlementId(), value.originalFilename(), value.contentType(),
                    value.contentSize(), value.sha256(), value.createdAt());
        }
    }

    @Schema(name = "SettlementDocumentsResponse")
    public record SettlementDocumentsResponse(UUID settlementId,
                                              @Schema(nullable = true) BankAccountResponse destinationAccount,
                                              List<AttachmentResponse> attachments) { }

    @Schema(name = "DelinquencyAgingResponse")
    public record AgingResponse(@Schema(type = "string", format = "decimal") String upTo30,
                                @Schema(type = "string", format = "decimal") String from31To60,
                                @Schema(type = "string", format = "decimal") String from61To90,
                                @Schema(type = "string", format = "decimal") String over90) {
        static AgingResponse from(ReceivableDelinquencyService.Aging value) {
            return new AgingResponse(money(value.upTo30()), money(value.from31To60()), money(value.from61To90()), money(value.over90()));
        }
    }

    @Schema(name = "DelinquencyTitleResponse")
    public record TitleResponse(UUID receivableId, @Schema(types = {"string", "null"}) String reference, UUID contractId,
                                String contractName, UUID workId, String workName, LocalDate dueOn, long daysOverdue,
                                @Schema(type = "string", format = "decimal") String outstandingAmount) { }

    @Schema(name = "DelinquencyWorkResponse")
    public record WorkResponse(UUID workId, String workName, int titles, @Schema(type = "string", format = "decimal") String outstandingAmount) { }

    @Schema(name = "DelinquencyDebtorResponse")
    public record DebtorResponse(UUID payerCustomerId, String payerName, CurrencyCode currency, int titles,
                                 @Schema(type = "string", format = "decimal") String outstandingAmount, LocalDate oldestDueOn,
                                 long maxDaysOverdue, AgingResponse aging, List<WorkResponse> works, List<TitleResponse> items,
                                 boolean itemsTruncated) { }

    @Schema(name = "DelinquencyTotalResponse")
    public record TotalResponse(CurrencyCode currency, int debtors, int titles,
                                @Schema(type = "string", format = "decimal") String outstandingAmount, AgingResponse aging) { }

    @Schema(name = "ReceivableDelinquencyResponse")
    public record DelinquencyResponse(LocalDate asOf, List<TotalResponse> totals, List<DebtorResponse> debtors) { }

    // ----- Contas bancárias -----

    @GetMapping(value = "/api/v1/company/bank-accounts", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Lists company bank accounts used as receipt destinations", description = "Requires RECEIVABLES.READ.")
    @ApiResponses({@ApiResponse(responseCode = "200", useReturnTypeSchema = true, description = "Bank accounts"),
            @ApiResponse(responseCode = "401", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail")})
    public List<BankAccountResponse> bankAccounts(@RequestParam(defaultValue = "false") boolean includeInactive) {
        return service.bankAccounts(includeInactive).stream().map(BankAccountResponse::from).toList();
    }

    @PostMapping(value = "/api/v1/company/bank-accounts", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Creates a company bank account", description = "Requires direct RECEIVABLES update authority. Audited.")
    @ApiResponses({@ApiResponse(responseCode = "201", useReturnTypeSchema = true, description = "Created"),
            @ApiResponse(responseCode = "400", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "401", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "409", ref = "#/components/responses/ProblemDetail")})
    public ResponseEntity<BankAccountResponse> createBankAccount(@RequestBody CreateBankAccountRequest request) {
        var created = service.createBankAccount(new ReceivableReceiptDocumentService.CreateBankAccountCommand(
                request.label(), request.bankName(), request.branch(), request.accountNumber()));
        return ResponseEntity.status(HttpStatus.CREATED).body(BankAccountResponse.from(created));
    }

    @PostMapping("/api/v1/company/bank-accounts/{bankAccountId}/deactivation")
    @Operation(summary = "Deactivates a company bank account; past receipts keep it", description = "Requires direct RECEIVABLES update authority. Audited.")
    @ApiResponses({@ApiResponse(responseCode = "204", description = "Deactivated"),
            @ApiResponse(responseCode = "401", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "404", ref = "#/components/responses/ProblemDetail")})
    public ResponseEntity<Void> deactivateBankAccount(@PathVariable UUID bankAccountId) {
        service.deactivateBankAccount(bankAccountId);
        return ResponseEntity.noContent().build();
    }

    // ----- Comprovantes e recibo -----

    @GetMapping(value = RECEIVABLES + "/{receivableId}/settlement-documents", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Lists destination account and proof attachments of each receipt of a title", description = "Requires RECEIVABLES.READ. Reversals are not listed.")
    @ApiResponses({@ApiResponse(responseCode = "200", useReturnTypeSchema = true, description = "Receipt documents"),
            @ApiResponse(responseCode = "401", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "404", ref = "#/components/responses/ProblemDetail")})
    public ResponseEntity<List<SettlementDocumentsResponse>> settlementDocuments(@PathVariable UUID receivableId) {
        var body = service.documents(receivableId).stream().map(value -> new SettlementDocumentsResponse(value.settlementId(),
                BankAccountResponse.from(value.destination()), value.attachments().stream().map(AttachmentResponse::from).toList())).toList();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    @PostMapping(value = RECEIVABLES + "/{receivableId}/settlements/{settlementId}/attachments",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Attaches a payment proof (PDF, JPG or PNG up to 10 MB) to a receipt",
            description = "Requires direct RECEIVABLES create authority. Up to 5 files per receipt; reversals do not accept proofs. Audited.")
    @ApiResponses({@ApiResponse(responseCode = "201", useReturnTypeSchema = true, description = "Stored"),
            @ApiResponse(responseCode = "400", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "401", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "404", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "409", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "415", ref = "#/components/responses/ProblemDetail")})
    public ResponseEntity<AttachmentResponse> upload(@PathVariable UUID receivableId, @PathVariable UUID settlementId,
                                                     @RequestParam MultipartFile file) throws IOException {
        var attachment = service.upload(receivableId, settlementId, file.getOriginalFilename(), file.getContentType(), file.getBytes());
        return ResponseEntity.status(HttpStatus.CREATED).body(AttachmentResponse.from(attachment));
    }

    @GetMapping(RECEIVABLES + "/{receivableId}/settlements/{settlementId}/attachments/{attachmentId}/download")
    @Operation(summary = "Downloads a payment proof of a receipt", description = "Requires RECEIVABLES.READ. Checks size and SHA-256 before returning.")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "File", content = {
            @Content(mediaType = "application/pdf", schema = @Schema(type = "string", format = "binary")),
            @Content(mediaType = "image/jpeg", schema = @Schema(type = "string", format = "binary")),
            @Content(mediaType = "image/png", schema = @Schema(type = "string", format = "binary"))}),
            @ApiResponse(responseCode = "401", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "404", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "503", ref = "#/components/responses/ProblemDetail")})
    public ResponseEntity<byte[]> download(@PathVariable UUID receivableId, @PathVariable UUID settlementId, @PathVariable UUID attachmentId) {
        return file(service.download(receivableId, settlementId, attachmentId));
    }

    @GetMapping(RECEIVABLES + "/{receivableId}/settlements/{settlementId}/receipt")
    @Operation(summary = "Generates the PDF receipt of a confirmed, non-reversed receipt",
            description = "Requires RECEIVABLES.READ and RECEIVABLES.EXPORT. Reversed or reversal entries return 409. Audited as EXPORT.")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "PDF", content = @Content(mediaType = "application/pdf", schema = @Schema(type = "string", format = "binary"))),
            @ApiResponse(responseCode = "401", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "404", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "409", ref = "#/components/responses/ProblemDetail")})
    public ResponseEntity<byte[]> receipt(@PathVariable UUID receivableId, @PathVariable UUID settlementId) {
        return file(service.receipt(receivableId, settlementId));
    }

    // ----- Inadimplência -----

    @GetMapping(value = RECEIVABLES + "/delinquency", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Overdue balances by paying customer, with aging buckets and works",
            description = "Requires RECEIVABLES.READ. Counts titles due before today in the company time zone with a proven outstanding balance. Up to 50 titles listed per debtor.")
    @ApiResponses({@ApiResponse(responseCode = "200", useReturnTypeSchema = true, description = "Delinquency"),
            @ApiResponse(responseCode = "401", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail")})
    public ResponseEntity<DelinquencyResponse> delinquency() {
        var report = delinquency.report();
        var body = new DelinquencyResponse(report.asOf(),
                report.totals().stream().map(total -> new TotalResponse(total.currency(), total.debtors(), total.titles(),
                        money(total.outstandingAmount()), AgingResponse.from(total.aging()))).toList(),
                report.debtors().stream().map(debtor -> new DebtorResponse(debtor.payerCustomerId(), debtor.payerName(), debtor.currency(),
                        debtor.titles(), money(debtor.outstandingAmount()), debtor.oldestDueOn(), debtor.maxDaysOverdue(),
                        AgingResponse.from(debtor.aging()),
                        debtor.works().stream().map(work -> new WorkResponse(work.workId(), work.workName(), work.titles(), money(work.outstandingAmount()))).toList(),
                        debtor.items().stream().map(item -> new TitleResponse(item.receivableId(), item.reference(), item.contractId(), item.contractName(),
                                item.workId(), item.workName(), item.dueOn(), item.daysOverdue(), money(item.outstandingAmount()))).toList(),
                        debtor.itemsTruncated())).toList());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    private static String money(BigDecimal value) {
        return value.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private static ResponseEntity<byte[]> file(ReceivableReceiptDocumentService.File file) {
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(file.contentType())).contentLength(file.content().length)
                .cacheControl(CacheControl.noStore()).header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(file.filename(), StandardCharsets.UTF_8).build().toString())
                .body(file.content());
    }
}
