package com.renovar.canteiro.io.notifications.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public record UserNotice(UUID id, NoticeKind kind, UUID sourceId, LocalDate dueOn, int milestoneDays,
                         Instant createdAt, Instant readAt) {
}
