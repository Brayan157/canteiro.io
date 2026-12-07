package com.renovar.canteiro.io.employees.api;

import com.renovar.canteiro.io.employees.application.EmployeeComplianceAttachmentService;
import com.renovar.canteiro.io.employees.domain.EmployeeComplianceAttachment;
import com.renovar.canteiro.io.employees.domain.EmployeeComplianceAttachment.Kind;
import com.renovar.canteiro.io.employees.domain.EmployeeComplianceAttachment.Status;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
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
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.time.Instant;
import java.util.UUID;

@RestController
@Profile({"training-certificates & aso-local & !aso-synthetic", "training-certificates & aso-synthetic & !aso-local"})
@RequiredArgsConstructor
@RequestMapping("/api/v1/company/employees/{employeeId}/training-records/{recordId}/certificate")
public class TrainingCertificateController {
    private final EmployeeComplianceAttachmentService service;

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Quarantines a training certificate PDF",
            description = "Requires EMPLOYEES.VIEW_TRAINING_RECORDS and EMPLOYEES.MANAGE_TRAINING_RECORDS.")
    @ApiResponse(responseCode = "201", description = "Quarantined", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "200", description = "The same PDF is already stored", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "409", description = "The record already has a different certificate")
    public ResponseEntity<TrainingCertificateResponse> upload(@PathVariable UUID employeeId, @PathVariable UUID recordId,
                                                              @RequestPart("file") MultipartFile file) {
        var result = service.upload(Kind.CERTIFICATE, employeeId, recordId, file);
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .cacheControl(CacheControl.noStore()).body(TrainingCertificateResponse.from(result.attachment()));
    }

    @GetMapping
    @Operation(summary = "Reads training certificate status",
            description = "Requires EMPLOYEES.VIEW_TRAINING_RECORDS and EMPLOYEES.VIEW_TRAINING_CERTIFICATE.")
    public ResponseEntity<TrainingCertificateResponse> metadata(@PathVariable UUID employeeId, @PathVariable UUID recordId) {
        return response(service.metadata(Kind.CERTIFICATE, employeeId, recordId));
    }

    @PostMapping("/verification")
    @Operation(summary = "Verifies the quarantined training certificate",
            description = "Requires training read and management. Missing or inconclusive scanner preserves QUARANTINED.")
    public ResponseEntity<TrainingCertificateResponse> verify(@PathVariable UUID employeeId, @PathVariable UUID recordId) {
        return response(service.verify(Kind.CERTIFICATE, employeeId, recordId));
    }

    @GetMapping(value = "/download", produces = MediaType.APPLICATION_PDF_VALUE)
    @Operation(summary = "Downloads an available training certificate",
            description = "Requires training read and certificate access on every request.")
    @ApiResponse(responseCode = "200", description = "Private PDF",
            content = @Content(mediaType = MediaType.APPLICATION_PDF_VALUE, schema = @Schema(type = "string", format = "binary")))
    @ApiResponse(responseCode = "409", description = "The certificate is quarantined or rejected")
    public ResponseEntity<byte[]> download(@PathVariable UUID employeeId, @PathVariable UUID recordId) {
        var file = service.download(Kind.CERTIFICATE, employeeId, recordId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_PDF)
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename("certificado.pdf").build().toString())
                .body(file.bytes());
    }

    private ResponseEntity<TrainingCertificateResponse> response(EmployeeComplianceAttachment attachment) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(TrainingCertificateResponse.from(attachment));
    }

    public record TrainingCertificateResponse(UUID id, String contentType, int sizeBytes, Status status, Instant uploadedAt) {
        static TrainingCertificateResponse from(EmployeeComplianceAttachment attachment) {
            return new TrainingCertificateResponse(attachment.id(), attachment.contentType(), attachment.sizeBytes(),
                    attachment.status(), attachment.uploadedAt());
        }
    }
}
