package com.frash23.smashhit;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HitRateLimiterTest {
    @Test
    void limitsBurstsAndRefillsAtConfiguredRate() {
        HitRateLimiter limiter = new HitRateLimiter(2);
        UUID playerId = UUID.randomUUID();
        long now = 1_000_000_000L;

        assertTrue(limiter.tryAcquire(playerId, now));
        assertTrue(limiter.tryAcquire(playerId, now));
        assertFalse(limiter.tryAcquire(playerId, now));

        assertTrue(limiter.tryAcquire(playerId, now + 500_000_000L));
        assertFalse(limiter.tryAcquire(playerId, now + 500_000_000L));
    }

    @Test
    void keepsPlayerBucketsIndependent() {
        HitRateLimiter limiter = new HitRateLimiter(1);
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        long now = 10L;

        assertTrue(limiter.tryAcquire(first, now));
        assertFalse(limiter.tryAcquire(first, now));
        assertTrue(limiter.tryAcquire(second, now));
    }

    @Test
    void zeroDisablesTheSmashHitLimiter() {
        HitRateLimiter limiter = new HitRateLimiter(0);
        UUID playerId = UUID.randomUUID();

        for (int index = 0; index < 100; index++) {
            assertTrue(limiter.tryAcquire(playerId, index));
        }
    }
}
