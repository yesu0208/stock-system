package arile.toy.stocksystem.common.stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.PendingMessage;
import org.springframework.data.redis.connection.stream.PendingMessages;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 공통 컨슈머의 파티션 순서 보장 테스트.
 * 같은 파티션 키(예: 같은 사용자)의 앞 레코드가 실패하면 뒤 레코드는 처리하지 않고 pending 으로 남겨,
 * 재시도에서 ID 순서대로 처리되는지 확인한다.
 */
@DisplayName("[Consumer] 공통 Redis Stream 컨슈머 — 파티션 순서 보장")
class RedisStreamConsumerSupportTest {

    private static final String STREAM = "trade-executed";
    private static final String GROUP = "account-group";
    private static final String TYPE = "TRADE_EXECUTED";

    static class OrderedConsumer extends RedisStreamConsumerSupport {

        final List<String> handled = Collections.synchronizedList(new ArrayList<>());
        final Set<String> failing = Collections.synchronizedSet(new HashSet<>());

        OrderedConsumer(RedisTemplate<String, Object> template) {
            super(template, STREAM, GROUP, TYPE, "test-consumer", "processed:test:", "retry:test:", "test-dlq");
        }

        @Override
        protected Object partitionKey(MapRecord<String, Object, Object> record) {
            return record.getValue().get("user");
        }

        @Override
        protected void handle(MapRecord<String, Object, Object> record) {
            String id = record.getId().getValue();
            if (failing.contains(id)) {
                throw new IllegalStateException("fail " + id);
            }
            handled.add(id);
        }
    }

