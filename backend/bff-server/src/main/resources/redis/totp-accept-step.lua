-- OTP 번호의 시간 단계를 한 번만 통과시킴 (원자적: 비교와 기록을 한 번에 → 같은 번호로 동시에 보낸 두 요청이 둘 다 통과하지 않음)
-- KEYS[1] = 마지막으로 통과한 시간 단계 키
-- ARGV[1] = 이번에 맞은 시간 단계, ARGV[2] = 보관 시간(밀리초)
-- 기록된 단계와 같거나 이전이면 0 (이미 쓴 번호), 아니면 기록하고 1
local last = redis.call('GET', KEYS[1])
if last and tonumber(last) >= tonumber(ARGV[1]) then
    return 0
end
redis.call('SET', KEYS[1], ARGV[1], 'PX', ARGV[2])
return 1
