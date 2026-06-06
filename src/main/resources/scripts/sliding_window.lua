-- KEYS[1] = storageKey
-- ARGV[1] = currentTimestamp (epoch seconds)
-- ARGV[2] = windowSeconds
-- ARGV[3] = ttl for the key
local now = tonumber(ARGV[1])
local window = tonumber(ARGV[2])
local ttl = tonumber(ARGV[3])
local clearBefore = now - window

-- Remove timestamps outside the current window
redis.call('ZREMRANGEBYSCORE', KEYS[1], 0, clearBefore)
-- Add current request timestamp as both score and member (unique via suffix)
redis.call('ZADD', KEYS[1], now, now .. '-' .. redis.call('INCR', KEYS[1] .. ':seq'))
-- Set TTL so orphaned keys self-clean
redis.call('EXPIRE', KEYS[1], ttl)
-- Return count of requests in current window
return redis.call('ZCARD', KEYS[1])