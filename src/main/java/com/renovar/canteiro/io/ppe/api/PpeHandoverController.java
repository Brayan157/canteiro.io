package com.renovar.canteiro.io.ppe.api;

import com.renovar.canteiro.io.ppe.api.PpeHandoverRequests.PpeExternalPersonCreateRequest;
import com.renovar.canteiro.io.ppe.api.PpeHandoverRequests.PpeExternalPersonUpdateRequest;
import com.renovar.canteiro.io.ppe.api.PpeHandoverRequests.PpeHandoverCancelRequest;
import com.renovar.canteiro.io.ppe.api.PpeHandoverRequests.PpeHandoverCreateRequest;
import com.renovar.canteiro.io.ppe.api.PpeHandoverRequests.PpeItemPhotoUploadRequest;
import com.renovar.canteiro.io.ppe.api.PpeHandoverRequests.PpeReturnResolveRequest;
import com.renovar.canteiro.io.ppe.api.PpeHandoverRequests.PpeSignatureUploadRequest;
import com.renovar.canteiro.io.ppe.api.PpeHandoverResponses.PpeHandoverResponse;
import com.renovar.canteiro.io.ppe.api.PpeHandoverResponses.PpeItemPhotoResponse;
import com.renovar.canteiro.io.ppe.api.PpeHandoverResponses.PpePersonDetailResponse;
import com.renovar.canteiro.io.ppe.api.PpeHandoverResponses.PpePersonResponse;
import com.renovar.canteiro.io.ppe.api.PpeHandoverResponses.PpePersonSummaryResponse;
import com.renovar.canteiro.io.ppe.api.PpeHandoverResponses.PpeWaitingReturnResponse;
import com.renovar.canteiro.io.ppe.application.PpeFile;
import com.renovar.canteiro.io.ppe.application.PpeHandoverService;
import com.renovar.canteiro.io.ppe.application.PpeItemPhotoService;
import com.renovar.canteiro.io.ppe.application.PpePeopleService;
import com.renovar.canteiro.io.ppe.application.PpeSheetService;
import com.renovar.canteiro.io.ppe.application.PpeSignatureService;
import com.renovar.canteiro.io.ppe.domain.PpePeopleRepository;
import com.renovar.canteiro.io.ppe.domain.PpePersonType;
import com.renovar.canteiro.io.ppe.domain.PpeSheetContent;
import com.renovar.canteiro.io.shared.api.pagination.PageQuery;
import com.renovar.canteiro.io.shared.api.pagination.PageResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.time.LocalDate;
import java.util.Set;
import java.util.UUID;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/company/ppe")
@Tag(name = "PPE deliveries", description = "PPE delivery, exchange, return, signature and sheet. Every operation requires PPE.READ. Without "
        + "PPE.ACCESS_ALL_WAREHOUSES, only people assigned today to works granted to the user are reachable.")
@ApiResponses({@ApiResponse(responseCode = "400", ref = "#/components/responses/ProblemDetail"),
        @ApiResponse(responseCode = "401", ref = "#/components/responses/ProblemDetail"),
        @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail"),
        @ApiResponse(responseCode = "404", ref = "#/components/responses/ProblemDetail"),
        @ApiResponse(responseCode = "409", ref = "#/components/responses/ProblemDetail")})
public class PpeHandoverController {
    private final PpePeopleService people;
    private final PpeHandoverService handovers;
    private final PpeSignatureService signatures;
    private final PpeSheetService sheets;
    private final PpeItemPhotoService photos;

    @GetMapping(value = "/people", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Lists people who can receive PPE", description = "Search matches name, registration number, job title or employer. "
            + "Inactive people appear only while they still hold PPE or have a pending signature.")
    @ApiResponse(responseCode = "200", useReturnTypeSchema = true)
    public PageResponse<PpePersonSummaryResponse> listPpePeople(@RequestParam(required = false) String search, @RequestParam(required = false) UUID workId,
            @RequestParam(defaultValue = "false") boolean pendingSignature, @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        var query = page(page, size);
        return PageResponse.from(people.list(new PpePeopleRepository.Filter(search, workId, pendingSignature), query.getPageNumber(), query.getPageSize()),
                PpePersonSummaryResponse::from);
    }

    @GetMapping(value = "/people/{personType}/{personId}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Reads a person and the PPE still with them")
    @ApiResponse(responseCode = "200", useReturnTypeSchema = true)
    public PpePersonDetailResponse readPpePerson(@PathVariable PpePersonType personType, @PathVariable UUID personId) {
        return PpePersonDetailResponse.from(people.detail(personType, personId));
    }

