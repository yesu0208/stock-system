package arile.toy.stocksystem.stockserver.otoco.service;

import arile.toy.stocksystem.stockserver.order.dto.OrderType;
import arile.toy.stocksystem.stockserver.order.entity.OrderEntity;
import arile.toy.stocksystem.stockserver.order.service.OrderService;
import arile.toy.stocksystem.stockserver.otoco.OtocoFixtures;
import arile.toy.stocksystem.stockserver.otoco.dto.OtocoLeg;
import arile.toy.stocksystem.stockserver.otoco.dto.OtocoResultCode;
import arile.toy.stocksystem.stockserver.otoco.dto.OtocoStatus;
import arile.toy.stocksystem.stockserver.otoco.entity.OtocoEntity;
import arile.toy.stocksystem.stockserver.otoco.event.publisher.OtocoResponseEventPublisher;
import arile.toy.stocksystem.stockserver.otoco.repository.OtocoRepository;
import arile.toy.stocksystem.stockserver.otoco.repository.StockServerOtocoResponseRepository;
import arile.toy.stocksystem.stockserver.otoco.exception.OtocoExitRetryException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;
import java.time.ZoneOffset;
import java.time.Instant;
import java.time.Clock;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.BDDMockito.*;

@DisplayName("[Service] OTOCO 청산 발동·주문 등록 테스트")
@ExtendWith(MockitoExtension.class)
class OtocoExitTransactionalServiceTest {

    @InjectMocks private OtocoExitTransactionalService sut;

    @Mock private OtocoRepository otocoRepository;
    @Mock private OrderService orderService;
    @Mock private StockServerOtocoResponseRepository stockServerOtocoResponseRepository;
    @Mock private OtocoResponseEventPublisher otocoResponseEventPublisher;

    @DisplayName("WAITING_EXIT가 아니면 아무것도 하지 않는다")
    @Test
    void givenNotWaitingExit_whenTriggering_thenNothing() {
        givenEntity(OtocoStatus.COMPLETED);

        sut.triggerExit(OtocoFixtures.dto(OtocoStatus.WAITING_EXIT), OtocoLeg.TAKE_PROFIT);

        then(orderService).shouldHaveNoInteractions();
    }

    @DisplayName("익절은 익절가, 손절은 손절가로 일반 매도 주문을 등록해 주식을 예약하고 COMPLETED로 저장한다")
    @Test
    void givenWaitingExit_whenTriggering_thenRegistersSellWithReservation() {
        OtocoEntity entity = givenEntity(OtocoStatus.WAITING_EXIT);
        given(orderService.registerOrder(any(), eq(false))).willReturn(mock(OrderEntity.class));

        sut.triggerExit(OtocoFixtures.dto(OtocoStatus.WAITING_EXIT), OtocoLeg.TAKE_PROFIT);

        then(orderService).should().registerOrder(argThat(e ->
                e.orderType() == OrderType.SELL && e.orderPrice() == 73_500 && e.orderQuantity() == 10), eq(false));
        assertThat(entity.getOtocoStatus()).isEqualTo(OtocoStatus.COMPLETED);
        assertThat(entity.getCompletedLeg()).isEqualTo(OtocoLeg.TAKE_PROFIT);
        then(otocoRepository).should().save(entity);
        then(stockServerOtocoResponseRepository).should().delete("user", 1L);
        then(otocoResponseEventPublisher).should().publishExitTriggered(any(), eq(OtocoLeg.TAKE_PROFIT));
    }

