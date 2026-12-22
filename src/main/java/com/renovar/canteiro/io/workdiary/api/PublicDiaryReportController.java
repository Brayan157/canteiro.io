package com.renovar.canteiro.io.workdiary.api;

import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import com.renovar.canteiro.io.workdiary.application.DiaryReportService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.LocalDate;

/** Única consulta pública do diário: confirma a emissão pelo código impresso, sem conteúdo do diário. */
@RestController
@RequestMapping("/api/v1/public/diary-reports")
@RequiredArgsConstructor
public class PublicDiaryReportController {
    private final DiaryReportService reports;

    @GetMapping("/{code}")
    @SecurityRequirements
    @Operation(summary = "Verifies an issued diary PDF by its printed code",
            description = "Public. Returns only issuer, work, period, issue date and the SHA-256 of the issued file, so the "
                    + "holder can compare the file locally. No diary content is returned.")
    @ApiResponse(responseCode = "200", description = "Issued report found", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "404", ref = "#/components/responses/ProblemDetail")
    public ResponseEntity<DiaryReportVerificationResponse> verifyDiaryReport(@PathVariable String code) {
        var report = reports.verify(code).orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, ErrorCode.RESOURCE_NOT_FOUND,
                "Nenhum documento foi emitido com este código."));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new DiaryReportVerificationResponse(
                report.companyName(), report.workName(), report.from(), report.through(), report.filtered(), report.issuedAt(),
                report.sha256()));
    }

    public record DiaryReportVerificationResponse(String companyName, String workName, LocalDate from, LocalDate through,
                                                  boolean filtered, Instant issuedAt, String sha256) {
    }
}
