package com.portfolio.ratelimiter.strategy.impl;

import com.portfolio.ratelimiter.config.RateLimiterProperties.KeyExtractorType;
import com.portfolio.ratelimiter.strategy.KeyExtractor;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;

@Component
public class IpKeyExtractor implements KeyExtractor {
    // Assumes a trusted reverse proxy (nginx/ALB) is the only entry point and is
    // responsible for setting/sanitising X-Forwarded-For before requests reach this app.

    @Override
    public String extractKey(HttpServletRequest request) {
        String xForwardedFor = request.getHeader("X-Forwarded-For");
        if (xForwardedFor != null && !xForwardedFor.isEmpty()) {
            return xForwardedFor.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }

    @Override
    public KeyExtractorType getType() {
        return KeyExtractorType.IP;
    }
}