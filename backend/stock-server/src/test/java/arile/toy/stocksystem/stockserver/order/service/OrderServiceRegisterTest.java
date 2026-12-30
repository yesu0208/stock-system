package arile.toy.stocksystem.stockserver.order.service;

import arile.toy.stocksystem.stockserver.order.dto.*;
import arile.toy.stocksystem.stockserver.order.entity.OrderEntity;
import arile.toy.stocksystem.stockserver.order.event.StockServerOrderRequestEvent;
import arile.toy.stocksystem.stockserver.order.event.publisher.OrderResponseEventPublisher;
import arile.toy.stocksystem.stockserver.order.repository.OrderRepository;
import arile.toy.stocksystem.stockserver.order.repository.StockServerOrderResponseRepository;
import arile.toy.stocksystem.stockserver.useraccount.client.AccountApiClient;
import arile.toy.stocksystem.stockserver.useraccount.outbox.AccountCommandRecorder;
import arile.toy.stocksystem.stockserver.order.validation.PreTradeCheckService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.*;

@DisplayName("[Service] 주문 등록 테스트")
@ExtendWith(MockitoExtension.class)
class OrderServiceRegisterTest {

    private static final String USERNAME = "user";
    private static final String STOCK_CODE = "005930";
    private static final int PRICE = 70_000;
    private static final int QUANTITY = 10;
    // 주문금액 700,000 → 수수료 105
    private static final long FEE = 105L;

    @InjectMocks private OrderService sut;

    @Mock private OrderRepository orderRepository;
    @Mock private OrderQueueRegistry orderQueueRegistry;
    @Mock private OrderResponseEventPublisher orderResponseEventPublisher;
    @Mock private StockServerOrderResponseRepository stockServerOrderResponseRepository;
    @Mock private AccountApiClient accountApiClient;
    @Mock private AccountCommandRecorder accountCommandRecorder;   // 등록 실패 시 예약 무효화 기록
    @Mock private QueuePositionBroadcastService queuePositionBroadcastService;
    @Spy private ReserveAmountCalculator reserveAmountCalculator = new ReserveAmountCalculator();
    @Mock private PreTradeCheckService preTradeCheckService;

    /** 기본은 통과 (가격 그대로) — 점검 자체는 PreTradeCheckServiceTest 에서 */
    @BeforeEach
    void passPreTradeCheck() {
        Mockito.lenient().when(preTradeCheckService.check(any(), any(), any(), any(), any()))
                .thenAnswer(inv -> new PreTradeCheckService.Result(null, inv.getArgument(3)));
    }

    @DisplayName("사전 점검에서 거절되면 예약·저장 없이 그 사유로 거절을 발행한다")
    @Test
    void givenPreTradeRejected_whenRegistering_thenPublishesReason() {
        var request = request(OrderType.BUY, LeverageRatio.SPOT);
        given(preTradeCheckService.check(any(), any(), any(), any(), any()))
                .willReturn(new PreTradeCheckService.Result(OrderErrorCode.PRICE_OUT_OF_RANGE, null));

        assertThat(sut.registerOrder(request, false)).isNull();

        then(orderResponseEventPublisher).should().publishError(any(), eq(OrderErrorCode.PRICE_OUT_OF_RANGE));
        then(accountApiClient).shouldHaveNoInteractions();
        then(orderRepository).should(never()).save(any());
    }

    @DisplayName("사전 점검이 가격을 바꾸면(시장가 → 상한가) 그 가격으로 예약·저장한다")
    @Test
    void givenMarketPriceResolved_whenRegistering_thenUsesResolvedPrice() {
        var request = request(OrderType.BUY, LeverageRatio.SPOT);
        given(preTradeCheckService.check(any(), any(), any(), any(), any()))
                .willReturn(new PreTradeCheckService.Result(null, 91_000));
        // 91,000 × 10 = 910,000, 수수료 136 (0.015%, 원 단위 내림 기준은 ReserveAmountCalculator)
        given(accountApiClient.reserveCash(eq(USERNAME), ArgumentMatchers.longThat(a -> a > 910_000L), anyString()))
                .willReturn(true);
        givenSaveAssignsId();

        OrderEntity result = sut.registerOrder(request, false);

        assertThat(result.getOrderPrice()).isEqualTo(91_000);
    }

