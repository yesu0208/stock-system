package arile.toy.stocksystem.bffserver.security.service;

import arile.toy.stocksystem.bffserver.exception.user.LoginLockedException;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.scripting.support.ResourceScriptSource;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;

/**
 * 로그인 실패 잠금: 아이디별 5번 실패하면 10분 잠금 (Redis 카운터)
 * 성공하면 실패 기록을 지움. IP 단위 제한은 nginx limit_req 가 맡음
 */
@Service
public class LoginAttemptService {

    static final String KEY_PREFIX = "auth:login-fail:";
    static final int MAX_FAILURES = 5;
    static final Duration LOCK_DURATION = Duration.ofMinutes(10);
    static final RedisScript<Long> FAILURE_SCRIPT = script();

    private final StringRedisTemplate redisTemplate;

    public LoginAttemptService(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    /** 잠겨 있으면 LoginLockedException (비밀번호 확인 전에 호출) */
    public void checkNotLocked(String username) {
        String failures = redisTemplate.opsForValue().get(KEY_PREFIX + username);
        if (failures != null && Long.parseLong(failures) >= MAX_FAILURES) {
            throw new LoginLockedException();
        }
    }

    /** 실패 1회 기록 (증가·만료를 원자적으로) */
    public void recordFailure(String username) {
        redisTemplate.execute(FAILURE_SCRIPT, List.of(KEY_PREFIX + username),
                String.valueOf(LOCK_DURATION.toMillis()), String.valueOf(MAX_FAILURES));
    }

    /** 로그인 성공: 실패 기록 삭제 */
    public void reset(String username) {
        redisTemplate.delete(KEY_PREFIX + username);
    }

    private static RedisScript<Long> script() {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setScriptSource(new ResourceScriptSource(new ClassPathResource("redis/login-failure.lua")));
        script.setResultType(Long.class);
        return script;
    }
}
