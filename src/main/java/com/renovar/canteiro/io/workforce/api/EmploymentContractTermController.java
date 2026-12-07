package com.renovar.canteiro.io.workforce.api;

import com.renovar.canteiro.io.workforce.application.EmploymentContractTermService;
import com.renovar.canteiro.io.workforce.domain.EmploymentContractTerm;
import com.renovar.canteiro.io.workforce.domain.EmploymentContractTerm.ContractType;
import com.renovar.canteiro.io.workforce.domain.EmploymentDates.Status;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/company/workforce/employments/{employmentId}/contract-terms")
public class EmploymentContractTermController {
    private final EmploymentContractTermService service;

    @GetMapping
    @Operation(summary = "Lists employment contract term revisions", description = "Requires EMPLOYEES.VIEW_EMPLOYMENT_TERMS.")
    public ResponseEntity<EmploymentContractTermsResponse> listEmploymentContractTerms(@PathVariable UUID employmentId,
            @RequestParam(defaultValue = "0") @Min(0) int offset,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int limit) {
        var history = service.history(employmentId, offset, limit);
        var response = new EmploymentContractTermsResponse(history.employmentId(), history.version(),
                history.startedOn(), history.endedOn(), history.asOf(), history.status(),
                history.current() == null ? null : EmploymentContractTermResponse.from(history.current()),
                history.revisions().stream().map(EmploymentContractTermResponse::from).toList());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response);
    }

    @PutMapping
    @Operation(summary = "Records a versioned employment contract term",
            description = "Requires EMPLOYEES.VIEW_EMPLOYMENT_TERMS and EMPLOYEES.MANAGE_EMPLOYMENT_TERMS.")
    public ResponseEntity<EmploymentContractTermResponse> recordEmploymentContractTerm(@PathVariable UUID employmentId,
            @Valid @RequestBody EmploymentContractTermUpdateRequest request) {
        var term = service.record(employmentId, request.expectedVersion(), request.operation(),
                request.contractType(), request.plannedEndOn(), request.operationId());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(EmploymentContractTermResponse.from(term));
    }

    public record EmploymentContractTermUpdateRequest(@NotNull @PositiveOrZero Long expectedVersion,
            @NotNull EmploymentContractTerm.Operation operation, @NotNull ContractType contractType,
            LocalDate plannedEndOn, UUID operationId) { }

    public record EmploymentContractTermsResponse(UUID employmentId, long version, LocalDate startedOn, LocalDate endedOn,
            LocalDate asOf, Status status, EmploymentContractTermResponse current,
            List<EmploymentContractTermResponse> revisions) { }

    public record EmploymentContractTermResponse(long employmentVersion, EmploymentContractTerm.Operation operation, ContractType contractType,
            LocalDate plannedEndOn, UUID recordedByUserId, Instant recordedAt) {
        static EmploymentContractTermResponse from(EmploymentContractTerm term) {
            return new EmploymentContractTermResponse(term.employmentVersion(), term.operation(), term.contractType(),
                    term.plannedEndOn(), term.recordedByUserId(), term.recordedAt());
        }
    }
}
