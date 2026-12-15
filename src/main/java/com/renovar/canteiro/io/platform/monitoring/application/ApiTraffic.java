package com.renovar.canteiro.io.platform.monitoring.application;

import com.renovar.canteiro.io.platform.monitoring.api.MonitoringResponse.TrafficResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

@Component
public class ApiTraffic {
    private static final Logger LOG = LoggerFactory.getLogger(ApiTraffic.class);
    private final Clock clock;
    private final Instant since;
    private long requests;
    private long errors;
    private long nanos;
    private Instant lastError;

    public ApiTraffic(Clock clock) {
        this.clock = clock;
        since = clock.instant();
    }

    public synchronized void record(long elapsedNanos, boolean failed) {
        requests++;
        nanos += elapsedNanos;
        if (failed) {
            errors++;
            lastError = clock.instant();
            LOG.warn("event=platform_alert code=RECENT_SERVER_ERROR");
        }
    }

    synchronized TrafficResponse snapshot() {
        return new TrafficResponse(since, requests, errors,
                requests == 0 ? null : TimeUnit.NANOSECONDS.toMillis(nanos / requests), lastError);
    }
}
