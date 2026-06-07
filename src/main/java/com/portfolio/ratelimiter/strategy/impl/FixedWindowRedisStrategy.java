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
public class FixedWindowRedisStrategy implements RateLimitStrategy {

    private static final Logger log = LoggerFactory.getLogger(FixedWindowRedisStrategy.class);

    private final RedisTemplate<String, String> redisTemplate;
    private final DefaultRedisScript<Long> fixedWindowScript;
    private final CircuitBreaker circuitBreaker;

    public FixedWindowRedisStrategy(RedisTemplate<String, String> redisTemplate,
                                    CircuitBreakerRegistry circuitBreakerRegistry) {
        this.redisTemplate = redisTemplate;
        this.circuitBreaker = circuitBreakerRegistry.circuitBreaker("redis-rate-limiter");
        this.fixedWindowScript = new DefaultRedisScript<>();
        this.fixedWindowScript.setScriptSource(
                new ResourceScriptSource(new ClassPathResource("scripts/fixed_window.lua")));
        this.fixedWindowScript.setResultType(Long.class);
    }

    @Override
    public int incrementAndGetCurrentCount(String storageKey, RateLimitRule rule) {
        Supplier<Integer> redisCall = () -> {
            long currentTimestamp = Instant.now().getEpochSecond();
            long windowStart = currentTimestamp - (currentTimestamp % rule.getWindowSeconds());
            String windowKey = storageKey + ":" + windowStart;

            Long count = redisTemplate.execute(
                    fixedWindowScript,
                    List.of(windowKey),
                    String.valueOf(rule.getWindowSeconds())
            );
            return count != null ? count.intValue() : 1;
        };

        Supplier<Integer> decorated = CircuitBreaker.decorateSupplier(circuitBreaker, redisCall);

        try {
            return decorated.get();
        } catch (Exception e) {
            log.warn("Redis unavailable for fixed window on key '{}', failing open. Cause: {}", storageKey, e.getMessage());
            return 0; // fail-open — allow request through
        }
    }

    @Override
    public AlgorithmType getType() {
        return AlgorithmType.FIXED_WINDOW;
    }
}