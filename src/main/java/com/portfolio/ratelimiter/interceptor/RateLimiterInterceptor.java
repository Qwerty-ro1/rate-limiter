package com.portfolio.ratelimiter.interceptor;

import com.portfolio.ratelimiter.config.RateLimiterProperties;
import com.portfolio.ratelimiter.config.RateLimiterProperties.RateLimitRule;
import com.portfolio.ratelimiter.strategy.KeyExtractor;
import com.portfolio.ratelimiter.strategy.RateLimitStrategy;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.servlet.HandlerInterceptor;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class RateLimiterInterceptor implements HandlerInterceptor {

    private final RateLimiterProperties properties;
    private final Map<RateLimiterProperties.KeyExtractorType, KeyExtractor> extractors = new ConcurrentHashMap<>();
    private final Map<RateLimiterProperties.AlgorithmType, RateLimitStrategy> strategies = new ConcurrentHashMap<>();
    private final AntPathMatcher pathMatcher = new AntPathMatcher();

    public RateLimiterInterceptor(RateLimiterProperties properties,
                                  List<KeyExtractor> keyExtractors,
                                  List<RateLimitStrategy> rateLimitStrategies) {
        this.properties = properties;
        keyExtractors.forEach(e -> this.extractors.put(e.getType(), e));
        rateLimitStrategies.forEach(s -> this.strategies.put(s.getType(), s));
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

        // 3. Resolve algorithm strategy for this rule
        RateLimitStrategy strategy = strategies.get(rule.getAlgorithm());
        if (strategy == null) {
            throw new IllegalStateException("No RateLimitStrategy found for algorithm: " + rule.getAlgorithm());
        }

        // Namespaced storage key: "ruleName:clientKey"
        // Fixed window strategy appends windowStart internally
        // Sliding window strategy uses this key directly as the ZSET key
        String storageKey = ruleName + ":" + clientKey;

        // 4. Delegate to strategy — single call, atomic inside Redis Lua
        int requestsMade = strategy.incrementAndGetCurrentCount(storageKey, rule);

        long currentTimestamp = Instant.now().getEpochSecond();
        long windowStart = currentTimestamp - (currentTimestamp % rule.getWindowSeconds());
        long secondsRemaining = (windowStart + rule.getWindowSeconds()) - currentTimestamp;

        // 5. Enforce limit
        if (requestsMade > rule.getLimit()) {
            response.setStatus(429);
            response.setHeader("X-RateLimit-Limit", String.valueOf(rule.getLimit()));
            response.setHeader("X-RateLimit-Remaining", "0");
            response.setHeader("Retry-After", String.valueOf(Math.max(0, secondsRemaining)));
            response.setContentType("text/plain;charset=UTF-8");
            response.getWriter().write("Too Many Requests. Rate limit exceeded for rule: " + ruleName);
            return false;
        }

        response.setHeader("X-RateLimit-Limit", String.valueOf(rule.getLimit()));
        response.setHeader("X-RateLimit-Remaining", String.valueOf(Math.max(0, rule.getLimit() - requestsMade)));
        return true;
    }
}