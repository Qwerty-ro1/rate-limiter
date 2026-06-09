package com.portfolio.ratelimiter.actuator;

import com.portfolio.ratelimiter.config.RateLimiterProperties;
import com.portfolio.ratelimiter.config.RateLimiterProperties.RateLimitRule;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

@Component
@Endpoint(id = "ratelimits")
public class RateLimitsEndpoint {

    private final RateLimiterProperties properties;
    private final RedisTemplate<String, String> redisTemplate;

    public RateLimitsEndpoint(RateLimiterProperties properties,
                              RedisTemplate<String, String> redisTemplate) {
        this.properties = properties;
        this.redisTemplate = redisTemplate;
    }

    @ReadOperation
    public Map<String, Object> ratelimits() {
        Map<String, Object> result = new LinkedHashMap<>();
        long now = Instant.now().getEpochSecond();

        properties.getRules().forEach((ruleName, rule) -> {
            Map<String, Object> ruleInfo = new LinkedHashMap<>();
            ruleInfo.put("pathPattern", rule.getPathPattern());
            ruleInfo.put("algorithm", rule.getAlgorithm().name());
            ruleInfo.put("keyExtractorType", rule.getKeyExtractorType().name());
            ruleInfo.put("windowSeconds", rule.getWindowSeconds());

            // Label limit contextually — Token Bucket has two separate capacity concepts
            if (rule.getAlgorithm() == RateLimiterProperties.AlgorithmType.TOKEN_BUCKET) {
                ruleInfo.put("sustainedRateLimit", rule.getLimit());
                ruleInfo.put("burstCapacity", rule.getMaxTokens() > 0 ? rule.getMaxTokens() : rule.getLimit());
                ruleInfo.put("refillRatePerSec", rule.getRefillRatePerSecond());
            } else {
                ruleInfo.put("limit", rule.getLimit());
            }

            ruleInfo.put("currentWindowKeys", getCurrentWindowKeys(ruleName, rule, now));
            result.put(ruleName, ruleInfo);
        });

        return result;
    }

    private Map<String, Object> getCurrentWindowKeys(String ruleName, RateLimitRule rule, long now) {
        Map<String, Object> keyStats = new LinkedHashMap<>();

        if (rule.getAlgorithm() == RateLimiterProperties.AlgorithmType.FIXED_WINDOW) {
            long windowStart = now - (now % rule.getWindowSeconds());
            String pattern = ruleName + ":*:" + windowStart;
            var keys = redisTemplate.keys(pattern);
            if (keys == null || keys.isEmpty()) return keyStats;

            keys.forEach(key -> {
                String count = redisTemplate.opsForValue().get(key);
                String clientId = key.substring(ruleName.length() + 1, key.lastIndexOf(":"));
                int requests = count != null ? Integer.parseInt(count) : 0;
                keyStats.put(clientId, Map.of(
                        "requests", requests,
                        "remaining", Math.max(0, rule.getLimit() - requests)
                ));
            });

        } else if (rule.getAlgorithm() == RateLimiterProperties.AlgorithmType.SLIDING_WINDOW) {
            String pattern = ruleName + ":*";
            var keys = redisTemplate.keys(pattern);
            if (keys == null || keys.isEmpty()) return keyStats;

            // Filter out :seq helper keys used by the Lua script
            keys.stream()
                    .filter(key -> !key.endsWith(":seq"))
                    .forEach(key -> {
                        long windowStart = now - rule.getWindowSeconds();
                        Long requests = redisTemplate.opsForZSet().count(key, windowStart, now);
                        String clientId = key.substring(ruleName.length() + 1);
                        int count = requests != null ? requests.intValue() : 0;
                        keyStats.put(clientId, Map.of(
                                "requests", count,
                                "remaining", Math.max(0, rule.getLimit() - count)
                        ));
                    });

        } else if (rule.getAlgorithm() == RateLimiterProperties.AlgorithmType.TOKEN_BUCKET) {
            String pattern = ruleName + ":*";
            var keys = redisTemplate.keys(pattern);
            if (keys == null || keys.isEmpty()) return keyStats;

            int maxTokens = rule.getMaxTokens() > 0 ? rule.getMaxTokens() : rule.getLimit();

            keys.forEach(key -> {
                Map<Object, Object> bucket = redisTemplate.opsForHash().entries(key);
                String clientId = key.substring(ruleName.length() + 1);
                int tokens = bucket.get("tokens") != null
                        ? Integer.parseInt(bucket.get("tokens").toString()) : maxTokens;
                keyStats.put(clientId, Map.of(
                        "tokensRemaining", tokens,
                        "maxTokens", maxTokens
                ));
            });
        }

        return keyStats;
    }
}