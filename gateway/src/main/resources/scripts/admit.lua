-- Checks the pace and the budget, and sets the money aside, in one step that nothing can interrupt.
-- With separate steps, two gateway copies could both see room for a last request.
-- KEYS: pace, spent today   ARGV: requests per minute, burst, money to set aside, daily budget
local clock = redis.call('TIME')
local now = clock[1] * 1000 + math.floor(clock[2] / 1000)
local gap = 60000 / tonumber(ARGV[1])
local slot = math.max(tonumber(redis.call('GET', KEYS[1]) or 0), now)
local wait = slot - now - gap * (tonumber(ARGV[2]) - 1)
if wait > 0 then
  return {1, math.ceil(wait)}
end

local reserve = tonumber(ARGV[3])
local spent = tonumber(redis.call('GET', KEYS[2]) or 0)
if spent + reserve > tonumber(ARGV[4]) then
  return {2, spent}
end

redis.call('SET', KEYS[1], string.format('%.0f', slot + gap), 'PX', math.ceil(slot + gap - now))
redis.call('INCRBY', KEYS[2], ARGV[3])
redis.call('EXPIRE', KEYS[2], 172800)
return {0, spent + reserve}
