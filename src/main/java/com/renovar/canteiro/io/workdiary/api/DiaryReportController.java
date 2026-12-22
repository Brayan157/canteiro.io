package com.renovar.canteiro.io.workdiary.api;

import com.renovar.canteiro.io.workdiary.application.DiaryReportService;
import com.renovar.canteiro.io.workdiary.domain.DiaryReport;
import com.renovar.canteiro.io.workdiary.domain.WorkDiary.Responsibility;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/company/works/{workId}/diary/reports")
@RequiredArgsConstructor
public class DiaryReportController {
    private final DiaryReportService reports;

    @PostMapping("/pdf")
    @Operation(summary = "Issues the verifiable diary PDF of a period",
            description = "Requires WORK_DIARY.READ, WORK_DIARY.EXPORT and a current READ grant for this work. Up to 93 days and "
                    + "150 occurrence photos. The file is stored exactly as issued. Employee names are never included. Informed "
                    + "impact days are not an official schedule delay. A responsibility filter is declared inside the PDF.")
    @ApiResponse(responseCode = "201", description = "Report issued", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "400", ref = "#/components/responses/ProblemDetail")
    @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail")
    @ApiResponse(responseCode = "404", ref = "#/components/responses/ProblemDetail")
    public ResponseEntity<DiaryReportResponse> issueDiaryReport(@PathVariable UUID workId,
                                                               @Valid @RequestBody DiaryReportRequest request) {
        var filter = request.responsibilities() == null ? Set.<Responsibility>of() : request.responsibilities();
        return ResponseEntity.status(201).cacheControl(CacheControl.noStore())
                .body(DiaryReportResponse.from(reports.issue(workId, request.from(), request.through(), filter)));
    }

    @GetMapping
    @Operation(summary = "Lists issued diary PDFs, newest first",
            description = "Requires WORK_DIARY.READ, WORK_DIARY.EXPORT and a current READ grant for this work.")
    public ResponseEntity<List<DiaryReportResponse>> listDiaryReports(@PathVariable UUID workId,
            @RequestParam(defaultValue = "0") @Min(0) int offset,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int limit) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(reports.list(workId, offset, limit).stream().map(DiaryReportResponse::from).toList());
    }

    @GetMapping("/{reportId}/pdf")
    @Operation(summary = "Downloads the exact issued diary PDF",
            description = "Requires WORK_DIARY.READ, WORK_DIARY.EXPORT and a current READ grant. Integrity is checked before sending.")
    @ApiResponse(responseCode = "200", description = "Issued PDF",
            content = @Content(mediaType = MediaType.APPLICATION_PDF_VALUE, schema = @Schema(type = "string", format = "binary")))
    @ApiResponse(responseCode = "404", ref = "#/components/responses/ProblemDetail")
    public ResponseEntity<byte[]> downloadDiaryReport(@PathVariable UUID workId, @PathVariable UUID reportId) {
        var file = reports.download(workId, reportId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_PDF)
                .contentLength(file.bytes().length)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(file.filename()).build().toString())
                .header("X-Content-Type-Options", "nosniff").body(file.bytes());
    }

    public record DiaryReportRequest(@NotNull LocalDate from, @NotNull LocalDate through,
                                     @Schema(description = "Empty or absent includes every occurrence.")
                                     @Size(max = 5) Set<@NotNull Responsibility> responsibilities) {
    }

    public record DiaryReportResponse(UUID id, String code, LocalDate from, LocalDate through, boolean filtered, int sizeBytes,
                                      Instant issuedAt) {
        static DiaryReportResponse from(DiaryReport report) {
            return new DiaryReportResponse(report.id(), DiaryReportService.formatCode(report.code()), report.from(),
                    report.through(), report.filtered(), report.sizeBytes(), report.issuedAt());
        }
    }
}
