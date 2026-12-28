package arile.toy.stocksystem.accountserver.trade.event.subscriber;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.stream.StreamInfo;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.StreamOperations;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;

/** 정산 전 체결 반영 스트림 소진 대기 */
@DisplayName("[Settle] 체결 반영 스트림 소진 대기")
class TradeStreamDrainWaiterTest {

    private static final String STREAM = "trade-executed-events";
    private static final String GROUP = "account-group";

    private StreamOperations<String, Object, Object> streamOps;
    private TradeStreamDrainWaiter waiter;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        RedisTemplate<String, Object> template = mock(RedisTemplate.class);
        streamOps = mock(StreamOperations.class);
        doReturn(streamOps).when(template).opsForStream();
        waiter = new TradeStreamDrainWaiter(template, STREAM, GROUP);
    }

    private void givenStream(String lastGeneratedId) {
        given(streamOps.info(STREAM)).willReturn(StreamInfo.XInfoStream.fromList(List.of(
                "length", 3L, "radix-tree-keys", 1L, "radix-tree-nodes", 2L, "groups", 1L,
                "last-generated-id", lastGeneratedId, "first-entry", List.of(), "last-entry", List.of())));
    }

    private void givenGroup(String lastDeliveredId, long pending) {
        given(streamOps.groups(STREAM)).willReturn(StreamInfo.XInfoGroups.fromList(List.of(
                List.of("name", GROUP, "consumers", 1L, "pending", pending, "last-delivered-id", lastDeliveredId))));
    }

    @Test
    @DisplayName("마지막 ID 까지 전달되고 pending 이 0 이면 소진된 것으로 본다")
    void drained() {
        givenStream("5-0");
        givenGroup("5-0", 0L);

        assertThat(waiter.awaitDrained(Duration.ofMillis(10))).isTrue();
    }

    @Test
    @DisplayName("ack 안 된 체결이 남아 있으면 제한 시간까지 기다린 뒤 false")
    void pendingRemains() {
        givenStream("5-0");
        givenGroup("5-0", 2L);

        assertThat(waiter.awaitDrained(Duration.ofMillis(10))).isFalse();
    }

    @Test
    @DisplayName("아직 전달되지 않은 체결이 있으면 false")
    void notDeliveredYet() {
        givenStream("6-0");
        givenGroup("5-0", 0L);

        assertThat(waiter.awaitDrained(Duration.ofMillis(10))).isFalse();
    }

    @Test
    @DisplayName("스트림 조회가 실패하면(스트림 없음 등) 기다리지 않는다")
    void streamMissing() {
        given(streamOps.info(STREAM)).willThrow(new IllegalStateException("no such key"));

        assertThat(waiter.awaitDrained(Duration.ofSeconds(5))).isTrue();
    }
}
