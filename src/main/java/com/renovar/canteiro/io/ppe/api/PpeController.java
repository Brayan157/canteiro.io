package com.renovar.canteiro.io.ppe.api;

import com.renovar.canteiro.io.ppe.api.PpeRequests.PpeInitialCountRequest;
import com.renovar.canteiro.io.ppe.api.PpeRequests.PpeItemCreateRequest;
import com.renovar.canteiro.io.ppe.api.PpeRequests.PpeItemUpdateRequest;
import com.renovar.canteiro.io.ppe.api.PpeRequests.PpeMinimumStockRequest;
import com.renovar.canteiro.io.ppe.api.PpeRequests.PpePurchaseCancelRequest;
import com.renovar.canteiro.io.ppe.api.PpeRequests.PpePurchaseCreateRequest;
import com.renovar.canteiro.io.ppe.api.PpeRequests.PpePurchasePaymentRequest;
import com.renovar.canteiro.io.ppe.api.PpeRequests.PpeStockCountRequest;
import com.renovar.canteiro.io.ppe.api.PpeRequests.WarehouseCreateRequest;
import com.renovar.canteiro.io.ppe.api.PpeRequests.WarehouseUpdateRequest;
import com.renovar.canteiro.io.ppe.api.PpeResponses.PpeItemResponse;
import com.renovar.canteiro.io.ppe.api.PpeResponses.PpeLowStockResponse;
import com.renovar.canteiro.io.ppe.api.PpeResponses.PpeMovementResponse;
import com.renovar.canteiro.io.ppe.api.PpeResponses.PpeOptionResponse;
import com.renovar.canteiro.io.ppe.api.PpeResponses.PpePurchaseResponse;
import com.renovar.canteiro.io.ppe.api.PpeResponses.PpePurchaseSummaryResponse;
import com.renovar.canteiro.io.ppe.api.PpeResponses.PpeStockResponse;
import com.renovar.canteiro.io.ppe.api.PpeResponses.WarehouseResponse;
import com.renovar.canteiro.io.ppe.application.PpeCatalogService;
import com.renovar.canteiro.io.ppe.application.PpePurchaseService;
import com.renovar.canteiro.io.ppe.application.PpeStockService;
import com.renovar.canteiro.io.ppe.domain.PpePurchaseRepository;
import com.renovar.canteiro.io.ppe.domain.PpeStockRepository;
import com.renovar.canteiro.io.shared.api.pagination.PageQuery;
import com.renovar.canteiro.io.shared.api.pagination.PageResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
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

import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@RestController
@RequiredArgsConstructor
@RequestMapping(value = "/api/v1/company/ppe", produces = "application/json")
@Tag(name = "PPE", description = "PPE warehouses, catalog, purchases and stock. Every operation requires PPE.READ. Without PPE.ACCESS_ALL_WAREHOUSES, "
        + "only warehouses inside works granted to the user are reachable. Stock changes are direct: there is no approval step.")
@ApiResponses({@ApiResponse(responseCode = "400", ref = "#/components/responses/ProblemDetail"),
        @ApiResponse(responseCode = "401", ref = "#/components/responses/ProblemDetail"),
        @ApiResponse(responseCode = "403", ref = "#/components/responses/ProblemDetail"),
        @ApiResponse(responseCode = "404", ref = "#/components/responses/ProblemDetail"),
        @ApiResponse(responseCode = "409", ref = "#/components/responses/ProblemDetail")})
public class PpeController {
    private final PpeCatalogService catalog;
    private final PpeStockService stock;
    private final PpePurchaseService purchases;

    @GetMapping("/works")
    @Operation(summary = "Lists works the user can choose, names only")
    @ApiResponse(responseCode = "200", useReturnTypeSchema = true)
    public List<PpeOptionResponse> listPpeWorks() {
        return catalog.works().stream().map(PpeOptionResponse::from).toList();
    }

    @GetMapping("/suppliers")
    @Operation(summary = "Finds active suppliers by name, names only", description = "Requires PPE.MANAGE_PPE_PURCHASES. Returns at most 50.")
    @ApiResponse(responseCode = "200", useReturnTypeSchema = true)
    public List<PpeOptionResponse> listPpeSuppliers(@RequestParam(required = false) String search) {
        return catalog.suppliers(search).stream().map(PpeOptionResponse::from).toList();
    }

    @GetMapping("/warehouses")
    @Operation(summary = "Lists reachable warehouses, active first")
    @ApiResponse(responseCode = "200", useReturnTypeSchema = true)
    public List<WarehouseResponse> listWarehouses() {
        return catalog.warehouses().stream().map(WarehouseResponse::from).toList();
    }