    @DisplayName("트랜잭션 안에서는 응답 삭제·청산 발동 알림을 커밋된 뒤에만 한다")
    @Test
    void givenTransaction_whenTriggering_thenNotifiesOnlyAfterCommit() {
        givenEntity(OtocoStatus.WAITING_EXIT);
        given(orderService.registerOrder(any(), eq(false))).willReturn(mock(OrderEntity.class));
        TransactionSynchronizationManager.initSynchronization();
        try {
            sut.triggerExit(OtocoFixtures.dto(OtocoStatus.WAITING_EXIT), OtocoLeg.TAKE_PROFIT);

            then(stockServerOtocoResponseRepository).shouldHaveNoInteractions();
            then(otocoResponseEventPublisher).shouldHaveNoInteractions();

            TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);

            then(stockServerOtocoResponseRepository).should().delete("user", 1L);
            then(otocoResponseEventPublisher).should().publishExitTriggered(any(), eq(OtocoLeg.TAKE_PROFIT));
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @DisplayName("손절은 손절가로 주문한다")
    @Test
    void givenStopLoss_whenTriggering_thenUsesSlPrice() {
        givenEntity(OtocoStatus.WAITING_EXIT);
        given(orderService.registerOrder(any(), eq(false))).willReturn(mock(OrderEntity.class));

        sut.triggerExit(OtocoFixtures.dto(OtocoStatus.WAITING_EXIT), OtocoLeg.STOP_LOSS);

        then(orderService).should().registerOrder(argThat(e -> e.orderPrice() == 67_900), eq(false));
    }

    @DisplayName("주문 등록 후 응답 삭제가 실패해도 청산 이벤트는 발행한다")
    @Test
    void givenDeleteFails_whenTriggering_thenStillPublishes() {
        givenEntity(OtocoStatus.WAITING_EXIT);
        given(orderService.registerOrder(any(), eq(false))).willReturn(mock(OrderEntity.class));
        willThrow(new IllegalStateException("redis down")).given(stockServerOtocoResponseRepository).delete("user", 1L);

        sut.triggerExit(OtocoFixtures.dto(OtocoStatus.WAITING_EXIT), OtocoLeg.STOP_LOSS);

        then(otocoResponseEventPublisher).should().publishExitTriggered(any(), eq(OtocoLeg.STOP_LOSS));
    }

    // 재시도 시간(30초)이 지나도 예약이 안 될 때만 CANCELED
    @DisplayName("주식 예약 실패가 재시도 시간 뒤에도 계속되면 CANCELED로 저장하고 청산 실패를 발행한다")
    @Test
    void givenOrderNull_whenTriggering_thenCancels() {
        OtocoEntity entity = givenEntity(OtocoStatus.WAITING_EXIT);
        willThrow(new IllegalStateException("redis down")).given(stockServerOtocoResponseRepository).delete("user", 1L);
        failOnceWithinRetryWindow(OtocoLeg.TAKE_PROFIT);

        sut.triggerExit(OtocoFixtures.dto(OtocoStatus.WAITING_EXIT), OtocoLeg.TAKE_PROFIT);

        assertThat(entity.getOtocoStatus()).isEqualTo(OtocoStatus.CANCELED);
        then(otocoRepository).should().save(entity);
        then(otocoResponseEventPublisher).should().publishExitFailed(any(), eq(OtocoResultCode.INTERNAL_ERROR));
    }

    @DisplayName("주문 등록 중 예외는 그대로 전파한다 (롤백 후 재시도)")
    @Test
    void givenOrderThrows_whenTriggering_thenPropagates() {
        OtocoEntity entity = givenEntity(OtocoStatus.WAITING_EXIT);
        given(orderService.registerOrder(any(), eq(false))).willThrow(new IllegalStateException("order error"));

        assertThatThrownBy(() -> sut.triggerExit(OtocoFixtures.dto(OtocoStatus.WAITING_EXIT), OtocoLeg.TAKE_PROFIT))
                .hasMessage("order error");

        assertThat(entity.getOtocoStatus()).isEqualTo(OtocoStatus.WAITING_EXIT);
        then(otocoResponseEventPublisher).shouldHaveNoInteractions();
    }

    @DisplayName("OTOCO가 없으면 예외를 던지고 주문을 등록하지 않는다")
    @Test
    void givenNotFound_whenTriggering_thenThrows() {
        given(otocoRepository.findByIdForUpdate(1L)).willReturn(Optional.empty());

        assertThatThrownBy(() -> sut.triggerExit(OtocoFixtures.dto(OtocoStatus.WAITING_EXIT), OtocoLeg.TAKE_PROFIT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("otoco not found");

        then(orderService).shouldHaveNoInteractions();
        then(otocoResponseEventPublisher).shouldHaveNoInteractions();
    }

    @DisplayName("주문이 끝내 등록되지 않으면 응답을 삭제하고 CANCELED로 저장한 뒤 청산 실패를 발행한다")
    @Test
    void givenOrderNull_whenTriggering_thenDeletesResponseAndCancels() {
        OtocoEntity entity = givenEntity(OtocoStatus.WAITING_EXIT);
        failOnceWithinRetryWindow(OtocoLeg.STOP_LOSS);

        sut.triggerExit(OtocoFixtures.dto(OtocoStatus.WAITING_EXIT), OtocoLeg.STOP_LOSS);

        assertThat(entity.getOtocoStatus()).isEqualTo(OtocoStatus.CANCELED);
        then(otocoRepository).should().save(entity);
        then(stockServerOtocoResponseRepository).should().delete("user", 1L);
        then(otocoResponseEventPublisher).should().publishExitFailed(any(), eq(OtocoResultCode.INTERNAL_ERROR));
        then(otocoResponseEventPublisher).should(never()).publishExitTriggered(any(), any());
    }

    // ===== 청산 예약 재시도 =====

    @DisplayName("진입 체결 반영 전이라 예약이 실패하면 WAITING_EXIT 로 두고 재시도 예외를 던진다")
    @Test
    void givenReservationNotReady_whenTriggering_thenKeepsWaitingAndRetries() {
        OtocoEntity entity = givenEntity(OtocoStatus.WAITING_EXIT);
        sut.clock = Clock.fixed(T0, ZoneOffset.UTC);

        assertThatThrownBy(() -> sut.triggerExit(OtocoFixtures.dto(OtocoStatus.WAITING_EXIT), OtocoLeg.TAKE_PROFIT))
                .isInstanceOf(OtocoExitRetryException.class);

        assertThat(entity.getOtocoStatus()).isEqualTo(OtocoStatus.WAITING_EXIT);
        then(otocoResponseEventPublisher).shouldHaveNoInteractions();
    }

    @DisplayName("직전 시도 뒤 1초가 안 지났으면 예약 요청을 다시 보내지 않는다")
    @Test
    void givenWithinRetryInterval_whenTriggering_thenSkipsReservation() {
        givenEntity(OtocoStatus.WAITING_EXIT);
        sut.clock = Clock.fixed(T0, ZoneOffset.UTC);
        assertThatThrownBy(() -> sut.triggerExit(OtocoFixtures.dto(OtocoStatus.WAITING_EXIT), OtocoLeg.TAKE_PROFIT))
                .isInstanceOf(OtocoExitRetryException.class);

        sut.clock = Clock.fixed(T0.plusMillis(500), ZoneOffset.UTC);
        assertThatThrownBy(() -> sut.triggerExit(OtocoFixtures.dto(OtocoStatus.WAITING_EXIT), OtocoLeg.TAKE_PROFIT))
                .isInstanceOf(OtocoExitRetryException.class);

        then(orderService).should(times(1)).registerOrder(any(), eq(false));
    }

    @DisplayName("재시도 중 예약이 되면 정상적으로 청산 주문을 낸다")
    @Test
    void givenReservationBecomesReady_whenRetrying_thenCompletes() {
        OtocoEntity entity = givenEntity(OtocoStatus.WAITING_EXIT);
        sut.clock = Clock.fixed(T0, ZoneOffset.UTC);
        assertThatThrownBy(() -> sut.triggerExit(OtocoFixtures.dto(OtocoStatus.WAITING_EXIT), OtocoLeg.TAKE_PROFIT))
                .isInstanceOf(OtocoExitRetryException.class);

        OrderEntity exitOrder = org.mockito.Mockito.mock(OrderEntity.class);
        given(orderService.registerOrder(any(), eq(false))).willReturn(exitOrder);
        sut.clock = Clock.fixed(T0.plusSeconds(2), ZoneOffset.UTC);

        sut.triggerExit(OtocoFixtures.dto(OtocoStatus.WAITING_EXIT), OtocoLeg.TAKE_PROFIT);

        assertThat(entity.getOtocoStatus()).isNotEqualTo(OtocoStatus.CANCELED);
        then(otocoResponseEventPublisher).should().publishExitTriggered(any(), eq(OtocoLeg.TAKE_PROFIT));
    }

    private static final Instant T0 = Instant.parse("2026-12-24T01:00:00Z");

    /** 재시도 시간 안의 첫 실패(재시도 예외) 뒤, 30초가 넘게 지난 시점으로 시계를 옮김 */
    private void failOnceWithinRetryWindow(OtocoLeg leg) {
        sut.clock = Clock.fixed(T0, ZoneOffset.UTC);
        assertThatThrownBy(() -> sut.triggerExit(OtocoFixtures.dto(OtocoStatus.WAITING_EXIT), leg))
                .isInstanceOf(OtocoExitRetryException.class);
        sut.clock = Clock.fixed(T0.plusSeconds(31), ZoneOffset.UTC);
    }

    private OtocoEntity givenEntity(OtocoStatus status) {
        OtocoEntity entity = OtocoFixtures.entity(status);
        given(otocoRepository.findByIdForUpdate(1L)).willReturn(Optional.of(entity));
        return entity;
    }
}
