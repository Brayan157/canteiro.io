package com.renovar.canteiro.io.employees.api;

import com.renovar.canteiro.io.employees.application.EmployeeImportService;
import com.renovar.canteiro.io.shared.api.error.ApiException;
import com.renovar.canteiro.io.shared.api.error.ErrorCode;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;
import java.util.Locale;

@RestController
@RequestMapping("/api/v1/company/employees/import")
@RequiredArgsConstructor
@Tag(name = "Employees")
public class EmployeeImportController {

    private static final long MAX_BYTES = 5L * 1024 * 1024;
    private static final MediaType XLSX = MediaType.parseMediaType(
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");

    private final EmployeeImportService importService;

    @GetMapping(value = "/template", produces = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
    @Operation(summary = "Downloads the XLSX template for importing employees",
            description = "Requires EMPLOYEES.CREATE_DIRECT. Carries no company data.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "XLSX template",
                    content = @Content(mediaType = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                            schema = @Schema(type = "string", format = "binary"))),
            @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail")
    })
    public ResponseEntity<byte[]> template() {
        return ResponseEntity.ok()
                .contentType(XLSX)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename("modelo-importacao-funcionarios.xlsx").build().toString())
                .body(importService.template());
    }

    @PostMapping(value = "/preview", consumes = MediaType.MULTIPART_FORM_DATA_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Checks an employee spreadsheet without saving anything",
            description = "Requires EMPLOYEES.CREATE_DIRECT. Duplicates are checked only inside the current company and "
                    + "inside the file: the same document in another company is allowed. Neither the file nor the rows are stored; "
                    + "the response shows a masked document and never the compensation.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Result of each row",
                    content = @Content(schema = @Schema(implementation = EmployeeImportPreviewResponse.class))),
            @ApiResponse(responseCode = "400", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail")
    })
    public EmployeeImportPreviewResponse preview(@RequestPart("file") MultipartFile file) throws IOException {
        return EmployeeImportPreviewResponse.from(importService.preview(bytes(file)));
    }

    @PostMapping(value = "/confirm", consumes = MediaType.MULTIPART_FORM_DATA_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Imports every row of a checked spreadsheet, or none",
            description = "Requires EMPLOYEES.CREATE_DIRECT and the exact SHA-256 returned by the preview. The file is checked "
                    + "again; any row with an error rejects the whole import. Employment records from the admission date are "
                    + "registered only when the user also holds WORKFORCE.MANAGE_USERS.")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Employees created",
                    content = @Content(schema = @Schema(implementation = EmployeeImportResultResponse.class))),
            @ApiResponse(responseCode = "400", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail"),
            @ApiResponse(responseCode = "409", ref = "#/components/responses/ProblemDetail")
    })
    public ResponseEntity<EmployeeImportResultResponse> confirm(
            @RequestPart("file") MultipartFile file,
            @RequestParam @Size(min = 64, max = 64) String spreadsheetHash) throws IOException {
        EmployeeImportService.Result result = importService.confirm(bytes(file), spreadsheetHash);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(new EmployeeImportResultResponse(result.created(), result.employmentsRegistered()));
    }

    private static byte[] bytes(MultipartFile file) throws IOException {
        if (file == null || file.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.MALFORMED_REQUEST, "Envie a planilha .xlsx.");
        }
        if (file.getSize() > MAX_BYTES) {
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.MALFORMED_REQUEST, "A planilha pode ter no máximo 5 MB.");
        }
        String name = file.getOriginalFilename();
        if (name == null || !name.toLowerCase(Locale.ROOT).endsWith(".xlsx")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.MALFORMED_REQUEST,
                    "Envie a planilha no formato .xlsx, como o modelo.");
        }
        return file.getBytes();
    }

    @Schema(name = "EmployeeImportPreviewResponse")
    public record EmployeeImportPreviewResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String spreadsheetHash,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int totalRows,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int validRows,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int invalidRows,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED,
                    description = "True when the confirmation will also register each employment from the admission date")
            boolean registersEmployment,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<Row> rows) {

        static EmployeeImportPreviewResponse from(EmployeeImportService.Preview preview) {
            List<Row> rows = preview.rows().stream().map(row -> new Row(row.spreadsheetRow(), row.fullName(), row.jobTitle(),
                    row.document(), row.errors().stream().map(error -> new RowError(error.column(), error.message())).toList()))
                    .toList();
            return new EmployeeImportPreviewResponse(preview.spreadsheetHash(), rows.size(),
                    rows.size() - preview.invalidRows(), preview.invalidRows(), preview.registersEmployment(), rows);
        }

        @Schema(name = "EmployeeImportPreviewRow")
        public record Row(
                @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int spreadsheetRow,
                String fullName,
                String jobTitle,
                @Schema(description = "Document type and last digits only") String document,
                @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<RowError> errors) { }

        @Schema(name = "EmployeeImportPreviewError")
        public record RowError(
                @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String column,
                @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String message) { }
    }

    @Schema(name = "EmployeeImportResultResponse")
    public record EmployeeImportResultResponse(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int created,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) int employmentsRegistered) { }
}
