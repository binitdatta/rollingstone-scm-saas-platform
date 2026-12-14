package com.rollingstone.scm.gateway.runtime;

import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * In-memory token buckets (POC decision: no Redis). Each gateway instance counts on its own and counters reset on
 * restart, so with N instances a client can get up to N times the configured rate. Production would keep the buckets
 * in a shared store (Redis) or size each instance's share as rate / N.
 */
@Component
public class RateLimiter {

    /** allowed = the request may proceed; retryAfterSeconds = when a token will next be available. */
    public record Decision(boolean allowed, long retryAfterSeconds, int remaining) {
    }

    private static final long IDLE_EVICTION_NANOS = 10L * 60 * 1_000_000_000L;

    private final ConcurrentHashMap<String, Bucket> buckets = new ConcurrentHashMap<>();
    private final LongSupplier nanoTime;

    public RateLimiter() {
        this(System::nanoTime);
    }

    RateLimiter(LongSupplier nanoTime) {
        this.nanoTime = nanoTime;
    }

    /**
     * @param key a bucket identity; include the policy and its limits so that a re-published policy starts afresh
     */
    public Decision tryAcquire(String key, int requestsPerSecond, int burstCapacity) {
        long now = nanoTime.getAsLong();
        Bucket bucket = buckets.computeIfAbsent(key, k -> new Bucket(burstCapacity, now));
        return bucket.take(requestsPerSecond, burstCapacity, now);
    }

    public int bucketCount() {
        return buckets.size();
    }

    @Scheduled(fixedDelayString = "PT1M")
    public void evictIdle() {
        long now = nanoTime.getAsLong();
        buckets.values().removeIf(b -> b.idleSince(now) > IDLE_EVICTION_NANOS);
    }

    private static final class Bucket {
        private double tokens;
        private long lastRefill;
        private long lastUsed;

        Bucket(int capacity, long now) {
            this.tokens = capacity;
            this.lastRefill = now;
            this.lastUsed = now;
        }

        synchronized Decision take(int rate, int capacity, long now) {
            double elapsedSeconds = (now - lastRefill) / 1_000_000_000.0;
            tokens = Math.min(capacity, tokens + elapsedSeconds * rate);
            lastRefill = now;
            lastUsed = now;
            if (tokens >= 1.0) {
                tokens -= 1.0;
                return new Decision(true, 0, (int) Math.floor(tokens));
            }
            long wait = (long) Math.ceil((1.0 - tokens) / rate);
            return new Decision(false, Math.max(1, wait), 0);
        }

        synchronized long idleSince(long now) {
            return now - lastUsed;
        }
    }
}
