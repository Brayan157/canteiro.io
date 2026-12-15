package com.renovar.canteiro.io.platform.monitoring.api;

import com.renovar.canteiro.io.platform.monitoring.application.MonitoringService;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class MonitoringController {
    private final MonitoringService service;

    @GetMapping("/api/v1/platform/monitoring")
    @Operation(summary = "Indicadores agregados e alertas locais exclusivos do PLATFORM_OWNER")
    public ResponseEntity<MonitoringResponse> read() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.read());
    }
}
