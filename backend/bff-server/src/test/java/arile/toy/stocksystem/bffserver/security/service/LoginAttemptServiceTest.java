package arile.toy.stocksystem.bffserver.security.service;

import arile.toy.stocksystem.bffserver.exception.user.LoginLockedException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

@DisplayName("[Security] 로그인 실패 잠금 테스트")
class LoginAttemptServiceTest {

    private StringRedisTemplate redisTemplate;
    private ValueOperations<String, String> valueOps;
    private LoginAttemptService sut;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redisTemplate = mock(StringRedisTemplate.class);
        valueOps = mock(ValueOperations.class);
        given(redisTemplate.opsForValue()).willReturn(valueOps);
        sut = new LoginAttemptService(redisTemplate);
    }

    @Test
    @DisplayName("실패가 5번 미만이면 통과, 5번 이상이면 잠금")
    void checkNotLocked() {
        given(valueOps.get("auth:login-fail:u1")).willReturn("4");
        given(valueOps.get("auth:login-fail:u2")).willReturn("5");

        assertThatNoException().isThrownBy(() -> sut.checkNotLocked("u1"));
        assertThatNoException().isThrownBy(() -> sut.checkNotLocked("u3"));
        assertThatThrownBy(() -> sut.checkNotLocked("u2")).isInstanceOf(LoginLockedException.class);
    }

    @Test
    @DisplayName("실패 기록은 Lua 로 증가·만료(10분)를 한 번에, 성공하면 기록 삭제")
    void recordAndReset() {
        sut.recordFailure("u1");
        sut.reset("u1");

        verify(redisTemplate).execute(eq(LoginAttemptService.FAILURE_SCRIPT), eq(List.of("auth:login-fail:u1")),
                eq("600000"), eq("5"));
        verify(redisTemplate).delete("auth:login-fail:u1");
    }
}
