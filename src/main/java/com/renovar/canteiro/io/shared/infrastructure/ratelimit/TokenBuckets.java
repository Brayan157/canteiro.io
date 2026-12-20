package com.renovar.canteiro.io.shared.infrastructure.ratelimit;

import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * Um balde de fichas por chave, em memória: aceita rajadas até a capacidade e repõe aos poucos.
 * A contagem é desta instância; com mais de um servidor da API, precisa ir para um armazenamento comum.
 */
final class TokenBuckets {
    static final int MAX_KEYS = 100_000;

    private final double capacity;
    private final long windowNanos;
    private final LongSupplier nanoTime;
    private final ConcurrentHashMap<String, Bucket> buckets = new ConcurrentHashMap<>();
    private final AtomicLong lastPurge;

    TokenBuckets(int capacity, Duration window, LongSupplier nanoTime) {
        this.capacity = capacity;
        this.windowNanos = window.toNanos();
        this.nanoTime = nanoTime;
        this.lastPurge = new AtomicLong(nanoTime.getAsLong());
    }

    /** Devolve zero quando a requisição pode seguir, ou quantos segundos faltam para a próxima ficha. */
    long tryConsume(String key) {
        long now = nanoTime.getAsLong();
        purge(now);
        long[] wait = {0};
        buckets.compute(key, (ignored, current) -> {
            double tokens = current == null ? capacity : refilled(current, now);
            if (tokens >= 1) return new Bucket(tokens - 1, now);
            double missingNanos = (1 - tokens) * windowNanos / capacity;
            wait[0] = Math.max(1, (long) Math.ceil(missingNanos / 1_000_000_000d));
            return new Bucket(tokens, now);
        });
        return wait[0];
    }

    int size() {
        return buckets.size();
    }

    private double refilled(Bucket bucket, long now) {
        return Math.min(capacity, bucket.tokens() + (double) (now - bucket.updatedAt()) * capacity / windowNanos);
    }

    /** Um balde parado por uma janela inteira já está cheio de novo: pode sair da memória sem mudar o limite. */
    private void purge(long now) {
        long last = lastPurge.get();
        boolean due = now - last >= windowNanos;
        boolean crowded = buckets.size() > MAX_KEYS && now - last >= 1_000_000_000L;
        if ((!due && !crowded) || !lastPurge.compareAndSet(last, now)) return;
        buckets.values().removeIf(bucket -> now - bucket.updatedAt() >= windowNanos);
        // Proteção de memória: um ataque com origens demais zera a contagem em vez de derrubar a API.
        if (buckets.size() > MAX_KEYS) buckets.clear();
    }

    private record Bucket(double tokens, long updatedAt) {
    }
}
