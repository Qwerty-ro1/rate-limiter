package com.portfolio.ratelimiter.strategy.impl;

import com.portfolio.ratelimiter.config.RateLimiterProperties.AlgorithmType;
import com.portfolio.ratelimiter.config.RateLimiterProperties.RateLimitRule;
import com.portfolio.ratelimiter.strategy.RateLimitStrategy;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scripting.support.ResourceScriptSource;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.function.Supplier;

@Component
public class TokenBucketRedisStrategy implements RateLimitStrategy {

    private static final Logger log = LoggerFactory.getLogger(TokenBucketRedisStrategy.class);

    private final RedisTemplate<String, String> redisTemplate;
    private final DefaultRedisScript<Long> tokenBucketScript;
    private final CircuitBreaker circuitBreaker;

    public TokenBucketRedisStrategy(RedisTemplate<String, String> redisTemplate,
                                    CircuitBreakerRegistry circuitBreakerRegistry) {
        this.redisTemplate = redisTemplate;
        this.circuitBreaker = circuitBreakerRegistry.circuitBreaker("redis-rate-limiter");
        this.tokenBucketScript = new DefaultRedisScript<>();
        this.tokenBucketScript.setScriptSource(
                new ResourceScriptSource(new ClassPathResource("scripts/token_bucket.lua")));
        this.tokenBucketScript.setResultType(Long.class);
    }

    @Override
    public int incrementAndGetCurrentCount(String storageKey, RateLimitRule rule) {
        Supplier<Integer> redisCall = () -> {
            long now = Instant.now().getEpochSecond();
            int maxTokens = rule.getMaxTokens() > 0 ? rule.getMaxTokens() : rule.getLimit();

            Long result = redisTemplate.execute(
                    tokenBucketScript,
                    List.of(storageKey),
                    String.valueOf(maxTokens),
                    String.valueOf(rule.getRefillRatePerSecond()),
                    String.valueOf(now)
            );
            if (result == null) return 0;
            // Lua returns -1 = denied → use Integer.MAX_VALUE as unambiguous deny signal
            // Lua returns >= 0 = tokensRemaining → always safe, interceptor just reads it
            return result == -1L ? Integer.MAX_VALUE : result.intValue();
        };

        Supplier<Integer> decorated = CircuitBreaker.decorateSupplier(circuitBreaker, redisCall);

        try {
            return decorated.get();
        } catch (Exception e) {
            log.warn("Redis unavailable for token bucket on key '{}', failing open. Cause: {}", storageKey, e.getMessage());
            return 0;
        }
    }

    @Override
    public AlgorithmType getType() {
        return AlgorithmType.TOKEN_BUCKET;
    }
}