    @DisplayName("현물 매수 주문이면 주문금액+수수료를 예약하고, 저장·대기열 등록·응답 발행을 한다")
    @Test
    void givenSpotBuy_whenRegistering_thenReservesCashAndSavesOrder() {
        // Given
        var request = request(OrderType.BUY, LeverageRatio.SPOT);
        given(accountApiClient.reserveCash(eq(USERNAME), eq(700_000L + FEE), anyString())).willReturn(true);
        givenSaveAssignsId();

        // When
        OrderEntity result = sut.registerOrder(request, false);

        // Then
        assertThat(result.getOrderId()).isEqualTo(1L);
        assertThat(result.getOrderStatus()).isEqualTo(OrderStatus.OPEN);
        assertThat(result.getRemainingQuantity()).isEqualTo(QUANTITY);
        assertThat(result.getRemainingReservedFee()).isEqualTo(FEE);
        assertThat(result.getRemainingReservedMargin()).isNull();

        ArgumentCaptor<OrderDto> dtoCaptor = ArgumentCaptor.forClass(OrderDto.class);
        then(orderQueueRegistry).should().orderEnqueue(dtoCaptor.capture());
        assertThat(dtoCaptor.getValue().orderId()).isEqualTo(1L);

        then(queuePositionBroadcastService).should().broadcastFrom(STOCK_CODE, OrderType.BUY, 1L);
        then(stockServerOrderResponseRepository).should().save(any(StockServerOrderResponseMessage.class));
        then(orderResponseEventPublisher).should().publish(any(StockServerOrderResponseMessage.class));
        then(orderResponseEventPublisher).should(never()).publishError(any(), any());
    }

    @DisplayName("주문 등록에 성공하면 저장·대기열 등록·응답 저장·응답 발행 단계별 처리 시간을 기록한다")
    @Test
    void givenSpotBuy_whenRegistering_thenRecordsStepTimers() {
        // Given
        var registry = new SimpleMeterRegistry();
        sut.setMeterRegistry(registry);
        var request = request(OrderType.BUY, LeverageRatio.SPOT);
        given(accountApiClient.reserveCash(eq(USERNAME), eq(700_000L + FEE), anyString())).willReturn(true);
        givenSaveAssignsId();

        // When
        sut.registerOrder(request, false);

        // Then
        for (String step : new String[]{"save", "enqueue", "response_save", "publish"}) {
            assertThat(registry.get("order.register.step").tag("step", step).timer().count()).isEqualTo(1);
        }
    }

    @DisplayName("레버리지 매수 주문이면 증거금+수수료만 예약하고, 증거금을 주문에 저장한다")
    @Test
    void givenLeverageBuy_whenRegistering_thenReservesMarginPlusFee() {
        // Given: X2 → 증거금 350,000
        var request = request(OrderType.BUY, LeverageRatio.X2);
        given(accountApiClient.reserveCash(eq(USERNAME), eq(350_000L + FEE), anyString())).willReturn(true);
        givenSaveAssignsId();

        // When
        OrderEntity result = sut.registerOrder(request, false);

        // Then
        assertThat(result.getRemainingReservedFee()).isEqualTo(FEE);
        assertThat(result.getRemainingReservedMargin()).isEqualTo(350_000L);
    }

    @DisplayName("레버리지 비율이 없으면 현물로 처리한다")
    @Test
    void givenNullLeverage_whenRegistering_thenTreatsAsSpot() {
        // Given
        var request = request(OrderType.BUY, null);
        given(accountApiClient.reserveCash(eq(USERNAME), eq(700_000L + FEE), anyString())).willReturn(true);
        givenSaveAssignsId();

        // When
        OrderEntity result = sut.registerOrder(request, false);

        // Then
        assertThat(result.getLeverageRatio()).isEqualTo(LeverageRatio.SPOT);
        assertThat(result.getRemainingReservedMargin()).isNull();
    }

