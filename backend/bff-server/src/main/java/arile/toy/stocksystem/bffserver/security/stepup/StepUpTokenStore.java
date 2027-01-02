package arile.toy.stocksystem.bffserver.security.stepup;

import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.Optional;

/** 추가 인증 토큰: Redis stepup:{토큰} = 사용자 (유효 시간 동안 여러 번 쓸 수 있음) */
@Component
@RequiredArgsConstructor
public class StepUpTokenStore {

    static final String PREFIX = "stepup:";
    private static final int TOKEN_BYTES = 32;

    private final StringRedisTemplate redisTemplate;
    private final SecureRandom random = new SecureRandom();

    public String issue(String username, Duration ttl) {
        byte[] bytes = new byte[TOKEN_BYTES];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        redisTemplate.opsForValue().set(PREFIX + token, username, ttl);
        return token;
    }

    /** 토큰의 사용자 (없거나 만료됐으면 빈 값) */
    public Optional<String> find(String token) {
        return Optional.ofNullable(redisTemplate.opsForValue().get(PREFIX + token));
    }
}
