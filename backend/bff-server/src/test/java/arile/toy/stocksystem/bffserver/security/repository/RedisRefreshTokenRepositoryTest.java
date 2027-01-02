package arile.toy.stocksystem.bffserver.security.repository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class RedisRefreshTokenRepositoryTest {

    private StringRedisTemplate redisTemplate;
    private ValueOperations<String, String> valueOps;
    private SetOperations<String, String> setOps;
    private RedisRefreshTokenRepository repository;

    private static final Instant NOW = Instant.parse("2027-01-02T06:00:00Z");

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redisTemplate = mock(StringRedisTemplate.class);
        valueOps = mock(ValueOperations.class);
        setOps = mock(SetOperations.class);
        doReturn(valueOps).when(redisTemplate).opsForValue();
        doReturn(setOps).when(redisTemplate).opsForSet();   // 사용자별 목록
        repository = new RedisRefreshTokenRepository(redisTemplate, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    @DisplayName("save: refresh:{jti} 키에 사용자명을 TTL과 함께 저장하고, 사용자별 목록에도 넣는다")
    void save() {
        repository.save("jti-1", "user1", 604_800_000L);

        verify(valueOps).set("refresh:jti-1", "user1", Duration.ofMillis(604_800_000L));
        verify(setOps).add("refresh:user:user1", "jti-1");
        verify(redisTemplate).expire("refresh:user:user1", Duration.ofMillis(604_800_000L));
    }

    @Test
    @DisplayName("exists: 키가 있으면 true, 없거나 결과가 null이면 false")
    void exists() {
        given(redisTemplate.hasKey("refresh:jti-1")).willReturn(true);
        given(redisTemplate.hasKey("refresh:jti-2")).willReturn(false);
        given(redisTemplate.hasKey("refresh:jti-3")).willReturn(null);

        assertThat(repository.exists("jti-1")).isTrue();
        assertThat(repository.exists("jti-2")).isFalse();
        assertThat(repository.exists("jti-3")).isFalse();
    }

    @Test
    @DisplayName("delete: refresh:{jti} 키를 꺼내며 지우고 사용자별 목록에서도 뺀다")
    void delete() {
        given(valueOps.getAndDelete("refresh:jti-1")).willReturn("user1");

        repository.delete("jti-1");

        verify(valueOps).getAndDelete("refresh:jti-1");
        verify(setOps).remove("refresh:user:user1", "jti-1");
    }

    @Test
    @DisplayName("consume: 한 번만 꺼낼 수 있다 (GETDEL) — 이미 쓴 토큰이면 null")
    void consume() {
        given(valueOps.getAndDelete("refresh:jti-1")).willReturn("user1", (String) null);

        assertThat(repository.consume("jti-1")).isEqualTo("user1");
        assertThat(repository.consume("jti-1")).isNull();
        verify(setOps).remove("refresh:user:user1", "jti-1");
    }

    @Test
    @DisplayName("consume: 꺼낸 토큰에는 재발급에 쓴 시각을 15일 동안 남긴다")
    void consume_marksRotation() {
        given(valueOps.getAndDelete("refresh:jti-1")).willReturn("user1");

        repository.consume("jti-1");

        verify(valueOps).set("refresh:used:jti-1", String.valueOf(NOW.toEpochMilli()), Duration.ofDays(15));
    }

    @Test
    @DisplayName("consume: 없는 토큰이면 사용 표시를 남기지 않는다")
    void consume_missing_noMark() {
        given(valueOps.getAndDelete("refresh:jti-1")).willReturn(null);

        repository.consume("jti-1");

        verify(valueOps, never()).set(anyString(), anyString(), ArgumentMatchers.any(Duration.class));
    }

    @Test
    @DisplayName("rotatedAt: 사용 표시가 있으면 그 시각, 없으면 빈 값")
    void rotatedAt() {
        given(valueOps.get("refresh:used:jti-1")).willReturn(String.valueOf(NOW.toEpochMilli()));
        given(valueOps.get("refresh:used:jti-2")).willReturn(null);

        assertThat(repository.rotatedAt("jti-1")).contains(NOW);
        assertThat(repository.rotatedAt("jti-2")).isEmpty();
    }

    @Test
    @DisplayName("deleteAllByUsername: 사용자의 리프레시 토큰을 모두 지운다")
    void deleteAll() {
        given(setOps.members("refresh:user:user1")).willReturn(Set.of("a"));

        repository.deleteAllByUsername("user1");

        verify(redisTemplate).delete(List.of("refresh:a"));
        verify(redisTemplate).delete("refresh:user:user1");
    }

    @Test
    @DisplayName("deleteAllByUsername: 목록이 비어 있으면 목록 키만 지운다")
    void deleteAll_empty() {
        given(setOps.members("refresh:user:user1")).willReturn(Set.of());

        repository.deleteAllByUsername("user1");

        verify(redisTemplate, never()).delete(ArgumentMatchers.<Collection<String>>any());
        verify(redisTemplate).delete("refresh:user:user1");
        verify(valueOps, never()).getAndDelete(anyString());
    }
}
