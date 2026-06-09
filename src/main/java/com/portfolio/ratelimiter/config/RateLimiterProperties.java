package com.portfolio.ratelimiter.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.util.Map;

@Data
@Configuration
@ConfigurationProperties(prefix = "rate-limiting")
public class RateLimiterProperties {
    private boolean enabled = true;
    private Map<String, RateLimitRule> rules;

    @Data
    public static class RateLimitRule {
        private String pathPattern;
        private int limit;
        private long windowSeconds;
        private KeyExtractorType keyExtractorType;
        private AlgorithmType algorithm = AlgorithmType.FIXED_WINDOW;
        private double refillRatePerSecond = 1.0;
        private int maxTokens = 0;

    }

    public enum KeyExtractorType {
        IP, TOKEN
    }

    public enum AlgorithmType {
        FIXED_WINDOW, SLIDING_WINDOW, TOKEN_BUCKET
    }
}