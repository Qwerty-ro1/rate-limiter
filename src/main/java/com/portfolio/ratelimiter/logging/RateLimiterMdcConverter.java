package com.portfolio.ratelimiter.logging;

import ch.qos.logback.classic.pattern.ClassicConverter;
import ch.qos.logback.classic.spi.ILoggingEvent;

public class RateLimiterMdcConverter extends ClassicConverter {

    @Override
    public String convert(ILoggingEvent event) {
        String rule = event.getMDCPropertyMap().get("rule");
        if (rule == null || rule.isEmpty()) {
            // Not a rate limiter log line — print nothing
            return "";
        }
        return String.format(" [rule=%s] [client=%s] [algo=%s] [result=%s] [count=%s]",
                rule,
                event.getMDCPropertyMap().getOrDefault("clientKey", "-"),
                event.getMDCPropertyMap().getOrDefault("algorithm", "-"),
                event.getMDCPropertyMap().getOrDefault("result", "-"),
                event.getMDCPropertyMap().getOrDefault("requestsMade", "-")
        );
    }
}