    @PostMapping("/warehouses")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Creates a warehouse", description = "Requires PPE.MANAGE_PPE_CATALOG.")
    @ApiResponse(responseCode = "201", useReturnTypeSchema = true)
    public WarehouseResponse createWarehouse(@Valid @RequestBody WarehouseCreateRequest request) {
        return WarehouseResponse.from(catalog.createWarehouse(request.name(), request.workId()));
    }

    @PutMapping("/warehouses/{warehouseId}")
    @Operation(summary = "Updates, deactivates or reactivates a warehouse",
            description = "Requires PPE.MANAGE_PPE_CATALOG. The work cannot change after the first movement; a warehouse with stock cannot be deactivated.")
    @ApiResponse(responseCode = "200", useReturnTypeSchema = true)
    public WarehouseResponse updateWarehouse(@PathVariable UUID warehouseId, @Valid @RequestBody WarehouseUpdateRequest request) {
        return WarehouseResponse.from(catalog.updateWarehouse(warehouseId, request.expectedVersion(), request.name(), request.workId(), request.active()));
    }

    @PostMapping("/warehouses/{warehouseId}/initial-counts")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Records stock that already existed, without value", description = "Requires PPE.ADJUST_PPE_STOCK. Idempotent by operationId.")
    @ApiResponse(responseCode = "204", description = "Recorded or already recorded")
    public void recordPpeInitialCount(@PathVariable UUID warehouseId, @Valid @RequestBody PpeInitialCountRequest request) {
        stock.initialCount(warehouseId, request.operationId(), request.toLines());
    }

