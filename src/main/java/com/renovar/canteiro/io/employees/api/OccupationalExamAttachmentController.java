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
@Profile({"occupational-exam-attachments & aso-local & !aso-synthetic",
        "occupational-exam-attachments & aso-synthetic & !aso-local"})
@RequiredArgsConstructor
@RequestMapping("/api/v1/company/employees/{employeeId}/occupational-exams/{recordId}/attachment")
public class OccupationalExamAttachmentController {
    private final EmployeeComplianceAttachmentService service;

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Quarantines administrative proof of an occupational exam",
            description = "Requires occupational health read and management. Send only administrative proof, without clinical results.")
    @ApiResponse(responseCode = "201", description = "Quarantined", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "200", description = "The same PDF is already stored", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "409", description = "The exam already has a different attachment")
    public ResponseEntity<OccupationalExamAttachmentResponse> upload(@PathVariable UUID employeeId,
            @PathVariable UUID recordId, @RequestPart("file") MultipartFile file,
            @Schema(allowableValues = "true") @RequestPart("administrativeOnly") String administrativeOnly) {
        if (!"true".equals(administrativeOnly)) {
            throw new IllegalArgumentException("Confirm that the PDF is administrative proof without clinical results");
        }
        var result = service.upload(Kind.OCCUPATIONAL_EXAM, employeeId, recordId, file);
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .cacheControl(CacheControl.noStore()).body(OccupationalExamAttachmentResponse.from(result.attachment()));
    }

    @GetMapping
    @Operation(summary = "Reads occupational exam attachment status",
            description = "Requires EMPLOYEES.VIEW_OCCUPATIONAL_HEALTH and EMPLOYEES.VIEW_OCCUPATIONAL_EXAM_ATTACHMENT.")
    public ResponseEntity<OccupationalExamAttachmentResponse> metadata(@PathVariable UUID employeeId, @PathVariable UUID recordId) {
        return response(service.metadata(Kind.OCCUPATIONAL_EXAM, employeeId, recordId));
    }

    @PostMapping("/verification")
    @Operation(summary = "Verifies quarantined administrative proof of an occupational exam")
    public ResponseEntity<OccupationalExamAttachmentResponse> verify(@PathVariable UUID employeeId, @PathVariable UUID recordId) {
        return response(service.verify(Kind.OCCUPATIONAL_EXAM, employeeId, recordId));
    }

    @GetMapping(value = "/download", produces = MediaType.APPLICATION_PDF_VALUE)
    @Operation(summary = "Downloads available administrative proof of an occupational exam",
            description = "Requires occupational health read and the specific exam attachment permission on every request.")
    @ApiResponse(responseCode = "200", description = "Private PDF",
            content = @Content(mediaType = MediaType.APPLICATION_PDF_VALUE, schema = @Schema(type = "string", format = "binary")))
    @ApiResponse(responseCode = "409", description = "The attachment is quarantined or rejected")
    public ResponseEntity<byte[]> download(@PathVariable UUID employeeId, @PathVariable UUID recordId) {
        var file = service.download(Kind.OCCUPATIONAL_EXAM, employeeId, recordId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_PDF)
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename("comprovante-exame.pdf").build().toString())
                .body(file.bytes());
    }

    private ResponseEntity<OccupationalExamAttachmentResponse> response(EmployeeComplianceAttachment attachment) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(OccupationalExamAttachmentResponse.from(attachment));
    }

    public record OccupationalExamAttachmentResponse(UUID id, String contentType, int sizeBytes, Status status, Instant uploadedAt) {
        static OccupationalExamAttachmentResponse from(EmployeeComplianceAttachment attachment) {
            return new OccupationalExamAttachmentResponse(attachment.id(), attachment.contentType(), attachment.sizeBytes(),
                    attachment.status(), attachment.uploadedAt());
        }
    }
}
