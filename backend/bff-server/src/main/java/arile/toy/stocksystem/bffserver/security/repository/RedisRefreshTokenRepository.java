package arile.toy.stocksystem.bffserver.security.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Repository;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;

@Repository
@RequiredArgsConstructor
public class RedisRefreshTokenRepository implements  RefreshTokenRepository {

    private final StringRedisTemplate redisTemplate;
    private final Clock clock;

    private static final String PREFIX = "refresh:";
    // 사용자별 리프레시 토큰 jti 목록 (전부 폐기용). 만료는 마지막 발급 기준 리프레시 유효기간
    static final String USER_PREFIX = "refresh:user:";
    // 재발급에 쓴 토큰 표시 (값: 쓴 시각 epoch 밀리초)
    //  만료된 토큰은 서명 검사에서 먼저 걸러지므로, 리프레시 유효기간(7일)보다 길게만 보관하면 된다
    static final String USED_PREFIX = "refresh:used:";
    static final Duration USED_MARKER_TTL = Duration.ofDays(15);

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
            redisTemplate.opsForValue().set(USED_PREFIX + jti, String.valueOf(clock.millis()), USED_MARKER_TTL);
        }
        return username;
    }

    @Override
    public Optional<Instant> rotatedAt(String jti) {
        String value = redisTemplate.opsForValue().get(USED_PREFIX + jti);
        return value == null ? Optional.empty() : Optional.of(Instant.ofEpochMilli(Long.parseLong(value)));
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
