package com.renovar.canteiro.io.platform.subscription.api;

import com.renovar.canteiro.io.platform.subscription.application.GatewayEventReviewService;
import com.renovar.canteiro.io.platform.subscription.application.GatewayEventReviewService.GatewayEventReview;
import com.renovar.canteiro.io.shared.api.pagination.PageQuery;
import com.renovar.canteiro.io.shared.api.pagination.PageResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Set;
import java.util.UUID;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/platform/subscriptions/gateway-events")
public class GatewayEventReviewController {
    private final GatewayEventReviewService service;

    @GetMapping
    public ResponseEntity<PageResponse<GatewayEventReview>> failures(@RequestParam(required = false) Integer page,
                                                                     @RequestParam(required = false) Integer size) {
        var events = service.failures(new PageQuery(page, size, null).toPageable(Set.of()));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(PageResponse.from(events, item -> item));
    }

    @PostMapping("/{id}/reprocess")
    public ResponseEntity<GatewayEventReview> reprocess(@PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.retry(id));
    }
}
