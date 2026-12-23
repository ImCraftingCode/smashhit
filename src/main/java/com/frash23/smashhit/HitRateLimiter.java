package com.frash23.smashhit;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Per-player token-bucket limiter. The bucket is safe if a connection is
 * replaced or if more than one network callback briefly refers to the same UUID.
 */
final class HitRateLimiter {
    private static final long NANOS_PER_SECOND = 1_000_000_000L;
    private static final int MAX_CONFIGURED_CPS = 1_000;

    private final int maximumCps;
    private final ConcurrentMap<UUID, Bucket> buckets = new ConcurrentHashMap<>();

    HitRateLimiter(int maximumCps) {
        this.maximumCps = Math.max(0, Math.min(MAX_CONFIGURED_CPS, maximumCps));
    }

    boolean tryAcquire(UUID playerId) {
        return tryAcquire(playerId, System.nanoTime());
    }

    boolean tryAcquire(UUID playerId, long nowNanos) {
        if (maximumCps == 0) {
            return true;
        }

        Bucket bucket = buckets.computeIfAbsent(
            playerId,
            ignored -> new Bucket(maximumCps, nowNanos)
        );
        return bucket.tryAcquire(nowNanos, maximumCps);
    }

    void remove(UUID playerId) {
        if (playerId != null) {
            buckets.remove(playerId);
        }
    }

    void clear() {
        buckets.clear();
    }

    private static final class Bucket {
        private double tokens;
        private long lastRefillNanos;

        private Bucket(int capacity, long nowNanos) {
            this.tokens = capacity;
            this.lastRefillNanos = nowNanos;
        }

        private synchronized boolean tryAcquire(long nowNanos, int capacity) {
            long elapsedNanos = nowNanos - lastRefillNanos;
            if (elapsedNanos > 0) {
                double refill = (double) elapsedNanos * capacity / NANOS_PER_SECOND;
                tokens = Math.min(capacity, tokens + refill);
                lastRefillNanos = nowNanos;
            }

            if (tokens < 1.0d) {
                return false;
            }

            tokens -= 1.0d;
            return true;
        }
    }
}
