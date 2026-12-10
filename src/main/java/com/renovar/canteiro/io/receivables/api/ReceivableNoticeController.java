package com.renovar.canteiro.io.receivables.api;

import com.renovar.canteiro.io.receivables.application.ReceivableNoticeService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/company/receivables/{receivableId}/notices")
@RequiredArgsConstructor
@Tag(name = "Receivables")
@ApiResponses({@ApiResponse(responseCode = "401", ref = "#/components/responses/ProblemDetail"),
    @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail"),
    @ApiResponse(responseCode = "404", ref = "#/components/responses/ProblemDetail")})
public class ReceivableNoticeController {
    private final ReceivableNoticeService notices;

    @GetMapping
    @Operation(summary = "Reads the last 50 email notice attempts for a receivable",
            description = "Requires RECEIVABLES.READ and an active READ_FINANCIAL grant on the receivable work."
                    + " Returns current availability and the last 50 attempts, without email address or message contents.")
    @ApiResponse(responseCode = "200", description = "Authorized history and availability", useReturnTypeSchema = true)
    public ResponseEntity<ReceivableNoticeService.ReceivableNoticeHistory> history(@PathVariable UUID receivableId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(notices.history(receivableId));
    }

    @PostMapping
    @Operation(summary = "Requests a single email notice using the official outstanding balance",
            description = "Requires RECEIVABLES.SEND_NOTICE, RECEIVABLES.READ and an active READ_FINANCIAL grant."
                    + " The company, customer, unique active primary contact, amount and due date are derived from the title."
                    + " A replay with the same operationId does not send again. A transport ambiguity remains in history.")
    @ApiResponses({@ApiResponse(responseCode = "201", description = "New attempt recorded", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "200", description = "Existing attempt replayed", useReturnTypeSchema = true),
        @ApiResponse(responseCode = "400", ref = "#/components/responses/ProblemDetail"),
        @ApiResponse(responseCode = "409", ref = "#/components/responses/ProblemDetail")})
    public ResponseEntity<ReceivableNoticeService.ReceivableNoticeItem> send(@PathVariable UUID receivableId,
                                                             @Valid @RequestBody SendNoticeRequest request) {
        var outcome = notices.send(receivableId, request.operationId());
        return ResponseEntity.status(outcome.replayed() ? 200 : 201)
                .cacheControl(CacheControl.noStore()).body(outcome.item());
    }

    public record SendNoticeRequest(@NotNull @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID operationId) { }
}