    @DisplayName("매수 현금 예약에 실패하면 잔고 부족 에러를 발행하고 주문을 저장하지 않는다")
    @Test
    void givenReserveCashFails_whenRegistering_thenPublishesInsufficientBalance() {
        // Given
        var request = request(OrderType.BUY, LeverageRatio.SPOT);
        given(accountApiClient.reserveCash(eq(USERNAME), eq(700_000L + FEE), anyString())).willReturn(false);

        // When
        OrderEntity result = sut.registerOrder(request, false);

        // Then
        assertThat(result).isNull();
        then(orderResponseEventPublisher).should().publishError(request, OrderErrorCode.INSUFFICIENT_BALANCE);
        then(orderRepository).shouldHaveNoInteractions();
        then(orderQueueRegistry).shouldHaveNoInteractions();
    }

    @DisplayName("현물 매도 주문이면 보유 주식을 예약하고, 수수료·증거금은 저장하지 않는다")
    @Test
    void givenSpotSell_whenRegistering_thenReservesStock() {
        // Given
        var request = request(OrderType.SELL, LeverageRatio.SPOT);
        given(accountApiClient.reserveStock(eq(USERNAME), eq(STOCK_CODE), eq(LeverageRatio.SPOT), eq(QUANTITY), anyString())).willReturn(true);
        givenSaveAssignsId();

        // When
        OrderEntity result = sut.registerOrder(request, false);

        // Then
        assertThat(result.getRemainingReservedFee()).isNull();
        assertThat(result.getRemainingReservedMargin()).isNull();
        then(accountApiClient).should(never()).reserveCash(any(), anyLong(), any());
        then(queuePositionBroadcastService).should().broadcastFrom(STOCK_CODE, OrderType.SELL, 1L);
    }

    @DisplayName("레버리지 매도 주문이면 레버리지 포지션 수량을 예약한다")
    @Test
    void givenLeverageSell_whenRegistering_thenReservesLeverageStock() {
        // Given
        var request = request(OrderType.SELL, LeverageRatio.X2);
        given(accountApiClient.reserveStock(eq(USERNAME), eq(STOCK_CODE), eq(LeverageRatio.X2), eq(QUANTITY), anyString())).willReturn(true);
        givenSaveAssignsId();

        // When
        sut.registerOrder(request, false);

        // Then
        then(accountApiClient).should(never()).reserveStock(any(), any(), eq(LeverageRatio.SPOT), anyInt(), any());
    }

    @DisplayName("매도 주식 예약에 실패하면 보유 주식 부족 에러를 발행하고 주문을 저장하지 않는다")
    @Test
    void givenReserveStockFails_whenRegistering_thenPublishesInsufficientStock() {
        // Given
        var request = request(OrderType.SELL, LeverageRatio.SPOT);
        given(accountApiClient.reserveStock(eq(USERNAME), eq(STOCK_CODE), eq(LeverageRatio.SPOT), eq(QUANTITY), anyString())).willReturn(false);

        // When
        OrderEntity result = sut.registerOrder(request, false);

        // Then
        assertThat(result).isNull();
        then(orderResponseEventPublisher).should().publishError(request, OrderErrorCode.INSUFFICIENT_STOCK);
        then(orderRepository).shouldHaveNoInteractions();
    }

    @DisplayName("자동주문에서 발생한 주문은 이미 예약이 끝났으므로 계좌 예약을 다시 하지 않는다")
    @Test
    void givenFromAutoOrder_whenRegistering_thenSkipsReservation() {
        // Given
        var request = request(OrderType.BUY, LeverageRatio.SPOT);
        givenSaveAssignsId();

        // When
        OrderEntity result = sut.registerOrder(request, true);

        // Then
        assertThat(result.getRemainingReservedFee()).isEqualTo(FEE);
        then(accountApiClient).shouldHaveNoInteractions();
        then(orderResponseEventPublisher).should().publish(any(StockServerOrderResponseMessage.class));
    }

