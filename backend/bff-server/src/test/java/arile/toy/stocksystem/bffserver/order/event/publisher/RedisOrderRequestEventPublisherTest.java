package arile.toy.stocksystem.bffserver.order.event.publisher;

import arile.toy.stocksystem.bffserver.leverage.dto.LeverageRatio;
import arile.toy.stocksystem.bffserver.order.dto.OrderExecutionType;
import arile.toy.stocksystem.bffserver.order.dto.OrderType;
import arile.toy.stocksystem.bffserver.order.event.OrderRequestEvent;
import arile.toy.stocksystem.bffserver.sharding.RedisOrderStreamShardResolver;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.StreamOperations;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class RedisOrderRequestEventPublisherTest {

    @Test
    @DisplayName("종목코드로 샤드 스트림을 정하고, 주문 정보를 문자열 필드로 담아 발행한다")
    @SuppressWarnings({"unchecked", "rawtypes"})
    void publishOrder() {
        RedisTemplate<String, Object> redisTemplate = mock(RedisTemplate.class);
        StreamOperations<String, Object, Object> streamOps = mock(StreamOperations.class);
        doReturn(streamOps).when(redisTemplate).opsForStream();
        RedisOrderStreamShardResolver shardResolver = mock(RedisOrderStreamShardResolver.class);
        given(shardResolver.resolveStreamKey("005930")).willReturn("order-events-A");
        given(streamOps.add(any(MapRecord.class))).willReturn(RecordId.of("1-0"));

        new RedisOrderRequestEventPublisher(redisTemplate, shardResolver).publishOrder(new OrderRequestEvent(
                "user1", "005930", OrderType.BUY, 70_000, 10, LeverageRatio.X2, OrderExecutionType.LIMIT));

        ArgumentCaptor<MapRecord> captor = ArgumentCaptor.forClass(MapRecord.class);
        verify(streamOps).add(captor.capture());
        assertThat(captor.getValue().getStream()).isEqualTo("order-events-A");
        assertThat((Map<Object, Object>) captor.getValue().getValue()).containsExactlyInAnyOrderEntriesOf(Map.of(
                "type", "ORDER_CREATED",
                "username", "user1",
                "stockCode", "005930",
                "orderType", "BUY",
                "orderPrice", "70000",
                "orderQuantity", "10",
                "leverageRatio", "X2",
                "orderExecutionType", "LIMIT"));
    }

    @Test
    @DisplayName("요청 ID 가 있으면 clientOrderId 필드로 함께 싣는다")
    @SuppressWarnings({"unchecked", "rawtypes"})
    void publishOrderWithClientOrderId() {
        RedisTemplate<String, Object> redisTemplate = mock(RedisTemplate.class);
        StreamOperations<String, Object, Object> streamOps = mock(StreamOperations.class);
        doReturn(streamOps).when(redisTemplate).opsForStream();
        RedisOrderStreamShardResolver shardResolver = mock(RedisOrderStreamShardResolver.class);
        given(shardResolver.resolveStreamKey("005930")).willReturn("order-events-A");
        given(streamOps.add(any(MapRecord.class))).willReturn(RecordId.of("1-0"));

        new RedisOrderRequestEventPublisher(redisTemplate, shardResolver).publishOrder(new OrderRequestEvent(
                "user1", "005930", OrderType.BUY, 70_000, 10, LeverageRatio.X2, OrderExecutionType.LIMIT, "c-1"));

        ArgumentCaptor<MapRecord> captor = ArgumentCaptor.forClass(MapRecord.class);
        verify(streamOps).add(captor.capture());
        assertThat((Map<Object, Object>) captor.getValue().getValue()).containsEntry("clientOrderId", "c-1");
    }
}
