package arile.toy.stocksystem.bffserver.security.stepup;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class StepUpTokenStoreTest {

    @Test
    @DisplayName("발급: 추측할 수 없는 토큰(43글자)을 stepup:{토큰} = 사용자로 주어진 시간만큼 저장 / 조회: 없으면 빈 값")
    @SuppressWarnings("unchecked")
    void issueAndFind() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        doReturn(valueOps).when(redisTemplate).opsForValue();
        StepUpTokenStore store = new StepUpTokenStore(redisTemplate);

        String token = store.issue("user1", Duration.ofMinutes(5));

        assertThat(token).hasSize(43).matches("[A-Za-z0-9_-]+").isNotEqualTo(store.issue("user1", Duration.ofMinutes(5)));
        verify(valueOps).set("stepup:" + token, "user1", Duration.ofMinutes(5));

        given(valueOps.get("stepup:" + token)).willReturn("user1");
        assertThat(store.find(token)).contains("user1");
        assertThat(store.find("unknown")).isEmpty();
    }
}