    @DisplayName("대기열 등록에 실패하면 주문을 취소 상태로 저장하고, 현금 예약을 무효화하고, 내부 에러를 발행한 뒤 예외를 다시 던진다")
    @Test
    void givenBuyAndEnqueueFails_whenRegistering_thenCancelsOrderRefundsCashAndRethrows() {
        // Given
        var request = request(OrderType.BUY, LeverageRatio.SPOT);
        given(accountApiClient.reserveCash(eq(USERNAME), eq(700_000L + FEE), anyString())).willReturn(true);
        givenSaveAssignsId();
        willThrow(new IllegalStateException("queue error")).given(orderQueueRegistry).orderEnqueue(any());

        // When & Then
        assertThatThrownBy(() -> sut.registerOrder(request, false))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("queue error");

        ArgumentCaptor<OrderEntity> entityCaptor = ArgumentCaptor.forClass(OrderEntity.class);
        then(orderRepository).should(times(2)).save(entityCaptor.capture());
        assertThat(entityCaptor.getValue().getOrderStatus()).isEqualTo(OrderStatus.CANCELED);

        then(orderQueueRegistry).should().orderCancel(1L, STOCK_CODE);
        then(accountCommandRecorder).should().recordVoidCash(anyString(), eq(USERNAME), eq(700_000L + FEE), any());
        then(orderResponseEventPublisher).should().publishError(request, OrderErrorCode.INTERNAL_ERROR);
        then(orderResponseEventPublisher).should(never()).publish(any());
        then(stockServerOrderResponseRepository).shouldHaveNoInteractions();
    }

    @DisplayName("대기열 등록 후 브로드캐스트에 실패하면 대기열에서 주문을 제거하고 취소 상태로 저장한다")
    @Test
    void givenBroadcastFails_whenRegistering_thenRemovesFromQueueAndCancels() {
        // Given
        var request = request(OrderType.BUY, LeverageRatio.SPOT);
        given(accountApiClient.reserveCash(eq(USERNAME), eq(700_000L + FEE), anyString())).willReturn(true);
        givenSaveAssignsId();
        willThrow(new IllegalStateException("broadcast error"))
                .given(queuePositionBroadcastService).broadcastFrom(STOCK_CODE, OrderType.BUY, 1L);

        // When & Then
        assertThatThrownBy(() -> sut.registerOrder(request, false))
                .isInstanceOf(IllegalStateException.class);

        then(orderQueueRegistry).should().orderEnqueue(any());
        then(orderQueueRegistry).should().orderCancel(1L, STOCK_CODE);

        ArgumentCaptor<OrderEntity> entityCaptor = ArgumentCaptor.forClass(OrderEntity.class);
        then(orderRepository).should(times(2)).save(entityCaptor.capture());
        assertThat(entityCaptor.getValue().getOrderStatus()).isEqualTo(OrderStatus.CANCELED);
        then(accountCommandRecorder).should().recordVoidCash(anyString(), eq(USERNAME), eq(700_000L + FEE), any());
    }

    @DisplayName("취소 상태 저장까지 실패해도 원래 예외에 첨부한 뒤, 환불과 에러 발행은 그대로 진행한다")
    @Test
    void givenCancelSaveFails_whenRegistering_thenAttachesSuppressedAndStillRefunds() {
        // Given
        var request = request(OrderType.BUY, LeverageRatio.SPOT);
        given(accountApiClient.reserveCash(eq(USERNAME), eq(700_000L + FEE), anyString())).willReturn(true);
        given(orderRepository.save(any(OrderEntity.class)))
                .willAnswer(invocation -> {
                    OrderEntity entity = invocation.getArgument(0);
                    entity.setOrderId(1L);
                    return entity;
                })
                .willThrow(new IllegalStateException("cancel save error"));
        willThrow(new IllegalStateException("queue error")).given(orderQueueRegistry).orderEnqueue(any());

        // When & Then
        assertThatThrownBy(() -> sut.registerOrder(request, false))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("queue error")
                .satisfies(e -> assertThat(e.getSuppressed())
                        .singleElement()
                        .extracting(Throwable::getMessage)
                        .isEqualTo("cancel save error"));

        then(accountCommandRecorder).should().recordVoidCash(anyString(), eq(USERNAME), eq(700_000L + FEE), any());
        then(orderResponseEventPublisher).should().publishError(request, OrderErrorCode.INTERNAL_ERROR);
    }

