package com.renovar.canteiro.io.documents.api;

import com.renovar.canteiro.io.documents.application.ContractDocumentService;
import com.renovar.canteiro.io.documents.domain.ContractDocument;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.Instant;
import java.util.UUID;

@RestController
@RequiredArgsConstructor
public class ContractDocumentController {
    private static final String EMPLOYMENT =
            "/api/v1/company/workforce/employments/{employmentId}/contract-terms/{employmentVersion}/document";
    private static final String COMMERCIAL = "/api/v1/company/contracts/{contractId}/document";
    private final ContractDocumentService documents;

    @GetMapping({EMPLOYMENT, COMMERCIAL})
    @ApiResponse(responseCode = "200", description = "Official PDF metadata", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "401", ref = "#/components/responses/ProblemDetail")
    @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail")
    @ApiResponse(responseCode = "404", ref = "#/components/responses/ProblemDetail")
    public ResponseEntity<ContractDocumentResponse> getContractDocument(
            @PathVariable(required = false) UUID employmentId,
            @PathVariable(required = false) @Positive Long employmentVersion,
            @PathVariable(required = false) UUID contractId) {
        var document = documents.metadata(parent(employmentId, contractId), employmentVersion);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response(document, employmentVersion));
    }

    @PostMapping(value = {EMPLOYMENT, COMMERCIAL}, consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ApiResponse(responseCode = "201", description = "PDF stored", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "200", description = "Este PDF já foi enviado.", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "400", ref = "#/components/responses/ProblemDetail")
    @ApiResponse(responseCode = "401", ref = "#/components/responses/ProblemDetail")
    @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail")
    @ApiResponse(responseCode = "404", ref = "#/components/responses/ProblemDetail")
    @ApiResponse(responseCode = "409", ref = "#/components/responses/ProblemDetail")
    @ApiResponse(responseCode = "413", ref = "#/components/responses/ProblemDetail")
    @ApiResponse(responseCode = "503", ref = "#/components/responses/ProblemDetail")
    public ResponseEntity<ContractDocumentResponse> uploadContractDocument(
            @PathVariable(required = false) UUID employmentId,
            @PathVariable(required = false) @Positive Long employmentVersion,
            @PathVariable(required = false) UUID contractId,
            @RequestPart("file") MultipartFile file) throws IOException {
        try (var input = file.getInputStream()) {
            var result = documents.upload(parent(employmentId, contractId), employmentVersion, input, file.getContentType());
            return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK)
                    .cacheControl(CacheControl.noStore()).body(response(result.document(), employmentVersion));
        }
    }

    @GetMapping(value = {EMPLOYMENT + "/download", COMMERCIAL + "/download"}, produces = MediaType.APPLICATION_PDF_VALUE)
    @ApiResponse(responseCode = "200", description = "Original PDF bytes",
            content = @Content(mediaType = MediaType.APPLICATION_PDF_VALUE, schema = @Schema(type = "string", format = "binary")))
    @ApiResponse(responseCode = "401", ref = "#/components/responses/ProblemDetail")
    @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail")
    @ApiResponse(responseCode = "404", ref = "#/components/responses/ProblemDetail")
    @ApiResponse(responseCode = "503", ref = "#/components/responses/ProblemDetail")
    public ResponseEntity<byte[]> downloadContractDocument(
            @PathVariable(required = false) UUID employmentId,
            @PathVariable(required = false) @Positive Long employmentVersion,
            @PathVariable(required = false) UUID contractId,
            @RequestParam(defaultValue = "false") boolean inline) {
        byte[] bytes = documents.download(parent(employmentId, contractId), employmentVersion);
        var disposition = inline ? ContentDisposition.inline() : ContentDisposition.attachment();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_PDF)
                .contentLength(bytes.length)
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.filename(filename(employmentVersion)).build().toString())
                .header("X-Content-Type-Options", "nosniff").body(bytes);
    }

    private UUID parent(UUID employmentId, UUID contractId) {
        return employmentId == null ? contractId : employmentId;
    }

    private ContractDocumentResponse response(ContractDocument document, Long version) {
        return new ContractDocumentResponse(document.id(), filename(version), MediaType.APPLICATION_PDF_VALUE,
                document.sizeBytes(), document.createdAt());
    }

    private String filename(Long version) {
        return version == null ? "contrato-prestacao-servicos.pdf" : "contrato-trabalho.pdf";
    }

    public record ContractDocumentResponse(UUID id, String filename, String contentType, int sizeBytes, Instant createdAt) { }
}
