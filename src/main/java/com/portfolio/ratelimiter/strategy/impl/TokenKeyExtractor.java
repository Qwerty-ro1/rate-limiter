package com.portfolio.ratelimiter.strategy.impl;

import com.portfolio.ratelimiter.config.RateLimiterProperties.KeyExtractorType;
import com.portfolio.ratelimiter.strategy.KeyExtractor;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;

@Component
public class TokenKeyExtractor implements KeyExtractor {
    private static final String CLIENT_TIER_HEADER = "X-App-Client-Tier";

    @Override
    public String extractKey(HttpServletRequest request) {
        String tierToken = request.getHeader(CLIENT_TIER_HEADER);
        if (tierToken == null || tierToken.isBlank()) {
            return null;
        }
        return tierToken;
    }

    @Override
    public KeyExtractorType getType() {
        return KeyExtractorType.TOKEN;
    }
}