    @DisplayName("현물 매도 주문 저장 자체가 실패하면 취소 처리 없이 예약한 주식만 무효화(되돌림)한다")
    @Test
    void givenSpotSellAndSaveFails_whenRegistering_thenRefundsStockWithoutCancel() {
        // Given
        var request = request(OrderType.SELL, LeverageRatio.SPOT);
        given(accountApiClient.reserveStock(eq(USERNAME), eq(STOCK_CODE), eq(LeverageRatio.SPOT), eq(QUANTITY), anyString())).willReturn(true);
        given(orderRepository.save(any(OrderEntity.class))).willThrow(new IllegalStateException("db error"));

        // When & Then
        assertThatThrownBy(() -> sut.registerOrder(request, false))
                .isInstanceOf(IllegalStateException.class);

        then(orderRepository).should(times(1)).save(any(OrderEntity.class));
        then(orderQueueRegistry).shouldHaveNoInteractions();
        then(accountCommandRecorder).should().recordVoidStock(anyString(), eq(USERNAME), eq(STOCK_CODE), eq(LeverageRatio.SPOT), eq(QUANTITY), any());
        then(orderResponseEventPublisher).should().publishError(request, OrderErrorCode.INTERNAL_ERROR);
    }

    @DisplayName("레버리지 매도 주문 저장 중 예외가 나면 예약한 레버리지 포지션 수량을 무효화한다")
    @Test
    void givenLeverageSellAndSaveFails_whenRegistering_thenRefundsLeverageStock() {
        // Given
        var request = request(OrderType.SELL, LeverageRatio.X2);
        given(accountApiClient.reserveStock(eq(USERNAME), eq(STOCK_CODE), eq(LeverageRatio.X2), eq(QUANTITY), anyString())).willReturn(true);
        given(orderRepository.save(any(OrderEntity.class))).willThrow(new IllegalStateException("db error"));

        // When & Then
        assertThatThrownBy(() -> sut.registerOrder(request, false))
                .isInstanceOf(IllegalStateException.class);

        then(accountCommandRecorder).should().recordVoidStock(anyString(), eq(USERNAME), eq(STOCK_CODE), eq(LeverageRatio.X2), eq(QUANTITY), any());
    }

    @DisplayName("자동주문에서 발생한 주문은 예외가 나도 환불하지 않고 내부 에러만 발행한다")
    @Test
    void givenFromAutoOrderAndSaveFails_whenRegistering_thenDoesNotRefund() {
        // Given
        var request = request(OrderType.BUY, LeverageRatio.SPOT);
        given(orderRepository.save(any(OrderEntity.class))).willThrow(new IllegalStateException("db error"));

        // When & Then
        assertThatThrownBy(() -> sut.registerOrder(request, true))
                .isInstanceOf(IllegalStateException.class);

        then(accountApiClient).shouldHaveNoInteractions();
        then(accountCommandRecorder).shouldHaveNoInteractions();
        then(orderResponseEventPublisher).should().publishError(request, OrderErrorCode.INTERNAL_ERROR);
    }

    @DisplayName("등록 후 Redis 응답 저장이 실패해도 예외 없이 주문을 반환하고 응답을 발행한다 (재시도로 인한 중복 등록 방지)")
    @Test
    void givenResponseSaveFails_whenRegistering_thenStillReturnsOrder() {
        var request = request(OrderType.BUY, LeverageRatio.SPOT);
        given(accountApiClient.reserveCash(eq(USERNAME), eq(700_000L + FEE), anyString())).willReturn(true);
        givenSaveAssignsId();
        willThrow(new IllegalStateException("redis down"))
                .given(stockServerOrderResponseRepository).save(any(StockServerOrderResponseMessage.class));

        OrderEntity result = sut.registerOrder(request, false);

        assertThat(result.getOrderId()).isEqualTo(1L);
        assertThat(result.getOrderStatus()).isEqualTo(OrderStatus.OPEN);
        then(orderResponseEventPublisher).should().publish(any(StockServerOrderResponseMessage.class));
        then(accountCommandRecorder).shouldHaveNoInteractions();
    }

