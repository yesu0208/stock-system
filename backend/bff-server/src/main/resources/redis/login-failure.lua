-- 로그인 실패 횟수 증가 (원자적: 증가와 만료 설정을 한 번에 → 만료 없는 키가 남아 영구 잠금되는 일 없음)
-- KEYS[1] = 실패 횟수 키
-- ARGV[1] = 잠금 시간(밀리초), ARGV[2] = 잠금 기준 횟수
-- 첫 실패 때 만료를 걸고, 기준 횟수에 이르면 그때부터 다시 잠금 시간만큼 잠금
local count = redis.call('INCR', KEYS[1])
if count == 1 or count >= tonumber(ARGV[2]) then
    redis.call('PEXPIRE', KEYS[1], ARGV[1])
end
return count
