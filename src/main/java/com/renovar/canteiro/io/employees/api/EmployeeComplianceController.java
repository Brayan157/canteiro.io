package com.renovar.canteiro.io.employees.api;

import com.renovar.canteiro.io.employees.application.EmployeeComplianceService;
import com.renovar.canteiro.io.employees.domain.EmployeeComplianceRecord;
import com.renovar.canteiro.io.employees.domain.EmployeeComplianceRecord.Category;
import com.renovar.canteiro.io.employees.domain.EmployeeComplianceRecord.ExamType;
import com.renovar.canteiro.io.employees.domain.EmployeeComplianceRecord.HistoryScope;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/company/employees/{employeeId}")
public class EmployeeComplianceController {
    private final EmployeeComplianceService service;

    @GetMapping("/training-records")
    @Operation(summary = "Lists training records", description = "Requires EMPLOYEES.VIEW_TRAINING_RECORDS.")
    public ResponseEntity<List<TrainingRecordResponse>> listTrainingRecords(@PathVariable UUID employeeId,
            @RequestParam(defaultValue = "ALL") HistoryScope scope,
            @RequestParam(defaultValue = "0") @Min(0) int offset,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int limit) {
        var records = service.list(employeeId, Category.TRAINING, scope, offset, limit).stream()
                .map(TrainingRecordResponse::from).toList();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(records);
    }

    @PostMapping("/training-records/{recordId}/renew")
    @Operation(summary = "Renews a specific expired training record",
            description = "Creates the successor and inactivates the source atomically. Requires training read and management permissions.")
    @ApiResponse(responseCode = "201", description = "Renewed", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "200", description = "Same renewal already registered", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "409", description = "Source is ineligible or already has a different renewal")
    public ResponseEntity<TrainingRecordResponse> renewTrainingRecord(@PathVariable UUID employeeId,
            @PathVariable UUID recordId, @Valid @RequestBody TrainingRecordCreateRequest request) {
        var renewal = service.renewTraining(employeeId, recordId, request.title(), request.issuer(),
                request.issuedOn(), request.validUntil());
        return ResponseEntity.status(renewal.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .cacheControl(CacheControl.noStore()).body(TrainingRecordResponse.from(renewal.record()));
    }

    @PostMapping("/training-records")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Records training metadata", description = "Requires training read and management permissions.")
    public ResponseEntity<TrainingRecordResponse> createTrainingRecord(@PathVariable UUID employeeId,
            @Valid @RequestBody TrainingRecordCreateRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(TrainingRecordResponse.from(
                service.recordTraining(employeeId, request.title(), request.issuer(), request.issuedOn(), request.validUntil())));
    }

    @PutMapping("/training-records/{recordId}")
    @Operation(summary = "Corrects the administrative data of a training record",
            description = "Requires training read and management. Use version from the record as expectedVersion.")
    @ApiResponse(responseCode = "200", description = "Corrected training record", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "409", description = "Stale version or dates conflict with the renewal history")
    public ResponseEntity<TrainingRecordResponse> updateTrainingRecord(@PathVariable UUID employeeId,
            @PathVariable UUID recordId, @Valid @RequestBody TrainingRecordUpdateRequest request) {
        var updated = service.correctTraining(employeeId, recordId, request.expectedVersion(),
                request.title(), request.issuer(), request.issuedOn(), request.validUntil());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(TrainingRecordResponse.from(updated));
    }

    @GetMapping("/aso-records")
    @Operation(summary = "Lists administrative ASO metadata", description = "Requires EMPLOYEES.VIEW_OCCUPATIONAL_HEALTH.")
    public ResponseEntity<List<AsoRecordResponse>> listAsoRecords(@PathVariable UUID employeeId,
            @RequestParam(defaultValue = "0") @Min(0) int offset,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int limit) {
        var records = service.list(employeeId, Category.ASO, HistoryScope.ALL, offset, limit)
                .stream().map(AsoRecordResponse::from).toList();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(records);
    }

    @PostMapping("/aso-records")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Records administrative ASO metadata", description = "Requires occupational health read and management permissions.")
    public ResponseEntity<AsoRecordResponse> createAsoRecord(@PathVariable UUID employeeId,
            @Valid @RequestBody AsoRecordCreateRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(AsoRecordResponse.from(
                service.recordAso(employeeId, request.examType(), request.examinedOn(), request.validUntil(), request.examName())));
    }

    @PutMapping("/aso-records/{recordId}")
    @Operation(summary = "Corrects the administrative data of an ASO record",
            description = "Requires occupational health read and management. Use version from the record as expectedVersion.")
    @ApiResponse(responseCode = "200", description = "Corrected ASO record", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "409", description = "Stale record version")
    public ResponseEntity<AsoRecordResponse> updateAsoRecord(@PathVariable UUID employeeId,
            @PathVariable UUID recordId, @Valid @RequestBody AsoRecordUpdateRequest request) {
        var updated = service.correctAso(employeeId, recordId, request.expectedVersion(),
                request.examType(), request.examinedOn(), request.validUntil(), request.examName());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(AsoRecordResponse.from(updated));
    }

    @GetMapping("/occupational-exams")
    @Operation(summary = "Lists administrative occupational exams",
            description = "Requires EMPLOYEES.VIEW_OCCUPATIONAL_HEALTH. The list is separate from ASO records.")
    public ResponseEntity<List<OccupationalExamResponse>> listOccupationalExams(@PathVariable UUID employeeId,
            @RequestParam(defaultValue = "ALL") HistoryScope scope,
            @RequestParam(defaultValue = "0") @Min(0) int offset,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int limit) {
        var exams = service.list(employeeId, Category.EXAM, scope, offset, limit).stream()
                .map(OccupationalExamResponse::from).toList();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(exams);
    }

    @PostMapping("/occupational-exams")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Records an occupational exam by procedure name",
            description = "Requires occupational health read and management. Stores administrative metadata only.")
    public ResponseEntity<OccupationalExamResponse> createOccupationalExam(@PathVariable UUID employeeId,
            @Valid @RequestBody OccupationalExamCreateRequest request) {
        var exam = service.recordOccupationalExam(employeeId, request.examName(), request.examinedOn(), request.validUntil());
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(OccupationalExamResponse.from(exam));
    }

