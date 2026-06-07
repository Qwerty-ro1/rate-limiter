-- KEYS[1] = storageKey (e.g. "public-catalog:192.168.1.1:1700000000")
-- ARGV[1] = windowSeconds
local current = redis.call('INCR', KEYS[1])
if current == 1 then
    -- First request in this window — set expiry so key self-cleans
    redis.call('EXPIRE', KEYS[1], tonumber(ARGV[1]))
end
return current