    private RedisTemplate<String, Object> template;
    private StreamOperations<String, Object, Object> streamOps;
    private OrderedConsumer consumer;
    private final Map<String, MapRecord<String, Object, Object>> records = new HashMap<>();

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        template = mock(RedisTemplate.class);
        streamOps = mock(StreamOperations.class);
        ValueOperations<String, Object> valueOps = mock(ValueOperations.class);
        lenient().doReturn(streamOps).when(template).opsForStream();
        lenient().doReturn(valueOps).when(template).opsForValue();
        // 처리 상태 없음 → 항상 선점 성공
        lenient().doReturn(true).when(valueOps).setIfAbsent(anyString(), eq("PROCESSING"), any(Duration.class));
        consumer = new OrderedConsumer(template);
    }

    private MapRecord<String, Object, Object> record(String id, String user) {
        Map<Object, Object> value = new HashMap<>();
        value.put("type", TYPE);
        value.put("user", user);
        MapRecord<String, Object, Object> r = StreamRecords.newRecord().in(STREAM).withId(RecordId.of(id)).ofMap(value);
        records.put(id, r);
        return r;
    }

    private void givenRead(List<MapRecord<String, Object, Object>> batch) {
        doReturn(batch).when(streamOps).read(any(Consumer.class), any(StreamReadOptions.class), any(StreamOffset.class));
    }

    /** 주어진 ID 들이 pending 이고, claim 하면 그 레코드가 돌아오도록 */
    private void givenPending(String... ids) {
        List<PendingMessage> messages = new ArrayList<>();
        for (String id : ids) {
            messages.add(new PendingMessage(RecordId.of(id), Consumer.from(GROUP, "test-consumer"), Duration.ofSeconds(30), 1L));
            doReturn(List.of(records.get(id))).when(streamOps)
                    .claim(eq(STREAM), eq(GROUP), eq("test-consumer"), any(Duration.class), eq(RecordId.of(id)));
        }
        doReturn(new PendingMessages(GROUP, messages)).when(streamOps)
                .pending(eq(STREAM), eq(GROUP), any(Range.class), eq(20L));
    }

    @Test
    @DisplayName("앞 레코드가 실패하면 같은 사용자의 뒤 레코드는 처리·ack 하지 않고, 다른 사용자는 그대로 처리한다")
    void failureBlocksLaterRecordsOfSamePartition() {
        givenRead(List.of(record("1-0", "A"), record("2-0", "A"), record("3-0", "B")));
        consumer.failing.add("1-0");

        consumer.consume();

        assertThat(consumer.handled).containsExactly("3-0");
        verify(streamOps, never()).acknowledge(STREAM, GROUP, RecordId.of("1-0"));
        verify(streamOps, never()).acknowledge(STREAM, GROUP, RecordId.of("2-0"));
        verify(streamOps).acknowledge(STREAM, GROUP, RecordId.of("3-0"));
        assertThat(consumer.isPartitionBlocked("A")).isTrue();
        assertThat(consumer.isPartitionBlocked("B")).isFalse();
    }

    @Test
    @DisplayName("막힌 파티션의 새 레코드도 다음 배치에서 처리하지 않는다 (재시도 차례를 기다림)")
    void blockedPartitionSkipsNewRecords() {
        givenRead(List.of(record("1-0", "A")));
        consumer.failing.add("1-0");
        consumer.consume();

        givenRead(List.of(record("4-0", "A")));
        consumer.consume();

        assertThat(consumer.handled).isEmpty();
        verify(streamOps, never()).acknowledge(STREAM, GROUP, RecordId.of("4-0"));
    }

    @Test
    @DisplayName("재시도에서 앞 레코드가 또 실패하면 같은 회차에 뒤 레코드를 처리하지 않는다")
    void retryKeepsOrderWhenHeadStillFails() {
        givenRead(List.of(record("1-0", "A"), record("2-0", "A")));
        consumer.failing.add("1-0");
        consumer.consume();

        givenPending("1-0", "2-0");
        consumer.retry();

        assertThat(consumer.handled).isEmpty();
        verify(streamOps, never()).claim(eq(STREAM), eq(GROUP), anyString(), any(Duration.class), eq(RecordId.of("3-0")));
        assertThat(consumer.isPartitionBlocked("A")).isTrue();
    }

    @Test
    @DisplayName("앞 레코드가 재시도로 처리되면 뒤 레코드를 ID 순서대로 처리하고 파티션 막힘을 푼다")
    void retryDrainsPartitionInOrderThenUnblocks() {
        givenRead(List.of(record("1-0", "A"), record("2-0", "A")));
        consumer.failing.add("1-0");
        consumer.consume();

        consumer.failing.clear();
        givenPending("1-0", "2-0");
        consumer.retry();

        assertThat(consumer.handled).containsExactly("1-0", "2-0");
        assertThat(consumer.isPartitionBlocked("A")).isFalse();

        // 막힘이 풀린 뒤 새 레코드는 바로 처리
        givenRead(List.of(record("5-0", "A")));
        consumer.consume();
        assertThat(consumer.handled).containsExactly("1-0", "2-0", "5-0");
    }

    @Test
    @DisplayName("다른 타입 레코드는 파티션과 상관없이 ack 만 한다")
    void otherTypeIsAckedWithoutBlocking() {
        Map<Object, Object> value = new HashMap<>();
        value.put("type", "OTHER");
        value.put("user", "A");
        MapRecord<String, Object, Object> other =
                StreamRecords.newRecord().in(STREAM).withId(RecordId.of("9-0")).ofMap(value);
        givenRead(List.of(other));

        consumer.consume();

        verify(streamOps).acknowledge(STREAM, GROUP, RecordId.of("9-0"));
        assertThat(consumer.isPartitionBlocked("A")).isFalse();
    }

    @Test
    @DisplayName("재시작 직후에는 자기 pending 을 ID 순서대로 먼저 처리한 뒤 새 레코드를 읽는다")
    void recoversOwnPendingBeforeReadingNew() {
        MapRecord<String, Object, Object> old1 = record("1-0", "A");
        MapRecord<String, Object, Object> old2 = record("2-0", "A");
        doReturn(new PendingMessages(GROUP, List.of(
                new PendingMessage(RecordId.of("1-0"), Consumer.from(GROUP, "test-consumer"), Duration.ofSeconds(1), 1L),
                new PendingMessage(RecordId.of("2-0"), Consumer.from(GROUP, "test-consumer"), Duration.ofSeconds(1), 1L))))
                .when(streamOps).pending(eq(STREAM), eq(Consumer.from(GROUP, "test-consumer")), any(Range.class), eq(500L));
        doReturn(List.of(old1)).when(streamOps).range(STREAM, Range.closed("1-0", "1-0"));
        doReturn(List.of(old2)).when(streamOps).range(STREAM, Range.closed("2-0", "2-0"));
        givenRead(List.of(record("3-0", "A")));

        consumer.consume();

        assertThat(consumer.handled).containsExactly("1-0", "2-0", "3-0");
    }

    @Test
    @DisplayName("복구 중 앞 레코드가 실패하면 같은 사용자의 새 레코드는 막힌다")
    void recoveryFailureBlocksPartition() {
        MapRecord<String, Object, Object> old1 = record("1-0", "A");
        doReturn(new PendingMessages(GROUP, List.of(
                new PendingMessage(RecordId.of("1-0"), Consumer.from(GROUP, "test-consumer"), Duration.ofSeconds(1), 1L))))
                .when(streamOps).pending(eq(STREAM), eq(Consumer.from(GROUP, "test-consumer")), any(Range.class), eq(500L));
        doReturn(List.of(old1)).when(streamOps).range(STREAM, Range.closed("1-0", "1-0"));
        consumer.failing.add("1-0");
        givenRead(List.of(record("3-0", "A"), record("4-0", "B")));

        consumer.consume();

        assertThat(consumer.handled).containsExactly("4-0");
        assertThat(consumer.isPartitionBlocked("A")).isTrue();
    }

    @Test
    @DisplayName("복구 조회가 실패하면 새 레코드도 읽지 않고 다음 주기에 다시 시도한다")
    void recoveryErrorSkipsReading() {
        doReturn(null).when(streamOps).pending(eq(STREAM), any(Consumer.class), any(Range.class), eq(500L));
        org.mockito.Mockito.doThrow(new IllegalStateException("redis down")).doReturn(null)
                .when(streamOps).pending(eq(STREAM), any(Consumer.class), any(Range.class), eq(500L));
        givenRead(List.of(record("3-0", "A")));

        consumer.consume();
        assertThat(consumer.handled).isEmpty();
        verify(streamOps, never()).read(any(Consumer.class), any(StreamReadOptions.class), any(StreamOffset.class));

        consumer.consume();
        assertThat(consumer.handled).containsExactly("3-0");
    }
}
