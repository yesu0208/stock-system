package arile.toy.stocksystem.bffserver.common.stream;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.stream.PendingMessagesSummary;
import org.springframework.data.redis.connection.stream.StreamInfo;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@DisplayName("[Job] Redis 스트림 정리 테스트")
class StreamTrimJobTest {

    private StringRedisTemplate redis;
    private StreamOperations<String, Object, Object> streamOps;
    private MeterRegistry registry;
    private final List<List<String>> rawCommands = new ArrayList<>();

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        streamOps = mock(StreamOperations.class);
        given(redis.<Object, Object>opsForStream()).willReturn(streamOps);
        registry = new SimpleMeterRegistry();
        // XTRIM MINID 는 명령을 직접 보냄 → 보낸 인자를 기록하고 지운 건수 3 을 돌려줌
        given(redis.execute(any(RedisCallback.class))).willAnswer(inv -> {
            RedisConnection connection = mock(RedisConnection.class);
            given(connection.execute(anyString(), any(byte[][].class))).willAnswer(call -> {
                List<String> command = new ArrayList<>();
                command.add(call.getArgument(0));
                for (int i = 1; i < call.getArguments().length; i++) {
                    command.add(new String((byte[]) call.getArgument(i), StandardCharsets.UTF_8));
                }
                rawCommands.add(command);
                return 3L;
            });
            return ((RedisCallback<Object>) inv.getArgument(0)).doInRedis(connection);
        });
    }

    @SuppressWarnings("unchecked")
    private StreamTrimJob job() {
        ObjectProvider<MeterRegistry> provider = mock(ObjectProvider.class);
        given(provider.getIfAvailable(any(Supplier.class))).willReturn(registry);
        return new StreamTrimJob(redis, 10_000L, 200_000L, provider);
    }

    @SuppressWarnings("unchecked")
    private static Cursor<String> cursor(List<String> keys) {
        Iterator<String> it = keys.iterator();
        Cursor<String> cursor = mock(Cursor.class);
        given(cursor.hasNext()).willAnswer(inv -> it.hasNext());
        given(cursor.next()).willAnswer(inv -> it.next());
        return cursor;
    }

    /** XINFO GROUPS 응답 한 그룹 (Redis 7 형식) */
    private static List<Object> group(String name, long pending, String lastDelivered, Long lag) {
        List<Object> fields = new ArrayList<>(List.of("name", name, "consumers", 1L, "pending", pending,
                "last-delivered-id", lastDelivered));
        if (lag != null) {
            fields.add("lag");
            fields.add(lag);
        }
        return fields;
    }

    private void givenGroups(String key, List<Object>... groups) {
        given(streamOps.groups(key)).willReturn(StreamInfo.XInfoGroups.fromList(List.of((Object[]) groups)));
    }

    private void givenPending(String key, String group, String minId, long count) {
        given(streamOps.pending(key, group)).willReturn(
                new PendingMessagesSummary(group, count, Range.closed(minId, minId), Map.of("c1", count)));
    }

    private double gauge(String name, String stream) {
        return registry.get(name).tag("stream", stream).gauge().value();
    }

    @Test
    @DisplayName("그룹이 있으면 모든 그룹이 처리한 앞부분만 지운다 (가장 오래된 pending, 없으면 마지막으로 넘겨준 레코드 중 가장 앞선 값)")
    @SuppressWarnings("unchecked")
    void minIdAcrossGroups() {
        givenGroups("trade", group("account", 2, "1700000000300-0", 5L), group("analytics", 0, "1700000000250-0", 40L));
        givenPending("trade", "account", "1700000000100-0", 2);
        given(streamOps.size("trade")).willReturn(1_000L);

        long removed = job().trim("trade");

        assertThat(removed).isEqualTo(3L);
        assertThat(rawCommands).containsExactly(List.of("XTRIM", "trade", "MINID", "~", "1700000000100-0"));
        verify(streamOps, never()).trim(anyString(), anyLong(), eq(true));
        assertThat(gauge("redis.stream.length", "trade")).isEqualTo(1_000.0);
        assertThat(gauge("redis.stream.lag", "trade")).isEqualTo(40.0);   // 그룹 중 가장 큰 lag
    }

    @Test
    @DisplayName("pending 이 없으면 마지막으로 넘겨준 레코드까지를 기준으로 하고, lag 를 모르면 0 으로 둔다")
    void minIdFromLastDelivered() {
        givenGroups("order-A", group("stock", 0, "1700000000500-3", null));
        given(streamOps.size("order-A")).willReturn(10L);

        job().trim("order-A");

        assertThat(rawCommands).containsExactly(List.of("XTRIM", "order-A", "MINID", "~", "1700000000500-3"));
        assertThat(gauge("redis.stream.lag", "order-A")).isZero();
    }

    @Test
    @DisplayName("그룹이 없는 스트림(DLQ)은 최근 dlq-max-len 건만 남긴다")
    void dlqByMaxLen() {
        given(streamOps.groups("order-dlq")).willReturn(StreamInfo.XInfoGroups.fromList(List.of()));
        given(streamOps.trim("order-dlq", 10_000L, true)).willReturn(7L);
        given(streamOps.size("order-dlq")).willReturn(10_000L);

        assertThat(job().trim("order-dlq")).isEqualTo(7L);
        assertThat(rawCommands).isEmpty();
    }

    @Test
    @DisplayName("정리한 뒤에도 비상 상한을 넘으면 MAXLEN ~ 상한으로 자르고 비상 절단 지표를 남긴다")
    void emergencyCut() {
        givenGroups("trade", group("account", 0, "1700000000000-0", 250_000L));
        given(streamOps.size("trade")).willReturn(260_000L, 200_050L);
        given(streamOps.trim("trade", 200_000L, true)).willReturn(59_950L);

        long removed = job().trim("trade");

        assertThat(removed).isEqualTo(3L + 59_950L);
        assertThat(registry.counter("redis.stream.emergency.trimmed", "stream", "trade").count()).isEqualTo(59_950.0);
        assertThat(gauge("redis.stream.length", "trade")).isEqualTo(200_050.0);
    }

    @Test
    @DisplayName("모든 스트림 키를 정리하고, 한 키가 실패해도 나머지는 계속한다 (지운 건수 합계를 기록)")
    void trimAll() {
        Cursor<String> cursor = cursor(List.of("order-A", "trade", "order-dlq"));
        given(redis.scan(any(ScanOptions.class))).willReturn(cursor);
        givenGroups("order-A", group("stock", 0, "1700000000500-0", 0L));
        given(streamOps.size("order-A")).willReturn(1L);
        given(streamOps.groups("trade")).willThrow(new QueryTimeoutException("slow"));
        given(streamOps.groups("order-dlq")).willReturn(StreamInfo.XInfoGroups.fromList(List.of()));
        given(streamOps.trim("order-dlq", 10_000L, true)).willReturn(2L);
        given(streamOps.size("order-dlq")).willReturn(1L);

        long total = job().trimAll();

        assertThat(total).isEqualTo(5L);
        assertThat(registry.counter("redis.stream.trimmed").count()).isEqualTo(5.0);
        verify(cursor).close();
    }
}
