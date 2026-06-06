package com.portfolio.ratelimiter.strategy;

import com.portfolio.ratelimiter.config.RateLimiterProperties.*;

public interface RateLimitStrategy {
    /**
     * Atomically checks and increments the request count for the given key.
     * @return number of requests made in the current window (post-increment)
     */
    int incrementAndGetCurrentCount(String storageKey, RateLimitRule rule);
    AlgorithmType getType();
}