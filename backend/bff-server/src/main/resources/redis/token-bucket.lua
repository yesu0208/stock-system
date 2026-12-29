-- 토큰 버킷 (원자적: 확인·차감·저장을 한 번에)
-- KEYS[1] = 버킷 키
-- ARGV[1] = 용량(최대 토큰), ARGV[2] = 초당 채워지는 토큰 수, ARGV[3] = 이번에 쓸 토큰 수
-- 반환: 1 = 허용, 0 = 거절
-- 시각은 Redis 서버 시계(TIME)를 씀 → 여러 bff 인스턴스의 시계 차이와 무관
local capacity = tonumber(ARGV[1])
local refillPerSecond = tonumber(ARGV[2])
local requested = tonumber(ARGV[3])

local t = redis.call('TIME')
local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)

local data = redis.call('HMGET', KEYS[1], 'tokens', 'ts')
local tokens = tonumber(data[1])
local ts = tonumber(data[2])
if tokens == nil or ts == nil then
    tokens = capacity
    ts = now
end

local elapsed = now - ts
if elapsed < 0 then
    elapsed = 0
end
tokens = math.min(capacity, tokens + (elapsed * refillPerSecond / 1000))

local allowed = 0
if tokens >= requested then
    tokens = tokens - requested
    allowed = 1
end

redis.call('HSET', KEYS[1], 'tokens', tostring(tokens), 'ts', tostring(now))
-- 가득 찰 때까지 걸리는 시간 + 여유 1초 뒤 자동 삭제 (안 쓰는 사용자 키가 남지 않게)
redis.call('PEXPIRE', KEYS[1], math.ceil(capacity / refillPerSecond * 1000) + 1000)
return allowed
