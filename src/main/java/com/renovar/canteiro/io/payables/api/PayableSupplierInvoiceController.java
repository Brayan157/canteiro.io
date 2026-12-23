package com.renovar.canteiro.io.payables.api;

import com.renovar.canteiro.io.payables.application.PayableSupplierInvoiceService;
import com.renovar.canteiro.io.payables.domain.PayableSupplierInvoiceRepository.Source;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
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
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/company/payables/groups/{financialGroupId}/supplier-invoice")
@Tag(name = "Payables")
@ApiResponses({@ApiResponse(responseCode = "401", ref = "#/components/responses/ProblemDetail"),
    @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail"),
    @ApiResponse(responseCode = "404", ref = "#/components/responses/ProblemDetail")})
public class PayableSupplierInvoiceController {
    private final PayableSupplierInvoiceService service;

    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Read private supplier invoice metadata for an official payable group",
            description = "Requires PAYABLES.READ and READ_FINANCIAL on work-scoped titles. Company is derived from the session.")
    @ApiResponse(responseCode = "200", useReturnTypeSchema = true)
    public ResponseEntity<SupplierInvoiceResponse> read(@PathVariable UUID financialGroupId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(SupplierInvoiceResponse.from(service.read(financialGroupId)));
    }

    @PutMapping(value = "/source", consumes = MediaType.MULTIPART_FORM_DATA_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Preserve a processed NF-e model 55 source for an official payable group",
            description = "Requires PAYABLES.READ, direct creation authority and READ_FINANCIAL when scoped to a work."
                    + " Matches issuer and buyer documents, BRL and any declared installments. Records documentary evidence only.")
    @ApiResponses({@ApiResponse(responseCode = "200", description = "Identical file already preserved", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "201", description = "Source preserved", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", ref = "#/components/responses/ProblemDetail"),
        @ApiResponse(responseCode = "409", ref = "#/components/responses/ProblemDetail")})
    public ResponseEntity<SupplierInvoiceResponse> upload(@PathVariable UUID financialGroupId,
            @Parameter(schema = @Schema(type = "string", format = "binary")) @RequestParam MultipartFile file) throws IOException {
        if (file.getSize() > PayableSupplierInvoiceService.MAX_BYTES) {
            throw new IllegalArgumentException("O arquivo da NF-e passa de 10 MB.");
        }
        var result = service.upload(financialGroupId, file.getOriginalFilename(), file.getContentType(), file.getBytes());
        return ResponseEntity.status(result.created() ? 201 : 200).cacheControl(CacheControl.noStore())
                .body(SupplierInvoiceResponse.from(result.source()));
    }

    @GetMapping(value = "/source", produces = MediaType.APPLICATION_XML_VALUE)
    @Operation(summary = "Download the original supplier NF-e XML privately",
            description = "Requires PAYABLES.READ, PAYABLES.EXPORT and READ_FINANCIAL when scoped to a work. The download is audited.")
    @ApiResponse(responseCode = "200", content = @Content(mediaType = MediaType.APPLICATION_XML_VALUE,
            schema = @Schema(type = "string", format = "binary")))
    public ResponseEntity<byte[]> download(@PathVariable UUID financialGroupId) {
        var file = service.download(financialGroupId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_XML)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(file.filename()).build().toString())
                .header("X-Content-Type-Options", "nosniff").contentLength(file.content().length).body(file.content());
    }

    public record SupplierInvoiceResponse(UUID financialGroupId, String accessKey, String invoiceNumber, LocalDate issuedOn,
                                          String filename, long sizeBytes, Instant uploadedAt) {
        static SupplierInvoiceResponse from(Source source) {
            return new SupplierInvoiceResponse(source.groupId(), source.accessKey(), source.invoiceNumber(), source.issuedOn(),
                    source.filename(), source.sizeBytes(), source.uploadedAt());
        }
    }
}
