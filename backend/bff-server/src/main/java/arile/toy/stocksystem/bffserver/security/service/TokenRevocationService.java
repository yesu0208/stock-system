package arile.toy.stocksystem.bffserver.security.service;

import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;

/**
 * 사용자별 '이 시각 이전에 발급된 토큰은 무효' 표시 (Redis)
 *
 * 액세스 토큰 인증 때 DB 에서 사용자를 다시 읽지 않게 되면서(토큰의 role 클레임 사용),
 * 비밀번호 변경·강제 로그아웃 같은 '이미 발급된 토큰 무효화'는 이 표시로 확인한다.
 * 리프레시 토큰 유효기간(7일) 동안 유지하면 그 안에 발급된 어떤 토큰도 다시 쓸 수 없다.
 */
@Service
@RequiredArgsConstructor
public class TokenRevocationService {

    static final String KEY_PREFIX = "auth:revoked-before:";
    static final Duration TTL = Duration.ofDays(7);

    private final StringRedisTemplate redisTemplate;

    /** 지금 이전에 발급된 이 사용자의 토큰을 모두 무효로 */
    public void revokeTokensIssuedBefore(String username, Instant when) {
        redisTemplate.opsForValue().set(KEY_PREFIX + username, String.valueOf(when.getEpochSecond()), TTL);
    }

    /**
     * JWT 발급 시각(iat)은 초 단위 → 무효화 시각(초)보다 '앞선' 토큰만 무효 (같은 초에 새로 받은 토큰은 유효)
     */
    public boolean isRevoked(String username, Instant issuedAt) {
        if (issuedAt == null) {
            return false;
        }
        String value = redisTemplate.opsForValue().get(KEY_PREFIX + username);
        if (value == null) {
            return false;
        }
        return issuedAt.getEpochSecond() < Long.parseLong(value);
    }
}
