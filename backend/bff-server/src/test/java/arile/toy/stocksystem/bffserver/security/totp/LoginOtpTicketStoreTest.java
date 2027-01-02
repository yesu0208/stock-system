package arile.toy.stocksystem.bffserver.security.totp;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class LoginOtpTicketStoreTest {

    private StringRedisTemplate redisTemplate;
    private ValueOperations<String, String> valueOps;
    private LoginOtpTicketStore store;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redisTemplate = mock(StringRedisTemplate.class);
        valueOps = mock(ValueOperations.class);
        doReturn(valueOps).when(redisTemplate).opsForValue();
        store = new LoginOtpTicketStore(redisTemplate);
    }

    @Test
    @DisplayName("발급: 추측할 수 없는 확인표(43글자)를 만들어 login:otp:{확인표} = 사용자로 5분 저장하고, 매번 다르다")
    void issue() {
        String first = store.issue("user1");
        String second = store.issue("user1");

        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        verify(valueOps, org.mockito.Mockito.times(2)).set(key.capture(), eq("user1"), eq(Duration.ofMinutes(5)));
        assertThat(key.getAllValues()).containsExactly("login:otp:" + first, "login:otp:" + second);
        assertThat(first).hasSize(43).matches("[A-Za-z0-9_-]+").isNotEqualTo(second);
    }

    @Test
    @DisplayName("조회: 있으면 사용자, 없거나 만료됐으면 빈 값 / 삭제: 키를 지운다")
    void findAndDelete() {
        given(valueOps.get("login:otp:t1")).willReturn("user1");

        assertThat(store.find("t1")).contains("user1");
        assertThat(store.find("t2")).isEmpty();

        store.delete("t1");
        verify(redisTemplate).delete("login:otp:t1");
    }
}
