package com.portfolio.ratelimiter.model;

public class FixedWindowBucket{

    private final long windowStartTimestamp;
    private int requestCount;

    public FixedWindowBucket(long windowStartTimestamp) {
        this.windowStartTimestamp = windowStartTimestamp;
        this.requestCount = 0;
    }

    public int incrementAndGet() {
        return ++requestCount;
    }

    public int getRequestCount() {
        return requestCount;
    }

    public long getWindowStartTimestamp() {
        return windowStartTimestamp;
    }
}