    // ===== clientOrderId 멱등 =====

    @DisplayName("같은 clientOrderId 주문이 이미 있으면 새로 예약·저장하지 않고 기존 주문으로 응답한다")
    @Test
    void givenExistingClientOrderId_whenRegistering_thenRepliesExisting() {
        var request = requestWithClientOrderId(OrderType.BUY, "c-1");
        OrderEntity existing = OrderEntity.of(USERNAME, STOCK_CODE, OrderType.BUY, LeverageRatio.SPOT, PRICE, QUANTITY,
                OrderStatus.OPEN, QUANTITY, OrderExecutionType.LIMIT, OrderOrigin.MANUAL, null, FEE, null);
        existing.setOrderId(7L);
        given(orderRepository.findByUsernameAndClientOrderId(USERNAME, "c-1")).willReturn(Optional.of(existing));

        OrderEntity result = sut.registerOrder(request, false);

        assertThat(result).isSameAs(existing);
        then(accountApiClient).shouldHaveNoInteractions();
        then(orderRepository).should(never()).save(any());
        then(orderResponseEventPublisher).should().publish(any(StockServerOrderResponseMessage.class));
    }

    @DisplayName("clientOrderId 가 있으면 예약 요청 ID 를 그 값으로 고정해 재전송돼도 한 번만 예약된다")
    @Test
    void givenClientOrderId_whenRegistering_thenUsesStableReserveRequestId() {
        var request = requestWithClientOrderId(OrderType.BUY, "c-1");
        given(orderRepository.findByUsernameAndClientOrderId(USERNAME, "c-1")).willReturn(Optional.empty());
        given(accountApiClient.reserveCash(USERNAME, 700_000L + FEE, "order-reserve:user:c-1")).willReturn(true);
        givenSaveAssignsId();

        OrderEntity result = sut.registerOrder(request, false);

        assertThat(result.getClientOrderId()).isEqualTo("c-1");
        then(accountApiClient).should().reserveCash(USERNAME, 700_000L + FEE, "order-reserve:user:c-1");
    }

    @DisplayName("같은 clientOrderId 가 동시에 저장돼 유니크 충돌이 나면 예약을 되돌리지 않고 먼저 저장된 주문으로 응답한다")
    @Test
    void givenConcurrentDuplicate_whenSaving_thenRepliesExistingWithoutVoid() {
        var request = requestWithClientOrderId(OrderType.BUY, "c-1");
        OrderEntity first = OrderEntity.of(USERNAME, STOCK_CODE, OrderType.BUY, LeverageRatio.SPOT, PRICE, QUANTITY,
                OrderStatus.OPEN, QUANTITY, OrderExecutionType.LIMIT, OrderOrigin.MANUAL, null, FEE, null);
        first.setOrderId(7L);
        given(orderRepository.findByUsernameAndClientOrderId(USERNAME, "c-1"))
                .willReturn(Optional.empty(), Optional.of(first));
        given(accountApiClient.reserveCash(USERNAME, 700_000L + FEE, "order-reserve:user:c-1")).willReturn(true);
        given(orderRepository.save(any(OrderEntity.class)))
                .willThrow(new DataIntegrityViolationException("uk_orders_client_order_id"));

        OrderEntity result = sut.registerOrder(request, false);

        assertThat(result).isSameAs(first);
        then(accountCommandRecorder).shouldHaveNoInteractions();
        then(orderQueueRegistry).shouldHaveNoInteractions();
    }

    // ===== 바깥 트랜잭션 안에서의 등록 =====

