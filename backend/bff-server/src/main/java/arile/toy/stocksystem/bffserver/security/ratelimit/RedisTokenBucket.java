package arile.toy.stocksystem.bffserver.security.ratelimit;

import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.scripting.support.ResourceScriptSource;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Redis 토큰 버킷 (Lua 로 확인·차감을 원자적으로)
 * Bucket4j 대신 이미 쓰는 StringRedisTemplate + Lua 로 구현 (의존성·연결 추가 없음, 계정 서버 Lua 와 같은 방식)
 * Redis 오류 때는 허용(fail-open): 속도 제한 장애로 주문 자체가 막히지 않게
 */
@Slf4j
@Component
public class RedisTokenBucket {

    static final RedisScript<Long> SCRIPT = script("redis/token-bucket.lua");

    private final StringRedisTemplate redisTemplate;

    public RedisTokenBucket(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    /** 토큰 1개를 쓸 수 있으면 true */
    public boolean tryConsume(String key, int capacity, double refillPerSecond) {
        try {
            Long allowed = redisTemplate.execute(SCRIPT, List.of(key),
                    String.valueOf(capacity), String.valueOf(refillPerSecond), "1");
            return allowed == null || allowed == 1L;
        } catch (DataAccessException e) {
            log.warn("Rate limit check failed, allowing request. key={}, reason={}", key, e.getMessage());
            return true;
        }
    }

    static RedisScript<Long> script(String path) {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setScriptSource(new ResourceScriptSource(new ClassPathResource(path)));
        script.setResultType(Long.class);
        return script;
    }
}
