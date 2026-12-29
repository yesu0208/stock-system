package arile.toy.stocksystem.stockserver.order.service;

import arile.toy.stocksystem.stockserver.order.dto.LeverageRatio;
import arile.toy.stocksystem.stockserver.order.dto.OrderDto;
import arile.toy.stocksystem.stockserver.order.dto.OrderExecutionType;
import arile.toy.stocksystem.stockserver.order.dto.OrderOrigin;
import arile.toy.stocksystem.stockserver.order.dto.OrderQueueRegistry;
import arile.toy.stocksystem.stockserver.order.dto.OrderStatus;
import arile.toy.stocksystem.stockserver.order.dto.OrderType;
import arile.toy.stocksystem.stockserver.order.event.QueuePositionEvent;
import arile.toy.stocksystem.stockserver.order.event.publisher.QueuePositionEventPublisher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * 실제 주문장(OrderQueueRegistry)으로 확인 — 표시 → flush 에서 바뀐 주문에게만 발행
 */
class QueuePositionBroadcastServiceTest {

    private static final Instant T0 = Instant.parse("2026-09-24T00:00:00Z");

    private OrderQueueRegistry orderQueueRegistry;
    private QueuePositionEventPublisher queuePositionEventPublisher;
    private QueuePositionBroadcastService service;

    @BeforeEach
    void setUp() {
        orderQueueRegistry = new OrderQueueRegistry();
        queuePositionEventPublisher = mock(QueuePositionEventPublisher.class);
        service = new QueuePositionBroadcastService(orderQueueRegistry, queuePositionEventPublisher);
        service.clock = clock;
    }

    /** 테스트에서 시간을 직접 움직이는 시계 */
    private final MutableClock clock = new MutableClock(T0);

