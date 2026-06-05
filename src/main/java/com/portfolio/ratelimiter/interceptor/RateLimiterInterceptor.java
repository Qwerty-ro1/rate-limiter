package com.portfolio.ratelimiter.interceptor;

import com.portfolio.ratelimiter.config.RateLimiterProperties;
import com.portfolio.ratelimiter.config.RateLimiterProperties.RateLimitRule;
import com.portfolio.ratelimiter.model.FixedWindowBucket;
import com.portfolio.ratelimiter.strategy.KeyExtractor;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.scheduling.annotation.Scheduled;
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
    private final AntPathMatcher pathMatcher = new AntPathMatcher();

    // In-memory tracking storage: "ruleName:clientIdentifier" -> Bucket state
    private final ConcurrentHashMap<String, FixedWindowBucket> storage = new ConcurrentHashMap<>();

    public RateLimiterInterceptor(RateLimiterProperties properties, List<KeyExtractor> keyExtractors) {
        this.properties = properties;
        keyExtractors.forEach(extractor -> this.extractors.put(extractor.getType(), extractor));
    }

    // Evicts buckets whose window has fully elapsed. Runs every 5 minutes.
    // Worst-case staleness before eviction = windowSeconds + 5 minutes, which is
    // acceptable for an in-memory Phase 1 store. Phase 2 (Redis + TTL) makes this redundant.
    @Scheduled(fixedRateString = "${rate-limiting.eviction-interval-ms:300000}")
    public void evictExpiredBuckets() {
        long now = Instant.now().getEpochSecond();
        storage.entrySet().removeIf(entry -> {
            String rulePrefix = entry.getKey().split(":")[0];
            RateLimitRule rule = properties.getRules().get(rulePrefix);
            if (rule == null) return true; // Rule was removed from config — evict orphan
            long windowEnd = entry.getValue().getWindowStartTimestamp() + rule.getWindowSeconds();
            return windowEnd < now;
        });
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        if (!properties.isEnabled()) {
            return true;
        }

        String requestUri = request.getRequestURI();

        // 1. Identify if a configured rate limiting rule targets the incoming URI
        Map.Entry<String, RateLimitRule> matchedRuleEntry = properties.getRules().entrySet().stream()
                .filter(entry -> pathMatcher.match(entry.getValue().getPathPattern(), requestUri))
                .findFirst()
                .orElse(null);

        if (matchedRuleEntry == null) {
            return true;
        }

        String ruleName = matchedRuleEntry.getKey();
        RateLimitRule rule = matchedRuleEntry.getValue();

        // 2. Delegate to the assigned client identification extraction strategy
        KeyExtractor extractor = extractors.get(rule.getKeyExtractorType());
        if (extractor == null) {
            throw new IllegalStateException("No KeyExtractor found for type: " + rule.getKeyExtractorType());
        }

        String clientKey = extractor.extractKey(request);

        // STRICT SECURITY GUARD: Reject early with 401 if strategy returns null (missing required identification)
        if (clientKey == null) {
            response.setStatus(401);
            response.setContentType("text/plain;charset=UTF-8");
            response.getWriter().write("Missing required client identification header for rule: " + ruleName);
            return false;
        }

        // Construct completely isolated namespace key cache entry
        String storageKey = ruleName + ":" + clientKey;
        long currentTimestamp = Instant.now().getEpochSecond();
        long currentWindowStart = currentTimestamp - (currentTimestamp % rule.getWindowSeconds());

        // Single-element array wrapper to transfer state safely out of the concurrent lambda scope
        // (effectively-final capture requirement — not a thread-safety measure)
        final int[] requestsMadeHolder = new int[1];

        // 3. Compute current window bucket status AND increment inside the lambda atomically under the map segment lock
        FixedWindowBucket bucket = storage.compute(storageKey, (key, existingBucket) -> {
            FixedWindowBucket activeBucket = existingBucket;

            if (activeBucket == null || activeBucket.getWindowStartTimestamp() < currentWindowStart) {
                activeBucket = new FixedWindowBucket(currentWindowStart);
            }

            requestsMadeHolder[0] = activeBucket.incrementAndGet();
            return activeBucket;
        });

        int requestsMade = requestsMadeHolder[0];
        long secondsRemaining = (bucket.getWindowStartTimestamp() + rule.getWindowSeconds()) - currentTimestamp;

        // 4. Evaluate enforcement threshold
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