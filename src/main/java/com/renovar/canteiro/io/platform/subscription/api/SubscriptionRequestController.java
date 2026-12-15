package com.renovar.canteiro.io.platform.subscription.api;

import com.renovar.canteiro.io.platform.subscription.application.SubscriptionRequestService;
import com.renovar.canteiro.io.platform.subscription.application.SubscriptionRequestService.CreateRequest;
import com.renovar.canteiro.io.platform.subscription.application.SubscriptionRequestService.HistoryResponse;
import com.renovar.canteiro.io.platform.subscription.application.SubscriptionRequestService.SubscriptionRequestResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/company/subscription/requests")
@RequiredArgsConstructor
@Tag(name = "Subscription self-service")
public class SubscriptionRequestController {
    private final SubscriptionRequestService service;

    @GetMapping
    @Operation(summary = "Read owner eligibility, current cycle, upgrade quotes and subscription history")
    public ResponseEntity<HistoryResponse> history() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.history());
    }

    @PostMapping
    @Operation(summary = "Apply a confirmed upgrade now or schedule cancellation at the exclusive end of access")
    public SubscriptionRequestResponse create(@Valid @RequestBody CreateRequest body) {
        return service.create(body);
    }
}
