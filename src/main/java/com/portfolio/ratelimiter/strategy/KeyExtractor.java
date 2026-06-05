package com.portfolio.ratelimiter.strategy;

import jakarta.servlet.http.HttpServletRequest;
import com.portfolio.ratelimiter.config.RateLimiterProperties.KeyExtractorType;

public interface KeyExtractor {
    String extractKey(HttpServletRequest request);
    KeyExtractorType getType();
}