    @PostMapping("/warehouses/{warehouseId}/counts")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Compares the balance with the shelf and records the difference",
            description = "Requires PPE.ADJUST_PPE_STOCK and a reason for any difference. All lines or none. Idempotent by operationId.")
    @ApiResponse(responseCode = "204", description = "Recorded or already recorded")
    public void recordPpeStockCount(@PathVariable UUID warehouseId, @Valid @RequestBody PpeStockCountRequest request) {
        stock.count(warehouseId, request.operationId(), request.reason(), request.toLines());
    }

    @GetMapping("/items")
    @Operation(summary = "Lists the PPE catalog")
    @ApiResponse(responseCode = "200", useReturnTypeSchema = true)
    public PageResponse<PpeItemResponse> listPpeItems(@RequestParam(required = false) String search, @RequestParam(required = false) Boolean active,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        var query = page(page, size);
        return PageResponse.from(catalog.items(search, active, query.getPageNumber(), query.getPageSize()), PpeItemResponse::from);
    }

    @PostMapping("/items")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Creates a PPE item and its sizes", description = "Requires PPE.MANAGE_PPE_CATALOG.")
    @ApiResponse(responseCode = "201", useReturnTypeSchema = true)
    public PpeItemResponse createPpeItem(@Valid @RequestBody PpeItemCreateRequest request) {
        return PpeItemResponse.from(catalog.createItem(request.toData()));
    }

    @PutMapping("/items/{itemId}")
    @Operation(summary = "Updates a PPE item", description = "Requires PPE.MANAGE_PPE_CATALOG. Omitted sizes are deactivated unless they have stock. "
            + "Delivery unit and CA usage cannot change after the first lot.")
    @ApiResponse(responseCode = "200", useReturnTypeSchema = true)
    public PpeItemResponse updatePpeItem(@PathVariable UUID itemId, @Valid @RequestBody PpeItemUpdateRequest request) {
        return PpeItemResponse.from(catalog.updateItem(itemId, request.expectedVersion(), request.toData(), request.active()));
    }

    @PutMapping("/items/{itemId}/minimum-stock")
    @Operation(summary = "Sets or removes the minimum stock of an item in a warehouse", description = "Requires PPE.MANAGE_PPE_CATALOG.")
    @ApiResponse(responseCode = "200", useReturnTypeSchema = true)
    public PpeItemResponse setPpeMinimumStock(@PathVariable UUID itemId, @Valid @RequestBody PpeMinimumStockRequest request) {
        return PpeItemResponse.from(catalog.setMinimum(itemId, request.warehouseId(), request.minimumQuantity()));
    }

    @GetMapping("/stock")
    @Operation(summary = "Lists balances by lot", description = "Search matches the item name, CA number or lot code. Empty balances are hidden by default.")
    @ApiResponse(responseCode = "200", useReturnTypeSchema = true)
    public PageResponse<PpeStockResponse> listPpeStock(@RequestParam(required = false) UUID warehouseId, @RequestParam(required = false) UUID itemId,
            @RequestParam(required = false) String search, @RequestParam(defaultValue = "false") boolean includeEmpty,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        var query = page(page, size);
        var result = stock.stock(new PpeStockRepository.StockFilter(warehouseId, itemId, search, includeEmpty), query.getPageNumber(), query.getPageSize());
        return PageResponse.from(result.rows(), row -> PpeStockResponse.from(row, result.costsVisible(), result.today()));
    }

    @GetMapping("/stock/below-minimum")
    @Operation(summary = "Lists items below the minimum stock of a warehouse")
    @ApiResponse(responseCode = "200", useReturnTypeSchema = true)
    public List<PpeLowStockResponse> listPpeBelowMinimum() {
        return stock.belowMinimum().stream().map(PpeLowStockResponse::from).toList();
    }

    @GetMapping("/stock/movements")
    @Operation(summary = "Lists the immutable stock history, newest first")
    @ApiResponse(responseCode = "200", useReturnTypeSchema = true)
    public PageResponse<PpeMovementResponse> listPpeMovements(@RequestParam(required = false) UUID warehouseId, @RequestParam(required = false) UUID lotId,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        var query = page(page, size);
        return PageResponse.from(stock.movements(warehouseId, lotId, query.getPageNumber(), query.getPageSize()), PpeMovementResponse::from);
    }

    @GetMapping("/purchases")
    @Operation(summary = "Lists purchases, newest first", description = "awaitingPayment=true returns active purchases whose payable is missing or was rejected.")
    @ApiResponse(responseCode = "200", useReturnTypeSchema = true)
    public PageResponse<PpePurchaseSummaryResponse> listPpePurchases(@RequestParam(required = false) UUID warehouseId,
            @RequestParam(required = false) LocalDate boughtFrom, @RequestParam(required = false) LocalDate boughtTo,
            @RequestParam(required = false) Boolean awaitingPayment, @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        var query = page(page, size);
        var result = purchases.list(new PpePurchaseRepository.Filter(warehouseId, boughtFrom, boughtTo, awaitingPayment), query.getPageNumber(), query.getPageSize());
        return PageResponse.from(result.rows(), purchase -> PpePurchaseSummaryResponse.from(purchase, result.costsVisible()));
    }

    @GetMapping("/purchases/{purchaseId}")
    @Operation(summary = "Reads a purchase and its lots")
    @ApiResponse(responseCode = "200", useReturnTypeSchema = true)
    public PpePurchaseResponse readPpePurchase(@PathVariable UUID purchaseId) {
        return PpePurchaseResponse.from(purchases.detail(purchaseId));
    }

    @PostMapping("/purchases")
    @Operation(summary = "Records a purchase, its lots and optionally its payable, atomically",
            description = "Requires PPE.MANAGE_PPE_PURCHASES. The payment follows PAYABLES authority: a payable that needs approval leaves paymentStatus AWAITING_APPROVAL "
                    + "while the stock enters immediately; without PAYABLES.READ the paid title stays open for finance. Idempotent by operationId.")
    @ApiResponses({@ApiResponse(responseCode = "201", useReturnTypeSchema = true), @ApiResponse(responseCode = "200", description = "Idempotent replay", useReturnTypeSchema = true)})
    public ResponseEntity<PpePurchaseResponse> createPpePurchase(@Valid @RequestBody PpePurchaseCreateRequest request) {
        var result = purchases.register(request.toCommand());
        return ResponseEntity.status(result.replay() ? 200 : 201).body(PpePurchaseResponse.from(result));
    }

    @PostMapping("/purchases/{purchaseId}/payment")
    @Operation(summary = "Completes the payment of a purchase awaiting finance", description = "Requires PPE.VIEW_PPE_COSTS and PAYABLES creation authority.")
    @ApiResponse(responseCode = "200", useReturnTypeSchema = true)
    public PpePurchaseResponse completePpePurchasePayment(@PathVariable UUID purchaseId, @Valid @RequestBody PpePurchasePaymentRequest request) {
        return PpePurchaseResponse.from(purchases.completePayment(purchaseId, request.toChoice()));
    }

    @PostMapping("/purchases/{purchaseId}/cancel")
    @Operation(summary = "Cancels an unused and unpaid purchase", description = "Requires PPE.MANAGE_PPE_PURCHASES. A payable created by the purchase is cancelled too, "
            + "which requires direct PAYABLES cancel authority; a previously existing payable is only unlinked.")
    @ApiResponse(responseCode = "200", useReturnTypeSchema = true)
    public PpePurchaseResponse cancelPpePurchase(@PathVariable UUID purchaseId, @Valid @RequestBody PpePurchaseCancelRequest request) {
        return PpePurchaseResponse.from(purchases.cancel(purchaseId, request.reason()));
    }

    private static org.springframework.data.domain.Pageable page(Integer page, Integer size) {
        return new PageQuery(page, size, null).toPageable(Set.of());
    }
}
