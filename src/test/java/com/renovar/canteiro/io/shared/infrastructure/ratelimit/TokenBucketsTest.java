package com.renovar.canteiro.io.shared.infrastructure.ratelimit;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class TokenBucketsTest {
    private final AtomicLong now = new AtomicLong();
    private final TokenBuckets buckets = new TokenBuckets(6, Duration.ofMinutes(1), now::get);

    @Test
    void acceptsTheBurstThenRefillsGradually() {
        for (int i = 0; i < 6; i++) assertEquals(0, buckets.tryConsume("a"));
        assertEquals(10, buckets.tryConsume("a"));
        advance(4);
        assertEquals(6, buckets.tryConsume("a"));
        advance(6);
        assertEquals(0, buckets.tryConsume("a"));
        assertEquals(10, buckets.tryConsume("a"));
    }

    @Test
    void eachKeyHasItsOwnLimitAndIdleKeysLeaveMemory() {
        for (int i = 0; i < 7; i++) buckets.tryConsume("a");
        assertEquals(0, buckets.tryConsume("b"));
        assertEquals(2, buckets.size());
        advance(60);
        assertEquals(0, buckets.tryConsume("c"));
        assertEquals(1, buckets.size());
    }

    @Test
    void ipv6OriginsShareTheirNetworkPrefix() {
        assertEquals(OriginRateLimitFilter.originKey("2001:db8:1:2::1"), OriginRateLimitFilter.originKey("2001:db8:1:2:ffff::9"));
        assertNotEquals(OriginRateLimitFilter.originKey("2001:db8:1:2::1"), OriginRateLimitFilter.originKey("2001:db8:1:3::1"));
        assertEquals("203.0.113.7", OriginRateLimitFilter.originKey("203.0.113.7"));
    }

    private void advance(long seconds) {
        now.addAndGet(Duration.ofSeconds(seconds).toNanos());
    }
}
