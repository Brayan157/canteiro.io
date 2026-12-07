package com.renovar.canteiro.io.platform.subscription.api.response;

import com.renovar.canteiro.io.platform.subscription.domain.PlatformChargeNoticeStatus;
import com.renovar.canteiro.io.platform.subscription.domain.PlatformChargeNoticeType;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public record PlatformChargeNoticeResponse(
        UUID id,
        PlatformChargeNoticeType noticeType,
        LocalDate occurredOn,
        PlatformChargeNoticeStatus status,
        int deliveryAttempts,
        @Schema(nullable = true) Instant lastAttemptAt,
        @Schema(nullable = true) Instant deliveredAt
) {
}
