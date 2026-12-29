package arile.toy.stocksystem.bffserver.security.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

@DisplayName("[Security] 토큰 무효화 표시 테스트")
class TokenRevocationServiceTest {

    private ValueOperations<String, String> valueOps;
    private TokenRevocationService sut;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        valueOps = mock(ValueOperations.class);
        given(redisTemplate.opsForValue()).willReturn(valueOps);
        sut = new TokenRevocationService(redisTemplate);
    }

    @Test
    @DisplayName("무효화 시각(초)을 7일 동안 기록한다")
    void revoke() {
        sut.revokeTokensIssuedBefore("u1", Instant.ofEpochSecond(1_000));

        verify(valueOps).set("auth:revoked-before:u1", "1000", TokenRevocationService.TTL);
    }

    @Test
    @DisplayName("무효화 시각보다 앞서 발급된 토큰만 무효 (같은 초·이후 발급은 유효)")
    void isRevoked() {
        given(valueOps.get("auth:revoked-before:u1")).willReturn("1000");

        assertThat(sut.isRevoked("u1", Instant.ofEpochSecond(999))).isTrue();
        assertThat(sut.isRevoked("u1", Instant.ofEpochSecond(1000))).isFalse();
        assertThat(sut.isRevoked("u1", Instant.ofEpochSecond(1001))).isFalse();
    }

    @Test
    @DisplayName("표시가 없거나 발급 시각을 모르면 무효가 아니다")
    void notRevoked() {
        assertThat(sut.isRevoked("u2", Instant.ofEpochSecond(1))).isFalse();
        assertThat(sut.isRevoked("u1", null)).isFalse();
    }
}
