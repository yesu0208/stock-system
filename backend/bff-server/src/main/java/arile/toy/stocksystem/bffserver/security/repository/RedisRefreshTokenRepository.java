package arile.toy.stocksystem.bffserver.security.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Repository;

import java.time.Duration;
import java.util.Set;

@Repository
@RequiredArgsConstructor
public class RedisRefreshTokenRepository implements  RefreshTokenRepository {

    private final StringRedisTemplate redisTemplate;

    private static final String PREFIX = "refresh:";
    // 사용자별 리프레시 토큰 jti 목록 (전부 폐기용). 만료는 마지막 발급 기준 리프레시 유효기간
    static final String USER_PREFIX = "refresh:user:";

    @Override
    public void save(String jti, String username, long ttlMillis) {
        redisTemplate.opsForValue().set(
                PREFIX + jti,
                username,
                Duration.ofMillis(ttlMillis)
        );
        redisTemplate.opsForSet().add(USER_PREFIX + username, jti);
        redisTemplate.expire(USER_PREFIX + username, Duration.ofMillis(ttlMillis));
    }

    @Override
    public boolean exists(String jti) {
        return Boolean.TRUE.equals(redisTemplate.hasKey(PREFIX + jti));
    }

    @Override
    public void delete(String jti) {
        String username = redisTemplate.opsForValue().getAndDelete(PREFIX + jti);
        if (username != null) {
            redisTemplate.opsForSet().remove(USER_PREFIX + username, jti);
        }
    }

    @Override
    public String consume(String jti) {
        String username = redisTemplate.opsForValue().getAndDelete(PREFIX + jti);
        if (username != null) {
            redisTemplate.opsForSet().remove(USER_PREFIX + username, jti);
        }
        return username;
    }

    @Override
    public void deleteAllByUsername(String username) {
        Set<String> jtis = redisTemplate.opsForSet().members(USER_PREFIX + username);
        if (jtis != null && !jtis.isEmpty()) {
            redisTemplate.delete(jtis.stream().map(jti -> PREFIX + jti).toList());
        }
        redisTemplate.delete(USER_PREFIX + username);
    }
}
