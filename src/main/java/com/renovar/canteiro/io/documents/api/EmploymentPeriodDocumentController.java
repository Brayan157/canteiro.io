package com.renovar.canteiro.io.documents.api;

import com.renovar.canteiro.io.documents.api.ContractDocumentController.ContractDocumentResponse;
import com.renovar.canteiro.io.documents.application.ContractDocumentService;
import com.renovar.canteiro.io.documents.domain.ContractDocument;
import com.renovar.canteiro.io.documents.domain.ContractDocument.PeriodRevision;
import com.renovar.canteiro.io.workforce.api.EmploymentDatesController.PeriodKind;
import com.renovar.canteiro.io.workforce.domain.EmploymentDates.Kind;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.constraints.Positive;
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
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/company/workforce/employments/{employmentId}/periods/{kind}/{periodId}/revisions/{version}/document")
@RequiredArgsConstructor
public class EmploymentPeriodDocumentController {
    private final ContractDocumentService documents;

    @GetMapping
    @ApiResponse(responseCode = "200", description = "Official revision PDF metadata", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "401", ref = "#/components/responses/ProblemDetail")
    @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail")
    @ApiResponse(responseCode = "404", ref = "#/components/responses/ProblemDetail")
    public ResponseEntity<ContractDocumentResponse> getEmploymentPeriodDocument(@PathVariable UUID employmentId,
            @PathVariable PeriodKind kind, @PathVariable UUID periodId, @PathVariable @Positive long version) {
        var document = documents.periodMetadata(new PeriodRevision(employmentId, Kind.valueOf(kind.name()), periodId, version));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(metadata(document, kind));
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ApiResponse(responseCode = "201", description = "PDF stored", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "200", description = "Same PDF already stored", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "400", ref = "#/components/responses/ProblemDetail")
    @ApiResponse(responseCode = "401", ref = "#/components/responses/ProblemDetail")
    @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail")
    @ApiResponse(responseCode = "404", ref = "#/components/responses/ProblemDetail")
    @ApiResponse(responseCode = "409", ref = "#/components/responses/ProblemDetail")
    @ApiResponse(responseCode = "413", ref = "#/components/responses/ProblemDetail")
    @ApiResponse(responseCode = "503", ref = "#/components/responses/ProblemDetail")
    public ResponseEntity<ContractDocumentResponse> uploadEmploymentPeriodDocument(@PathVariable UUID employmentId,
            @PathVariable PeriodKind kind, @PathVariable UUID periodId, @PathVariable @Positive long version,
            @RequestPart("file") MultipartFile file) throws IOException {
        try (var input = file.getInputStream()) {
            var result = documents.uploadPeriod(new PeriodRevision(employmentId, Kind.valueOf(kind.name()), periodId, version),
                    input, file.getContentType());
            return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK)
                    .cacheControl(CacheControl.noStore()).body(metadata(result.document(), kind));
        }
    }

    @GetMapping(value = "/download", produces = MediaType.APPLICATION_PDF_VALUE)
    @ApiResponse(responseCode = "200", description = "Original PDF bytes",
            content = @Content(mediaType = MediaType.APPLICATION_PDF_VALUE, schema = @Schema(type = "string", format = "binary")))
    @ApiResponse(responseCode = "401", ref = "#/components/responses/ProblemDetail")
    @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail")
    @ApiResponse(responseCode = "404", ref = "#/components/responses/ProblemDetail")
    @ApiResponse(responseCode = "503", ref = "#/components/responses/ProblemDetail")
    public ResponseEntity<byte[]> downloadEmploymentPeriodDocument(@PathVariable UUID employmentId,
            @PathVariable PeriodKind kind, @PathVariable UUID periodId, @PathVariable @Positive long version,
            @RequestParam(defaultValue = "false") boolean inline) {
        byte[] bytes = documents.downloadPeriod(new PeriodRevision(employmentId, Kind.valueOf(kind.name()), periodId, version));
        var disposition = inline ? ContentDisposition.inline() : ContentDisposition.attachment();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_PDF)
                .contentLength(bytes.length)
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.filename(filename(kind)).build().toString())
                .header("X-Content-Type-Options", "nosniff").body(bytes);
    }

    private ContractDocumentResponse metadata(ContractDocument document, PeriodKind kind) {
        return new ContractDocumentResponse(document.id(), filename(kind), MediaType.APPLICATION_PDF_VALUE,
                document.sizeBytes(), document.createdAt());
    }

    private String filename(PeriodKind kind) {
        return kind == PeriodKind.VACATION ? "ferias.pdf" : "aviso-previo.pdf";
    }
}