    @PutMapping("/occupational-exams/{recordId}/inactivate")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Inactivates an occupational exam", description = "Preserves the administrative history.")
    public ResponseEntity<Void> inactivateOccupationalExam(@PathVariable UUID employeeId, @PathVariable UUID recordId) {
        service.inactivate(employeeId, Category.EXAM, recordId);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @PutMapping("/training-records/{recordId}/inactivate")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public ResponseEntity<Void> inactivateTrainingRecord(@PathVariable UUID employeeId, @PathVariable UUID recordId) {
        service.inactivate(employeeId, Category.TRAINING, recordId);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    @PutMapping("/aso-records/{recordId}/inactivate")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public ResponseEntity<Void> inactivateAsoRecord(@PathVariable UUID employeeId, @PathVariable UUID recordId) {
        service.inactivate(employeeId, Category.ASO, recordId);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }

    public record TrainingRecordCreateRequest(@NotBlank @Size(max = 160) String title, @Size(max = 160) String issuer,
            @NotNull LocalDate issuedOn, LocalDate validUntil) { }

    public record AsoRecordCreateRequest(@NotNull ExamType examType, @NotNull LocalDate examinedOn, LocalDate validUntil,
            @Size(max = 120) @Pattern(regexp = "[^\\p{C}\\p{Zl}\\p{Zp}]*") String examName) { }

    public record TrainingRecordUpdateRequest(@NotNull @Pattern(regexp = "[0-9a-f]{64}") String expectedVersion,
            @NotBlank @Size(max = 160) String title, @Size(max = 160) String issuer,
            @NotNull LocalDate issuedOn, LocalDate validUntil) { }

    public record AsoRecordUpdateRequest(@NotNull @Pattern(regexp = "[0-9a-f]{64}") String expectedVersion,
            @NotNull ExamType examType, @NotNull LocalDate examinedOn, LocalDate validUntil,
            @Size(max = 120) @Pattern(regexp = "[^\\p{C}\\p{Zl}\\p{Zp}]*") String examName) { }

    public record OccupationalExamCreateRequest(
            @NotBlank @Size(max = 120) @Pattern(regexp = "[^\\p{C}\\p{Zl}\\p{Zp}]+") String examName,
            @NotNull LocalDate examinedOn, LocalDate validUntil) { }

    public record TrainingRecordResponse(UUID id, String title, String issuer, LocalDate issuedOn, LocalDate validUntil,
                                         Instant inactiveAt, UUID renewsRecordId, String version) {
        static TrainingRecordResponse from(EmployeeComplianceRecord record) {
            return new TrainingRecordResponse(record.id(), record.title(), record.issuer(), record.recordedOn(),
                    record.validUntil(), record.inactiveAt(), record.renewsRecordId(), record.version());
        }
    }

    public record AsoRecordResponse(UUID id, ExamType examType, LocalDate examinedOn, LocalDate validUntil,
                                    Instant inactiveAt, String examName, String version) {
        static AsoRecordResponse from(EmployeeComplianceRecord record) {
            return new AsoRecordResponse(record.id(), record.examType(), record.recordedOn(), record.validUntil(),
                    record.inactiveAt(), record.title(), record.version());
        }
    }

    public record OccupationalExamResponse(UUID id, String examName, LocalDate examinedOn, LocalDate validUntil,
                                          Instant inactiveAt) {
        static OccupationalExamResponse from(EmployeeComplianceRecord record) {
            return new OccupationalExamResponse(record.id(), record.title(), record.recordedOn(), record.validUntil(),
                    record.inactiveAt());
        }
    }
}
