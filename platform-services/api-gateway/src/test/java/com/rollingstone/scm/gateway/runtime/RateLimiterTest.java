package com.rollingstone.scm.gateway.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

class RateLimiterTest {

    private final AtomicLong now = new AtomicLong(0);
    private final RateLimiter limiter = new RateLimiter(now::get);

    @Test
    void allowsTheBurstThenRefillsAtTheConfiguredRate() {
        for (int i = 0; i < 3; i++) {
            assertThat(limiter.tryAcquire("k", 1, 3).allowed()).isTrue();
        }
        RateLimiter.Decision refused = limiter.tryAcquire("k", 1, 3);
        assertThat(refused.allowed()).isFalse();
        assertThat(refused.retryAfterSeconds()).isEqualTo(1);

        now.addAndGet(1_000_000_000L); // one second later: one new token
        assertThat(limiter.tryAcquire("k", 1, 3).allowed()).isTrue();
        assertThat(limiter.tryAcquire("k", 1, 3).allowed()).isFalse();
    }

    @Test
    void bucketsAreIndependentPerKey() {
        assertThat(limiter.tryAcquire("a", 1, 1).allowed()).isTrue();
        assertThat(limiter.tryAcquire("a", 1, 1).allowed()).isFalse();
        assertThat(limiter.tryAcquire("b", 1, 1).allowed()).isTrue();
    }

    @Test
    void idleBucketsAreEvicted() {
        limiter.tryAcquire("a", 1, 1);
        now.addAndGet(11L * 60 * 1_000_000_000L);
        limiter.evictIdle();
        assertThat(limiter.bucketCount()).isZero();
    }
}