    static final class MutableClock extends Clock {
        private Instant now;
        MutableClock(Instant now) { this.now = now; }
        void advance(Duration d) { now = now.plus(d); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    /** 주문 수량은 100으로 고정하고 남은 수량만 바꿔, 계산이 남은 수량 기준인지 확인 (같은 가격, 접수 순서 = 주문번호) */
    private static OrderDto order(long orderId, String username, int remainingQuantity) {
        return new OrderDto(orderId, username, "005930", OrderType.BUY, LeverageRatio.SPOT,
                70_000, 100, remainingQuantity, OrderStatus.PARTIAL, T0.plusSeconds(orderId),
                OrderExecutionType.LIMIT, OrderOrigin.MANUAL, null);
    }

    private void givenBook() {
        orderQueueRegistry.orderEnqueue(order(1, "userA", 100));
        orderQueueRegistry.orderEnqueue(order(2, "userB", 50));
        orderQueueRegistry.orderEnqueue(order(3, "userC", 30));
    }

    @Test
    @DisplayName("broadcast 는 표시만 하고, flush 에서 우선순위대로 각 주문의 주인에게 앞선 잔량 합을 보낸다")
    void flush_publishesQuantityAhead() {
        givenBook();

        service.broadcast("005930", OrderType.BUY);
        verifyNoInteractions(queuePositionEventPublisher);   // 바로 계산하지 않음

        service.flush();

        ArgumentCaptor<QueuePositionEvent> events = ArgumentCaptor.forClass(QueuePositionEvent.class);
        verify(queuePositionEventPublisher, times(3)).publish(events.capture());
        assertThat(events.getAllValues())
                .extracting(QueuePositionEvent::orderId, QueuePositionEvent::username,
                        QueuePositionEvent::stockCode, QueuePositionEvent::quantityAhead)
                .containsExactly(
                        tuple(1L, "userA", "005930", 0L),
                        tuple(2L, "userB", "005930", 100L),
                        tuple(3L, "userC", "005930", 150L));
    }

    @Test
    @DisplayName("여러 번 표시돼도 flush 한 번에 한 번만 계산하고, 순번이 그대로인 주문에게는 다시 보내지 않는다")
    void coalescesAndSendsOnlyChanged() {
        givenBook();
        service.broadcast("005930", OrderType.BUY);
        service.broadcast("005930", OrderType.BUY);
        service.flush();
        clearInvocations(queuePositionEventPublisher);

        // 맨 앞 주문이 전량 체결되어 빠짐 → 2·3번만 순번이 바뀜
        orderQueueRegistry.orderCancel(1L, "005930");
        service.broadcast("005930", OrderType.BUY);
        service.flush();

        ArgumentCaptor<QueuePositionEvent> events = ArgumentCaptor.forClass(QueuePositionEvent.class);
        verify(queuePositionEventPublisher, times(2)).publish(events.capture());
        assertThat(events.getAllValues())
                .extracting(QueuePositionEvent::orderId, QueuePositionEvent::quantityAhead)
                .containsExactly(tuple(2L, 0L), tuple(3L, 50L));

        // 변화 없이 다시 표시 → 아무것도 보내지 않음
        clearInvocations(queuePositionEventPublisher);
        service.broadcast("005930", OrderType.BUY);
        service.flush();
        verifyNoInteractions(queuePositionEventPublisher);
    }

    @Test
    @DisplayName("표시되지 않은 종목·방향은 flush 해도 계산하지 않는다")
    void notDirty_noPublish() {
        givenBook();

        service.flush();

        verifyNoInteractions(queuePositionEventPublisher);
    }

    @Test
    @DisplayName("한 주문의 발행이 실패해도 예외를 던지지 않고 뒤 주문들에게 계속 보내며, 실패한 주문은 다음 flush 에서 다시 보낸다")
    void publishFails_continuesAndRetries() {
        givenBook();
        willThrow(new RuntimeException("redis down"))
                .given(queuePositionEventPublisher).publish(argThat(e -> e.orderId().equals(2L)));

        service.broadcast("005930", OrderType.BUY);
        assertThatCode(service::flush).doesNotThrowAnyException();

        verify(queuePositionEventPublisher).publish(argThat(e -> e.orderId().equals(3L) && e.quantityAhead() == 150L));

        // 다음 flush: 실패했던 2번만 다시 시도 (표시하지 않아도)
        clearInvocations(queuePositionEventPublisher);
        service.flush();
        verify(queuePositionEventPublisher).publish(argThat(e -> e.orderId().equals(2L) && e.quantityAhead() == 100L));
        verify(queuePositionEventPublisher, never()).publish(argThat(e -> e.orderId().equals(3L)));
    }

    @Test
    @DisplayName("대기 중인 주문이 없으면 아무것도 보내지 않는다")
    void emptyQueue() {
        service.broadcast("005930", OrderType.SELL);
        service.flush();

        verifyNoInteractions(queuePositionEventPublisher);
    }

    @Test
    @DisplayName("새 주문은 본인 순번을 바로 보내고(같은 가격 앞선 잔량 합), 뒤 주문들은 flush 에서 바뀐 경우에만 보낸다")
    void broadcastFrom_publishesNewOrderImmediately() {
        givenBook();

        service.broadcastFrom("005930", OrderType.BUY, 3L);

        verify(queuePositionEventPublisher).publish(argThat(e -> e.orderId().equals(3L) && e.quantityAhead() == 150L));
        verify(queuePositionEventPublisher, times(1)).publish(any());

        // flush: 1·2번은 처음 보내고, 3번은 이미 같은 값을 보냈으므로 다시 보내지 않음
        clearInvocations(queuePositionEventPublisher);
        service.flush();
        verify(queuePositionEventPublisher, times(2)).publish(any());
        verify(queuePositionEventPublisher, never()).publish(argThat(e -> e.orderId().equals(3L)));
    }

    @Test
    @DisplayName("새 주문이 주문장에 없으면(즉시 체결 등) 본인 발행은 생략한다")
    void broadcastFrom_orderNotInQueue() {
        orderQueueRegistry.orderEnqueue(order(1, "userA", 100));

        service.broadcastFrom("005930", OrderType.BUY, 99L);

        verifyNoInteractions(queuePositionEventPublisher);
    }

    @Test
    @DisplayName("정리(sweep) 뒤 flush 는 주문장에서 빠진 주문의 발행 기록을 지운다 (다시 들어오면 새로 보냄)")
    void sweep_clearsStaleRecords() {
        orderQueueRegistry.orderEnqueue(order(1, "userA", 100));
        service.broadcast("005930", OrderType.BUY);
        service.flush();
        orderQueueRegistry.orderCancel(1L, "005930");   // 체결·취소 알림 없이 빠짐 (장 마감 정리 등)

        service.sweep();
        service.flush();

        clearInvocations(queuePositionEventPublisher);
        orderQueueRegistry.orderEnqueue(order(1, "userA", 100));
        service.broadcast("005930", OrderType.BUY);
        service.flush();
        verify(queuePositionEventPublisher).publish(argThat(e -> e.orderId().equals(1L) && e.quantityAhead() == 0L));
    }
    @Test
    @DisplayName("30초가 지나면 순번이 그대로인 주문에게도 다시 보낸다 (새로 접속한 화면이 순번을 받도록)")
    void fullRefreshAfterInterval() {
        givenBook();
        service.broadcast("005930", OrderType.BUY);
        service.flush();
        clearInvocations(queuePositionEventPublisher);

        clock.advance(Duration.ofSeconds(10));
        service.sweep();
        service.flush();
        verifyNoInteractions(queuePositionEventPublisher);   // 30초 전 → 바뀐 것만 (없음)

        clock.advance(Duration.ofSeconds(20));
        service.sweep();
        service.flush();
        verify(queuePositionEventPublisher, times(3)).publish(any());   // 30초 → 전원에게 다시
    }
}
