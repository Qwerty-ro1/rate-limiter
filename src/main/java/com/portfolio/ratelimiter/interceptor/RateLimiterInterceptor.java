package com.portfolio.ratelimiter.interceptor;

import com.portfolio.ratelimiter.config.RateLimiterProperties;
import com.portfolio.ratelimiter.config.RateLimiterProperties.AlgorithmType;
import com.portfolio.ratelimiter.config.RateLimiterProperties.RateLimitRule;
import com.portfolio.ratelimiter.strategy.KeyExtractor;
import com.portfolio.ratelimiter.strategy.RateLimitStrategy;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.servlet.HandlerInterceptor;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class RateLimiterInterceptor implements HandlerInterceptor {

    private static final Logger log = LoggerFactory.getLogger(RateLimiterInterceptor.class);

    private final RateLimiterProperties properties;
    private final Map<RateLimiterProperties.KeyExtractorType, KeyExtractor> extractors = new ConcurrentHashMap<>();
    private final Map<RateLimiterProperties.AlgorithmType, RateLimitStrategy> strategies = new ConcurrentHashMap<>();
    private final AntPathMatcher pathMatcher = new AntPathMatcher();
    private final MeterRegistry meterRegistry;

    // Pre-registered at startup — counters exist at zero before any request arrives
    private final ConcurrentHashMap<String, Counter> hitCounters = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Counter> blockedCounters = new ConcurrentHashMap<>();

    public RateLimiterInterceptor(RateLimiterProperties properties,
                                  List<KeyExtractor> keyExtractors,
                                  List<RateLimitStrategy> rateLimitStrategies,
                                  MeterRegistry meterRegistry) {
        this.properties = properties;
        this.meterRegistry = meterRegistry;
        keyExtractors.forEach(e -> this.extractors.put(e.getType(), e));
        rateLimitStrategies.forEach(s -> this.strategies.put(s.getType(), s));
    }

    // Registers all counters at startup so /actuator/metrics shows them even at zero
    @PostConstruct
    public void initMetrics() {
        if (properties.getRules() == null) return;
        properties.getRules().forEach((ruleName, rule) -> {
            hitCounters.put(ruleName,
                    Counter.builder("rate_limit.hits")
                            .tag("rule", ruleName)
                            .tag("key_type", rule.getKeyExtractorType().name())
                            .tag("algorithm", rule.getAlgorithm().name())
                            .description("Total requests processed by rate limiter")
                            .register(meterRegistry));
            blockedCounters.put(ruleName,
                    Counter.builder("rate_limit.blocked")
                            .tag("rule", ruleName)
                            .tag("key_type", rule.getKeyExtractorType().name())
                            .tag("algorithm", rule.getAlgorithm().name())
                            .description("Total requests blocked by rate limiter")
                            .register(meterRegistry));
        });
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        if (!properties.isEnabled()) {
            return true;
        }

        String requestUri = request.getRequestURI();

        // 1. Match incoming URI against configured rules
        Map.Entry<String, RateLimitRule> matchedRuleEntry = properties.getRules().entrySet().stream()
                .filter(entry -> pathMatcher.match(entry.getValue().getPathPattern(), requestUri))
                .findFirst()
                .orElse(null);

        if (matchedRuleEntry == null) {
            return true;
        }

        String ruleName = matchedRuleEntry.getKey();
        RateLimitRule rule = matchedRuleEntry.getValue();

        // 2. Extract client identity
        KeyExtractor extractor = extractors.get(rule.getKeyExtractorType());
        if (extractor == null) {
            throw new IllegalStateException("No KeyExtractor found for type: " + rule.getKeyExtractorType());
        }

        String clientKey = extractor.extractKey(request);

        if (clientKey == null) {
            response.setStatus(401);
            response.setContentType("text/plain;charset=UTF-8");
            response.getWriter().write("Missing required client identification header for rule: " + ruleName);
            return false;
        }

        // 3. Resolve strategy
        RateLimitStrategy strategy = strategies.get(rule.getAlgorithm());
        if (strategy == null) {
            throw new IllegalStateException("No RateLimitStrategy found for algorithm: " + rule.getAlgorithm());
        }

        String storageKey = ruleName + ":" + clientKey;

        try {
            // Structured context — attached to every log line within this request scope
            MDC.put("rule", ruleName);
            MDC.put("clientKey", clientKey);
            MDC.put("algorithm", rule.getAlgorithm().name());
            MDC.put("keyType", rule.getKeyExtractorType().name());

            // 4. Delegate to strategy — single atomic call into Redis
            int requestsMade = strategy.incrementAndGetCurrentCount(storageKey, rule);

            long currentTimestamp = Instant.now().getEpochSecond();
            long windowStart = currentTimestamp - (currentTimestamp % rule.getWindowSeconds());
            long secondsRemaining = (windowStart + rule.getWindowSeconds()) - currentTimestamp;

            // 5. Increment hit counter — pre-registered so always non-null
            hitCounters.get(ruleName).increment();

            // Resolve effective limit and remaining for headers — Token Bucket uses
            // maxTokens as the capacity ceiling, other algorithms use limit directly
            boolean isTokenBucket = rule.getAlgorithm() == AlgorithmType.TOKEN_BUCKET;
            int effectiveLimit = isTokenBucket
                    ? (rule.getMaxTokens() > 0 ? rule.getMaxTokens() : rule.getLimit())
                    : rule.getLimit();

            // 6. Enforce limit
            if (requestsMade > effectiveLimit) {
                blockedCounters.get(ruleName).increment();

                MDC.put("result", "BLOCKED");
                MDC.put("requestsMade", String.valueOf(requestsMade));
                log.warn("Rate limit exceeded");

                response.setStatus(429);
                response.setHeader("X-RateLimit-Limit", String.valueOf(effectiveLimit));
                response.setHeader("X-RateLimit-Remaining", "0");

                // Token Bucket: Retry-After = time until 1 token refills
                // Window-based: Retry-After = time until window resets
                if (isTokenBucket) {
                    long secondsUntilRefill = Math.round(1.0 / rule.getRefillRatePerSecond());
                    response.setHeader("Retry-After", String.valueOf(secondsUntilRefill));
                    response.setHeader("X-RateLimit-Refill-Rate",
                            rule.getRefillRatePerSecond() + " tokens/sec");
                } else {
                    response.setHeader("Retry-After", String.valueOf(Math.max(0, secondsRemaining)));
                }

                response.setContentType("text/plain;charset=UTF-8");
                response.getWriter().write("Too Many Requests. Rate limit exceeded for rule: " + ruleName);
                return false;
            }

            MDC.put("result", "ALLOWED");
            MDC.put("requestsMade", String.valueOf(requestsMade));
            log.info("Rate limit check passed");

            response.setHeader("X-RateLimit-Limit", String.valueOf(effectiveLimit));

            // Token Bucket: requestsMade = tokensRemaining after consumption (returned by Lua)
            // Window-based: remaining = limit - requestsMade
            int remaining = isTokenBucket
                    ? requestsMade
                    : Math.max(0, rule.getLimit() - requestsMade);

            response.setHeader("X-RateLimit-Remaining", String.valueOf(remaining));

            if (isTokenBucket) {
                response.setHeader("X-RateLimit-Refill-Rate",
                        rule.getRefillRatePerSecond() + " tokens/sec");
            }

            return true;

        } finally {
            // Always clear MDC — Tomcat thread pool reuse means stale values leak into unrelated requests
            MDC.clear();
        }
    }
}