    @DisplayName("바깥 트랜잭션 안이면 커밋 뒤에 대기열에 넣는다 (커밋 실패 시 유령 주문 방지)")
    @Test
    void givenOuterTransaction_whenRegistering_thenEnqueuesAfterCommit() {
        var request = request(OrderType.SELL, LeverageRatio.SPOT);
        given(accountApiClient.reserveStock(eq(USERNAME), eq(STOCK_CODE), eq(LeverageRatio.SPOT), eq(QUANTITY), anyString()))
                .willReturn(true);
        givenSaveAssignsId();
        TransactionSynchronizationManager.initSynchronization();
        try {
            sut.registerOrder(request, false);

            then(orderQueueRegistry).shouldHaveNoInteractions();
            then(orderResponseEventPublisher).shouldHaveNoInteractions();

            TransactionSynchronizationManager.getSynchronizations()
                    .forEach(TransactionSynchronization::afterCommit);

            then(orderQueueRegistry).should().orderEnqueue(any());
            then(orderResponseEventPublisher).should().publish(any(StockServerOrderResponseMessage.class));
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @DisplayName("바깥 트랜잭션이 롤백되면 이 주문을 위해 잡은 예약을 무효화하고 대기열에 넣지 않는다")
    @Test
    void givenOuterTransactionRolledBack_whenRegistering_thenVoidsReservation() {
        var request = request(OrderType.SELL, LeverageRatio.SPOT);
        given(accountApiClient.reserveStock(eq(USERNAME), eq(STOCK_CODE), eq(LeverageRatio.SPOT), eq(QUANTITY), anyString()))
                .willReturn(true);
        givenSaveAssignsId();
        TransactionSynchronizationManager.initSynchronization();
        try {
            sut.registerOrder(request, false);

            TransactionSynchronizationManager.getSynchronizations()
                    .forEach(sync -> sync.afterCompletion(
                            TransactionSynchronization.STATUS_ROLLED_BACK));

            then(orderQueueRegistry).shouldHaveNoInteractions();
            then(accountCommandRecorder).should().recordVoidStock(anyString(), eq(USERNAME), eq(STOCK_CODE),
                    eq(LeverageRatio.SPOT), eq(QUANTITY), any());
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @DisplayName("OTOCO 청산 주문의 예약 거절은 사용자에게 알리지 않는다 (OTOCO 쪽이 재시도 후 결과를 알림)")
    @Test
    void givenOtocoExitRejected_whenRegistering_thenDoesNotPublishError() {
        var request = new StockServerOrderRequestEvent(
                USERNAME, STOCK_CODE, OrderType.SELL, PRICE, QUANTITY, LeverageRatio.SPOT,
                OrderExecutionType.LIMIT, OrderOrigin.OTOCO_TAKE_PROFIT, 3L);
        given(accountApiClient.reserveStock(eq(USERNAME), eq(STOCK_CODE), eq(LeverageRatio.SPOT), eq(QUANTITY), anyString()))
                .willReturn(false);

        assertThat(sut.registerOrder(request, false)).isNull();

        then(orderResponseEventPublisher).shouldHaveNoInteractions();
    }

    // ===== helpers =====

    private StockServerOrderRequestEvent request(OrderType orderType, LeverageRatio leverageRatio) {
        return new StockServerOrderRequestEvent(
                USERNAME, STOCK_CODE, orderType, PRICE, QUANTITY, leverageRatio,
                OrderExecutionType.LIMIT, OrderOrigin.MANUAL, null);
    }

    private StockServerOrderRequestEvent requestWithClientOrderId(OrderType orderType, String clientOrderId) {
        return new StockServerOrderRequestEvent(
                USERNAME, STOCK_CODE, orderType, PRICE, QUANTITY, LeverageRatio.SPOT,
                OrderExecutionType.LIMIT, OrderOrigin.MANUAL, null, clientOrderId);
    }

    private void givenSaveAssignsId() {
        given(orderRepository.save(any(OrderEntity.class))).willAnswer(invocation -> {
            OrderEntity entity = invocation.getArgument(0);
            entity.setOrderId(1L);
            return entity;
        });
    }
}
