-- KEYS[1] = storageKey
-- ARGV[1] = maxTokens
-- ARGV[2] = refillRatePerSecond (tokens added per second)
-- ARGV[3] = currentTimestamp

local key = KEYS[1]
local maxTokens = tonumber(ARGV[1])
local refillRate = tonumber(ARGV[2])
local now = tonumber(ARGV[3])

local bucket = redis.call('HMGET', key, 'tokens', 'last_refill')
local currentTokens = tonumber(bucket[1])
local lastRefill = tonumber(bucket[2])

-- First request — initialise bucket with full tokens
if currentTokens == nil then
    currentTokens = maxTokens
    lastRefill = now
end

-- Calculate tokens to add based on elapsed time
local elapsed = now - lastRefill
local tokensToAdd = math.floor(elapsed * refillRate)
currentTokens = math.min(maxTokens, currentTokens + tokensToAdd)

if tokensToAdd > 0 then
    lastRefill = now
end

local ttl = math.ceil(maxTokens / refillRate) * 2

if currentTokens >= 1 then
    currentTokens = currentTokens - 1
    redis.call('HMSET', key, 'tokens', currentTokens, 'last_refill', lastRefill)
    redis.call('EXPIRE', key, ttl)
    return currentTokens  -- tokens remaining after consumption
end

redis.call('HMSET', key, 'tokens', currentTokens, 'last_refill', lastRefill)
redis.call('EXPIRE', key, ttl)
return -1  -- denied, no tokens left