    @GetMapping(value = "/people/{personType}/{personId}/handovers", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Lists the deliveries and returns of a person, newest first, cancelled included")
    @ApiResponse(responseCode = "200", useReturnTypeSchema = true)
    public PageResponse<PpeHandoverResponse> listPpeHandovers(@PathVariable PpePersonType personType, @PathVariable UUID personId,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        var query = page(page, size);
        return PageResponse.from(handovers.history(personType, personId, query.getPageNumber(), query.getPageSize()), PpeHandoverResponse::from);
    }

    @PostMapping(value = "/external-people", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Registers a day laborer or outsourced worker who receives PPE", description = "Optional. Requires PPE.DELIVER_PPE. No document is accepted.")
    @ApiResponse(responseCode = "201", useReturnTypeSchema = true)
    public PpePersonResponse createPpeExternalPerson(@Valid @RequestBody PpeExternalPersonCreateRequest request) {
        return PpePersonResponse.from(people.createExternal(request.toData()));
    }

    @PutMapping(value = "/external-people/{personId}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Updates, deactivates or reactivates an external person", description = "Requires PPE.DELIVER_PPE.")
    @ApiResponse(responseCode = "200", useReturnTypeSchema = true)
    public PpePersonResponse updatePpeExternalPerson(@PathVariable UUID personId, @Valid @RequestBody PpeExternalPersonUpdateRequest request) {
        return PpePersonResponse.from(people.updateExternal(personId, request.expectedVersion(), request.toData(), request.active()));
    }

    @PostMapping(value = "/handovers", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Records a delivery, a return or an exchange, atomically", description = "Requires PPE.DELIVER_PPE. Stock changes immediately. "
            + "The signature is a separate call; until then the act is pending. Idempotent by operationId.")
    @ApiResponses({@ApiResponse(responseCode = "201", useReturnTypeSchema = true), @ApiResponse(responseCode = "200", description = "Idempotent replay", useReturnTypeSchema = true)})
    public ResponseEntity<PpeHandoverResponse> createPpeHandover(@Valid @RequestBody PpeHandoverCreateRequest request) {
        var result = handovers.register(request.toCommand());
        return ResponseEntity.status(result.replay() ? 200 : 201).body(PpeHandoverResponse.from(result.view()));
    }

    @GetMapping(value = "/handovers/{handoverId}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Reads one act")
    @ApiResponse(responseCode = "200", useReturnTypeSchema = true)
    public PpeHandoverResponse readPpeHandover(@PathVariable UUID handoverId) {
        return PpeHandoverResponse.from(handovers.detail(handoverId));
    }

    @PostMapping(value = "/handovers/{handoverId}/cancel", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Cancels an act recorded by mistake", description = "Requires PPE.DELIVER_PPE. Stock goes back to what it was. "
            + "Refused when a delivered item was returned in another act or when returned material already left the stock again.")
    @ApiResponse(responseCode = "200", useReturnTypeSchema = true)
    public PpeHandoverResponse cancelPpeHandover(@PathVariable UUID handoverId, @Valid @RequestBody PpeHandoverCancelRequest request) {
        return PpeHandoverResponse.from(handovers.cancel(handoverId, request.reason()));
    }

    @PostMapping(value = "/handovers/{handoverId}/signature", consumes = MediaType.MULTIPART_FORM_DATA_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Stores the signature of an act", description = "Requires PPE.DELIVER_PPE. DRAWN accepts a non-blank PNG up to 512 KiB and is final. "
            + "PAPER accepts JPEG, PNG or PDF up to 8 MiB and can be replaced by another PAPER; the previous one is kept. Sending the same file again changes nothing.",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(mediaType = MediaType.MULTIPART_FORM_DATA_VALUE, schema = @Schema(implementation = PpeSignatureUploadRequest.class))))
    @ApiResponse(responseCode = "200", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "413", ref = "#/components/responses/ProblemDetail")
    public PpeHandoverResponse signPpeHandover(@PathVariable UUID handoverId, @Parameter(hidden = true) @Valid @ModelAttribute PpeSignatureUploadRequest request)
            throws IOException {
        try (var stream = request.file().getInputStream()) {
            return PpeHandoverResponse.from(signatures.sign(handoverId, request.method(), stream));
        }
    }

    @GetMapping("/handovers/{handoverId}/signature")
    @Operation(summary = "Reads the current signature", description = "Requires PPE.DELIVER_PPE. Never cache it.")
    @ApiResponse(responseCode = "200", content = {@Content(mediaType = "image/png", schema = @Schema(type = "string", format = "binary")),
            @Content(mediaType = "image/jpeg", schema = @Schema(type = "string", format = "binary")),
            @Content(mediaType = "application/pdf", schema = @Schema(type = "string", format = "binary"))})
    public ResponseEntity<byte[]> readPpeSignature(@PathVariable UUID handoverId) {
        return file(signatures.load(handoverId));
    }

    @GetMapping("/handovers/{handoverId}/receipt/pdf")
    @Operation(summary = "Downloads one act as a page to print and sign", description = "Requires PPE.DELIVER_PPE.")
    @ApiResponse(responseCode = "200", content = @Content(mediaType = "application/pdf", schema = @Schema(type = "string", format = "binary")))
    public ResponseEntity<byte[]> downloadPpeReceipt(@PathVariable UUID handoverId) {
        return file(sheets.receipt(handoverId));
    }

    @GetMapping(value = "/returns/awaiting-cleaning", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Lists returned material waiting for cleaning confirmation, oldest first")
    @ApiResponse(responseCode = "200", useReturnTypeSchema = true)
    public PageResponse<PpeWaitingReturnResponse> listPpeReturnsAwaitingCleaning(@RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        var query = page(page, size);
        return PageResponse.from(handovers.awaitingCleaning(query.getPageNumber(), query.getPageSize()), PpeWaitingReturnResponse::from);
    }

    @PostMapping("/returns/{returnId}/resolve")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Puts returned material back as used stock or discards it", description = "Requires PPE.DELIVER_PPE. Repeating the same decision changes nothing.")
    @ApiResponse(responseCode = "204", description = "Resolved")
    public void resolvePpeReturn(@PathVariable UUID returnId, @Valid @RequestBody PpeReturnResolveRequest request) {
        handovers.resolve(returnId, request.resolution());
    }

    @GetMapping("/people/{personType}/{personId}/sheet/pdf")
    @Operation(summary = "Downloads the PPE sheet of a person", description = "Requires PPE.EXPORT. CURRENT shows only what the person holds today. "
            + "COMPLETE adds exchanges, returns and losses, and accepts a period: send both dates or none. Cancelled acts are left out. "
            + "Never shows document, pay, health data or amounts.")
    @ApiResponse(responseCode = "200", content = @Content(mediaType = "application/pdf", schema = @Schema(type = "string", format = "binary")))
    public ResponseEntity<byte[]> downloadPpeSheet(@PathVariable PpePersonType personType, @PathVariable UUID personId,
            @RequestParam(defaultValue = "CURRENT") PpeSheetContent content, @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate through) {
        return file(sheets.person(personType, personId, content, from, through));
    }

    @GetMapping("/works/{workId}/sheets/pdf")
    @Operation(summary = "Downloads the PPE sheets of a work, one person per page", description = "Requires PPE.EXPORT. Same content rule as the sheet of a person. Without dates, people assigned today; "
            + "with dates, people assigned at any time in the period. People without PPE are left out. At most 300 people.")
    @ApiResponse(responseCode = "200", content = @Content(mediaType = "application/pdf", schema = @Schema(type = "string", format = "binary")))
    public ResponseEntity<byte[]> downloadPpeWorkSheets(@PathVariable UUID workId, @RequestParam(defaultValue = "CURRENT") PpeSheetContent content,
            @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate through) {
        return file(sheets.work(workId, content, from, through));
    }

    @PutMapping(value = "/items/{itemId}/photo", consumes = MediaType.MULTIPART_FORM_DATA_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Sets the photo of a PPE item", description = "Requires PPE.MANAGE_PPE_CATALOG. JPEG or PNG up to 8 MiB.",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(mediaType = MediaType.MULTIPART_FORM_DATA_VALUE, schema = @Schema(implementation = PpeItemPhotoUploadRequest.class))))
    @ApiResponse(responseCode = "200", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "413", ref = "#/components/responses/ProblemDetail")
    public PpeItemPhotoResponse savePpeItemPhoto(@PathVariable UUID itemId, @Parameter(hidden = true) @Valid @ModelAttribute PpeItemPhotoUploadRequest request)
            throws IOException {
        try (var stream = request.file().getInputStream()) {
            return new PpeItemPhotoResponse(photos.save(itemId, stream));
        }
    }

    @GetMapping("/items/{itemId}/photo")
    @Operation(summary = "Reads the photo of a PPE item")
    @ApiResponse(responseCode = "200", content = {@Content(mediaType = "image/png", schema = @Schema(type = "string", format = "binary")),
            @Content(mediaType = "image/jpeg", schema = @Schema(type = "string", format = "binary"))})
    public ResponseEntity<byte[]> readPpeItemPhoto(@PathVariable UUID itemId) {
        return file(photos.load(itemId));
    }

    @DeleteMapping("/items/{itemId}/photo")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Removes the photo of a PPE item", description = "Requires PPE.MANAGE_PPE_CATALOG.")
    @ApiResponse(responseCode = "204", description = "Removed")
    public void deletePpeItemPhoto(@PathVariable UUID itemId) {
        photos.delete(itemId);
    }

    private static ResponseEntity<byte[]> file(PpeFile file) {
        var disposition = file.filename() == null ? ContentDisposition.inline().build() : ContentDisposition.attachment().filename(file.filename()).build();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.parseMediaType(file.contentType()))
                .contentLength(file.bytes().length).header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .header("X-Content-Type-Options", "nosniff").body(file.bytes());
    }

    private static org.springframework.data.domain.Pageable page(Integer page, Integer size) {
        return new PageQuery(page, size, null).toPageable(Set.of());
    }
}
