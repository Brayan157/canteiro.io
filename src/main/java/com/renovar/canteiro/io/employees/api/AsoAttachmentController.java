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
@Profile({"aso-synthetic & !aso-local", "aso-local & !aso-synthetic"})
@RequiredArgsConstructor
@RequestMapping("/api/v1/company/employees/{employeeId}/aso-records/{recordId}/attachment")
public class AsoAttachmentController {
    private final EmployeeComplianceAttachmentService service;

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Quarantines an ASO attachment",
            description = "Requires the ASO attachment service and occupational health view and management permissions.")
    @ApiResponse(responseCode = "201", description = "Quarantined", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "200", description = "Equivalent attachment already stored", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "409", description = "Exam already has a different attachment")
    public ResponseEntity<AsoAttachmentResponse> upload(@PathVariable UUID employeeId, @PathVariable UUID recordId,
                                                        @RequestPart("file") MultipartFile file) {
        var upload = service.upload(Kind.ASO, employeeId, recordId, file);
        return ResponseEntity.status(upload.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .cacheControl(CacheControl.noStore()).body(AsoAttachmentResponse.from(upload.attachment()));
    }

    @GetMapping
    @Operation(summary = "Reads ASO attachment status",
            description = "Requires EMPLOYEES.VIEW_OCCUPATIONAL_HEALTH and EMPLOYEES.VIEW_ASO_ATTACHMENT.")
    public ResponseEntity<AsoAttachmentResponse> metadata(@PathVariable UUID employeeId, @PathVariable UUID recordId) {
        return metadata(service.metadata(Kind.ASO, employeeId, recordId));
    }

    @PostMapping("/verification")
    @Operation(summary = "Requests local verification of the quarantined attachment",
            description = "Requires occupational health view and management. Missing or inconclusive scanner preserves QUARANTINED.")
    public ResponseEntity<AsoAttachmentResponse> verify(@PathVariable UUID employeeId, @PathVariable UUID recordId) {
        return metadata(service.verify(Kind.ASO, employeeId, recordId));
    }

    @GetMapping(value = "/download", produces = {MediaType.APPLICATION_PDF_VALUE, MediaType.IMAGE_JPEG_VALUE, MediaType.IMAGE_PNG_VALUE})
    @Operation(summary = "Downloads an available ASO attachment",
            description = "Requires EMPLOYEES.VIEW_OCCUPATIONAL_HEALTH and EMPLOYEES.VIEW_ASO_ATTACHMENT on every request.")
    @ApiResponse(responseCode = "200", description = "Private file", content = {
        @Content(mediaType = MediaType.APPLICATION_PDF_VALUE, schema = @Schema(type = "string", format = "binary")),
        @Content(mediaType = MediaType.IMAGE_JPEG_VALUE, schema = @Schema(type = "string", format = "binary")),
        @Content(mediaType = MediaType.IMAGE_PNG_VALUE, schema = @Schema(type = "string", format = "binary"))
    })
    @ApiResponse(responseCode = "409", description = "Attachment is quarantined or rejected")
    public ResponseEntity<byte[]> download(@PathVariable UUID employeeId, @PathVariable UUID recordId) {
        var file = service.download(Kind.ASO, employeeId, recordId);
        String extension = switch (file.contentType()) {
            case MediaType.APPLICATION_PDF_VALUE -> "pdf";
            case MediaType.IMAGE_JPEG_VALUE -> "jpg";
            case MediaType.IMAGE_PNG_VALUE -> "png";
            default -> throw new IllegalStateException("Unsupported stored ASO content type");
        };
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.parseMediaType(file.contentType()))
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename("aso." + extension).build().toString())
                .body(file.bytes());
    }

    private ResponseEntity<AsoAttachmentResponse> metadata(EmployeeComplianceAttachment attachment) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(AsoAttachmentResponse.from(attachment));
    }

    public record AsoAttachmentResponse(UUID id, String contentType, int sizeBytes, Status status, Instant uploadedAt) {
        static AsoAttachmentResponse from(EmployeeComplianceAttachment attachment) {
            return new AsoAttachmentResponse(attachment.id(), attachment.contentType(), attachment.sizeBytes(),
                    attachment.status(), attachment.uploadedAt());
        }
    }
}
