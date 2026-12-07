package com.renovar.canteiro.io.workforce.api;

import com.renovar.canteiro.io.access.domain.ChangeAuthorizationMode;
import com.renovar.canteiro.io.access.domain.ChangeOperation;
import com.renovar.canteiro.io.workforce.application.EmploymentPeriodService;
import com.renovar.canteiro.io.workforce.application.EmploymentPeriodService.PeriodChange;
import com.renovar.canteiro.io.workforce.domain.EmploymentContractTerm.ContractType;
import com.renovar.canteiro.io.workforce.domain.EmploymentDates;
import com.renovar.canteiro.io.workforce.domain.EmploymentDates.Kind;
import com.renovar.canteiro.io.workforce.domain.EmploymentDates.Status;
import com.renovar.canteiro.io.workforce.domain.EmploymentPeriod;
import com.renovar.canteiro.io.workforce.domain.EmploymentPeriodRepository.Deadline;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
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
@RequestMapping(value = "/api/v1/company/workforce", produces = MediaType.APPLICATION_JSON_VALUE)
public class EmploymentDatesController {
    private static final String PERIODS = "/employments/{employmentId}/periods/{kind}";
    private final EmploymentPeriodService service;

    @GetMapping("/employment-dates")
    @Operation(summary = "Lists official employment deadlines visible to HR",
            description = "Ordered by planned end, missing ends last. Without a filter, only authorized categories are returned.")
    @ApiResponse(responseCode = "200", description = "Authorized employment deadlines")
    @ApiResponse(responseCode = "400", ref = "#/components/responses/ProblemDetail")
    @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail")
    public ResponseEntity<EmploymentDeadlinesResponse> listEmploymentDates(@RequestParam(required = false) Kind kind,
            @RequestParam(defaultValue = "0") @Min(0) int offset, @RequestParam(defaultValue = "20") @Min(1) @Max(100) int limit) {
        var page = service.overview(kind, offset, limit);
        var items = page.items().stream().limit(limit).map(row -> EmploymentDeadlineResponse.from(row, page.asOf())).toList();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new EmploymentDeadlinesResponse(
                page.asOf(), EmploymentDates.ZONE.getId(), offset, limit, page.items().size() > limit, items));
    }

    @GetMapping(PERIODS)
    @Operation(summary = "Lists current vacation or notice-period records for a single employment")
    @ApiResponse(responseCode = "200", description = "Official periods")
    @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail")
    @ApiResponse(responseCode = "404", ref = "#/components/responses/ProblemDetail")
    public ResponseEntity<EmploymentPeriodsResponse> listEmploymentPeriods(@PathVariable UUID employmentId,
            @PathVariable PeriodKind kind, @RequestParam(defaultValue = "0") @Min(0) int offset,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int limit) {
        var page = service.history(employmentId, kind.domainKind(), null, offset, limit);
        var items = page.items().stream().limit(limit)
                .map(row -> EmploymentPeriodResponse.from(row, page.asOf(), page.endedOn())).toList();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new EmploymentPeriodsResponse(
                employmentId, page.asOf(), page.endedOn(), offset, limit, page.items().size() > limit, items));
    }

    @GetMapping(PERIODS + "/{periodId}/revisions")
    @Operation(summary = "Lists immutable revisions of one vacation or notice period, newest first")
    @ApiResponse(responseCode = "200", description = "Official revisions")
    @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail")
    @ApiResponse(responseCode = "404", ref = "#/components/responses/ProblemDetail")
    public ResponseEntity<EmploymentPeriodRevisionsResponse> listEmploymentPeriodRevisions(@PathVariable UUID employmentId,
            @PathVariable PeriodKind kind, @PathVariable UUID periodId,
            @RequestParam(defaultValue = "0") @Min(0) int offset, @RequestParam(defaultValue = "20") @Min(1) @Max(100) int limit) {
        var page = service.history(employmentId, kind.domainKind(), periodId, offset, limit);
        var items = page.items().stream().limit(limit).map(EmploymentPeriodRevisionResponse::from).toList();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new EmploymentPeriodRevisionsResponse(
                employmentId, periodId, offset, limit, page.items().size() > limit, items));
    }

    @PutMapping(PERIODS + "/{periodId}")
    @Operation(summary = "Creates, corrects or cancels an administrative employment period")
    @ApiResponse(responseCode = "200", description = "Official revision",
            content = @Content(schema = @Schema(implementation = EmploymentPeriodMutationResponse.class)))
    @ApiResponse(responseCode = "202", description = "Pending approval",
            content = @Content(schema = @Schema(implementation = EmploymentPeriodApprovalResponse.class)))
    @ApiResponse(responseCode = "400", ref = "#/components/responses/ProblemDetail")
    @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail")
    @ApiResponse(responseCode = "404", ref = "#/components/responses/ProblemDetail")
    @ApiResponse(responseCode = "409", ref = "#/components/responses/ProblemDetail")
    public ResponseEntity<?> changeEmploymentPeriod(@PathVariable UUID employmentId, @PathVariable PeriodKind kind,
            @PathVariable UUID periodId, @Valid @RequestBody EmploymentPeriodUpdateRequest request) {
        var change = new PeriodChange(request.operation(), request.expectedVersion(), request.startedOn(),
                request.plannedEndOn(), request.reason());
        var result = service.change(employmentId, kind.domainKind(), periodId, change);
        if (result.changeRequestId() != null) {
            return ResponseEntity.accepted().cacheControl(CacheControl.noStore())
                    .body(new EmploymentPeriodApprovalResponse(ChangeAuthorizationMode.REQUEST_APPROVAL, result.changeRequestId()));
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new EmploymentPeriodMutationResponse(
                result.asOf(), EmploymentPeriodResponse.from(result.period(), result.asOf(), result.endedOn())));
    }

    public enum PeriodKind {
        VACATION, NOTICE_PERIOD;

        private Kind domainKind() {
            return Kind.valueOf(name());
        }
    }

    public record EmploymentPeriodUpdateRequest(@NotNull ChangeOperation operation, @NotNull @PositiveOrZero Long expectedVersion,
            LocalDate startedOn, LocalDate plannedEndOn, @Size(max = 500) String reason) { }

    public record EmploymentPeriodResponse(UUID id, long version, Kind kind, ChangeOperation operation,
            Status status, LocalDate startedOn, LocalDate plannedEndOn, String reason, UUID recordedByUserId, Instant recordedAt) {
        private static EmploymentPeriodResponse from(EmploymentPeriod period, LocalDate asOf, LocalDate endedOn) {
            return new EmploymentPeriodResponse(period.id(), period.version(), period.kind(), period.operation(),
                    period.status(asOf, endedOn), period.startedOn(), period.plannedEndOn(), period.reason(),
                    period.recordedByUserId(), period.recordedAt());
        }
    }

    public record EmploymentPeriodsResponse(UUID employmentId, LocalDate asOf, LocalDate endedOn, int offset,
            int limit, boolean hasMore, List<EmploymentPeriodResponse> items) { }

    public record EmploymentPeriodRevisionResponse(long version, ChangeOperation operation, LocalDate startedOn,
            LocalDate plannedEndOn, String reason, UUID recordedByUserId, Instant recordedAt) {
        private static EmploymentPeriodRevisionResponse from(EmploymentPeriod period) {
            return new EmploymentPeriodRevisionResponse(period.version(), period.operation(), period.startedOn(),
                    period.plannedEndOn(), period.reason(), period.recordedByUserId(), period.recordedAt());
        }
    }

    public record EmploymentPeriodRevisionsResponse(UUID employmentId, UUID periodId, int offset, int limit,
            boolean hasMore, List<EmploymentPeriodRevisionResponse> items) { }

    public record EmploymentPeriodMutationResponse(LocalDate asOf, EmploymentPeriodResponse period) { }
    public record EmploymentPeriodApprovalResponse(ChangeAuthorizationMode mode, UUID changeRequestId) { }

    public record EmploymentDeadlineResponse(UUID employeeId, String employeeName, UUID employmentId, UUID periodId,
            Kind kind, ContractType contractType, Status status, LocalDate startedOn,
            @Schema(types = {"string", "null"}, format = "date",
                    description = "Null when a legacy fixed term has no recorded end date") LocalDate plannedEndOn) {
        private static EmploymentDeadlineResponse from(Deadline row, LocalDate asOf) {
            Status status = row.kind() == Kind.VACATION ? Status.IN_PROGRESS
                    : EmploymentDates.deadlineStatus(row.startedOn(), row.plannedEndOn(), asOf);
            return new EmploymentDeadlineResponse(row.employeeId(), row.employeeName(), row.employmentId(),
                    row.periodId(), row.kind(), row.contractType(), status, row.startedOn(), row.plannedEndOn());
        }
    }

    public record EmploymentDeadlinesResponse(LocalDate asOf, String timeZone, int offset, int limit,
            boolean hasMore, List<EmploymentDeadlineResponse> items) { }
}
