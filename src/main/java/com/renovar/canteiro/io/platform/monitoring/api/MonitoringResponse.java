package com.renovar.canteiro.io.platform.monitoring.api;

import java.time.Instant;
import java.util.List;

public record MonitoringResponse(
        Instant observedAt, State api, State database, TrafficResponse traffic,
        BusinessResponse business, Long databaseBytes, State storage, State antivirus, State backup,
        List<Alert> alerts
) {
    public enum State { UP, DOWN, UNAVAILABLE }

    public enum Alert { DATABASE_DOWN, METRICS_UNAVAILABLE, RECENT_SERVER_ERROR, EMAIL_FAILURE }

    public record TrafficResponse(Instant since, long requests, long serverErrors,
                                  Long meanLatencyMs, Instant lastServerErrorAt) {}

    public record BusinessResponse(long companies, long activeCompanies, long pendingCharges,
                                   long overdueCharges, long pendingEmails, long failedEmails,
                                   long liveSessions, long quarantinedAsoFiles) {}
}
