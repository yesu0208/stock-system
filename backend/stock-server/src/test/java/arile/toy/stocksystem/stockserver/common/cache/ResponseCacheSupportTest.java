package arile.toy.stocksystem.stockserver.common.cache;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ScanOptions;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 응답 캐시 재구성 */
@DisplayName("[Cache] 응답 캐시 재구성 테스트")
class ResponseCacheSupportTest {

    record Msg(Long id, String username, String stockCode) {
    }

    private static final String PREFIX = "user:order:";

    private RedisTemplate<String, Msg> template;
    private HashOperations<String, Object, Object> hashOps;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        template = mock(RedisTemplate.class);
        hashOps = mock(HashOperations.class);
        doReturn(hashOps).when(template).opsForHash();
    }

    @SuppressWarnings("unchecked")
    private void givenKeys(String... keys) {
        Cursor<String> cursor = mock(Cursor.class);
        Boolean[] more = new Boolean[keys.length];
        for (int i = 0; i < keys.length; i++) {
            more[i] = i < keys.length - 1;
        }
        when(cursor.hasNext()).thenReturn(keys.length > 0, more);
        if (keys.length > 0) {
            String[] rest = java.util.Arrays.copyOfRange(keys, 1, keys.length);
            when(cursor.next()).thenReturn(keys[0], rest);
        }
        when(template.scan(any(ScanOptions.class))).thenReturn(cursor);
    }

    @Test
    @DisplayName("내 종목인데 DB 에서 열려 있지 않은 항목은 지우고, 다른 그룹 종목 항목은 그대로 둔다")
    void removesOnlyMyStaleEntries() {
        givenKeys("user:order:u1");
        when(hashOps.entries("user:order:u1")).thenReturn(Map.of(
                "1", new Msg(1L, "u1", "005930"),     // 열림 → 유지
                "2", new Msg(2L, "u1", "005930"),     // 이미 끝남 → 삭제
                "3", new Msg(3L, "u1", "000660")));   // 다른 그룹 종목 → 건드리지 않음

        int removed = ResponseCacheSupport.rebuild(template, PREFIX, List.of("005930"),
                List.of(new Msg(1L, "u1", "005930")),
                Msg::username, m -> m.id().toString(), Msg::stockCode, Duration.ofDays(1));

        assertThat(removed).isEqualTo(1);
        verify(hashOps).delete("user:order:u1", "2");
        verify(hashOps, never()).delete("user:order:u1", "3");
        verify(hashOps, never()).delete("user:order:u1", "1");
    }

    @Test
    @DisplayName("빠진 열린 항목은 다시 쓰고 키 TTL 을 건다")
    void rewritesOpenEntriesWithTtl() {
        givenKeys();
        Msg open = new Msg(7L, "u2", "005930");

        ResponseCacheSupport.rebuild(template, PREFIX, List.of("005930"), List.of(open),
                Msg::username, m -> m.id().toString(), Msg::stockCode, Duration.ofDays(1));

        verify(hashOps).put("user:order:u2", "7", open);
        verify(template).expire("user:order:u2", Duration.ofDays(1));
    }

    @Test
    @DisplayName("TTL 이 없으면(알림) 만료를 걸지 않는다")
    void noTtlForPersistentItems() {
        givenKeys();
        Msg open = new Msg(7L, "u2", "005930");

        ResponseCacheSupport.rebuild(template, "user:alert:", List.of("005930"), List.of(open),
                Msg::username, m -> m.id().toString(), Msg::stockCode, null);

        verify(template, never()).expire(any(String.class), any(Duration.class));
    }

    @Test
    @DisplayName("put 은 값을 쓰고 키 TTL 을 갱신한다")
    void putRefreshesTtl() {
        Msg msg = new Msg(1L, "u1", "005930");

        ResponseCacheSupport.put(template, "user:order:u1", "1", msg, Duration.ofDays(1));

        verify(hashOps).put("user:order:u1", "1", msg);
        verify(template).expire("user:order:u1", Duration.ofDays(1));
    }
}
