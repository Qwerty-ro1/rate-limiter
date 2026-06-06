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
public class SlidingWindowRedisStrategy implements RateLimitStrategy {

    private static final Logger log = LoggerFactory.getLogger(SlidingWindowRedisStrategy.class);

    private final RedisTemplate<String, String> redisTemplate;
    private final DefaultRedisScript<Long> slidingWindowScript;
    private final CircuitBreaker circuitBreaker;

    public SlidingWindowRedisStrategy(RedisTemplate<String, String> redisTemplate,
                                      CircuitBreakerRegistry circuitBreakerRegistry) {
        this.redisTemplate = redisTemplate;
        this.circuitBreaker = circuitBreakerRegistry.circuitBreaker("redis-rate-limiter");
        this.slidingWindowScript = new DefaultRedisScript<>();
        this.slidingWindowScript.setScriptSource(
                new ResourceScriptSource(new ClassPathResource("scripts/sliding_window.lua")));
        this.slidingWindowScript.setResultType(Long.class);
    }

    @Override
    public int incrementAndGetCurrentCount(String storageKey, RateLimitRule rule) {
        Supplier<Integer> redisCall = () -> {
            long now = Instant.now().getEpochSecond();
            long ttl = rule.getWindowSeconds() * 2;

            Long count = redisTemplate.execute(
                    slidingWindowScript,
                    List.of(storageKey),
                    String.valueOf(now),
                    String.valueOf(rule.getWindowSeconds()),
                    String.valueOf(ttl)
            );
            return count != null ? count.intValue() : 1;
        };

        Supplier<Integer> decorated = CircuitBreaker.decorateSupplier(circuitBreaker, redisCall);

        try {
            return decorated.get();
        } catch (Exception e) {
            log.warn("Redis unavailable for sliding window on key '{}', failing open. Cause: {}", storageKey, e.getMessage());
            return 0; // fail-open — allow request through
        }
    }

    @Override
    public AlgorithmType getType() {
        return AlgorithmType.SLIDING_WINDOW;
    }
}