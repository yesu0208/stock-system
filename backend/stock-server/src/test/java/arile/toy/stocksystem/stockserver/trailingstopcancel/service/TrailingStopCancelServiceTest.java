package arile.toy.stocksystem.stockserver.trailingstopcancel.service;

import arile.toy.stocksystem.stockserver.order.dto.LeverageRatio;
import arile.toy.stocksystem.stockserver.order.service.ReserveAmountCalculator;
import arile.toy.stocksystem.stockserver.trailingstop.dto.TrailingStopStatus;
import arile.toy.stocksystem.stockserver.trailingstop.dto.TrailingStopType;
import arile.toy.stocksystem.stockserver.trailingstop.dto.UpdateTrailingStopStatusResult;
import arile.toy.stocksystem.stockserver.trailingstop.entity.TrailingStopEntity;
import arile.toy.stocksystem.stockserver.trailingstop.registry.TrailingStopBookRegistry;
import arile.toy.stocksystem.stockserver.trailingstop.repository.StockServerTrailingStopResponseRepository;
import arile.toy.stocksystem.stockserver.trailingstop.service.TrailingStopService;
import arile.toy.stocksystem.stockserver.trailingstopcancel.dto.TrailingStopCancelErrorCode;
import arile.toy.stocksystem.stockserver.trailingstopcancel.entity.TrailingStopCancelEntity;
import arile.toy.stocksystem.stockserver.trailingstopcancel.event.TrailingStopCancelRequestEvent;
import arile.toy.stocksystem.stockserver.trailingstopcancel.event.TrailingStopCancelResponseEvent;
import arile.toy.stocksystem.stockserver.trailingstopcancel.event.publisher.TrailingStopCancelResponseEventPublisher;
import arile.toy.stocksystem.stockserver.trailingstopcancel.repository.TrailingStopCancelRepository;
import arile.toy.stocksystem.stockserver.useraccount.outbox.AccountCommandRecorder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.BDDMockito.*;

@DisplayName("[Service] 트레일링 스탑 취소 테스트")
@ExtendWith(MockitoExtension.class)
class TrailingStopCancelServiceTest {

    private static final String USERNAME = "user";
    private static final String STOCK_CODE = "005930";
    // 트레일링 스탑별로 고정된 환불 요청 ID (fixture 의 ID = 1)
    private static final String REFUND_ID = "trailing:1:cancel-refund";

    @InjectMocks private TrailingStopCancelService sut;

    @Mock private TrailingStopService trailingStopService;
    @Mock private TrailingStopCancelRepository trailingStopCancelRepository;
    @Mock private TrailingStopBookRegistry trailingStopBookRegistry;
    @Mock private TrailingStopCancelResponseEventPublisher trailingStopCancelResponseEventPublisher;
    @Mock private StockServerTrailingStopResponseRepository stockServerTrailingStopResponseRepository;
    @Mock private AccountCommandRecorder accountCommandRecorder;   // 환불은 outbox 기록
    @Spy private ReserveAmountCalculator reserveAmountCalculator = new ReserveAmountCalculator();

    @Nested
    @DisplayName("registerCancel (사용자 취소)")
    class RegisterCancel {

        @DisplayName("소유자·종목이 맞지 않으면 아무것도 하지 않는다")
        @Test
        void givenNotOwner_whenCanceling_thenNothing() {
            given(trailingStopService.updateTrailingStopStatusByUserCancel(1L, USERNAME, STOCK_CODE))
                    .willReturn(Optional.empty());

            sut.registerCancel(request());

            then(trailingStopCancelRepository).shouldHaveNoInteractions();
            then(accountCommandRecorder).shouldHaveNoInteractions();
            then(trailingStopCancelResponseEventPublisher).shouldHaveNoInteractions();
        }

        @DisplayName("이미 취소·발동된 경우 각각의 에러 응답만 발행한다")
        @Test
        void givenClosed_whenCanceling_thenPublishesError() {
            TrailingStopEntity entity = entity(TrailingStopType.SELL, LeverageRatio.SPOT);
            given(trailingStopService.updateTrailingStopStatusByUserCancel(1L, USERNAME, STOCK_CODE))
                    .willReturn(Optional.of(UpdateTrailingStopStatusResult.of(entity, TrailingStopStatus.CANCELED)))
                    .willReturn(Optional.of(UpdateTrailingStopStatusResult.of(entity, TrailingStopStatus.TRIGGERED)));

            sut.registerCancel(request());
            sut.registerCancel(request());

            ArgumentCaptor<TrailingStopCancelResponseEvent> captor = ArgumentCaptor.forClass(TrailingStopCancelResponseEvent.class);
            then(trailingStopCancelResponseEventPublisher).should(times(2)).publish(captor.capture());
            assertThat(captor.getAllValues())
                    .extracting(TrailingStopCancelResponseEvent::errorCode)
                    .containsExactly(TrailingStopCancelErrorCode.ALREADY_CANCELLED, TrailingStopCancelErrorCode.ALREADY_TRIGGERED);
            then(accountCommandRecorder).shouldHaveNoInteractions();
            then(trailingStopCancelRepository).shouldHaveNoInteractions();
        }

        @DisplayName("매수 취소: 이력 저장 → 등록 시점 발동가 기준 예약액 환불 → 북 제거 → 응답 삭제·성공 발행 순으로 처리한다")
        @Test
        void givenActiveBuy_whenCanceling_thenSavesRefundsRemoves() {
            // 추적으로 현재 발동가가 70,100이어도 환불은 등록 시점 72,100 기준: 721,000 + 108
            TrailingStopEntity entity = entity(TrailingStopType.BUY, LeverageRatio.SPOT);
            entity.setCurrentTriggerPrice(70_100);
            givenActive(entity);

            sut.registerCancel(request());

            InOrder inOrder = inOrder(trailingStopCancelRepository, accountCommandRecorder, trailingStopBookRegistry,
                    stockServerTrailingStopResponseRepository, trailingStopCancelResponseEventPublisher);
            inOrder.verify(trailingStopCancelRepository).saveAndFlush(argThat(c -> c.getTrailingStopId().equals(1L)));
            inOrder.verify(accountCommandRecorder).recordRefundCash(eq(REFUND_ID), eq(USERNAME), eq(721_108L), any());
            inOrder.verify(trailingStopBookRegistry).remove(STOCK_CODE, 1L);
            inOrder.verify(stockServerTrailingStopResponseRepository).delete(USERNAME, 1L);
            inOrder.verify(trailingStopCancelResponseEventPublisher).publish(argThat(e ->
                    e.success() && e.errorCode() == null && e.triggerPrice() == 70_100));
        }

        @DisplayName("레버리지 매수 취소: 증거금+수수료를 환불한다")
        @Test
        void givenLeverageBuy_whenCanceling_thenRefundsMargin() {
            givenActive(entity(TrailingStopType.BUY, LeverageRatio.X2));

            sut.registerCancel(request());

            then(accountCommandRecorder).should().recordRefundCash(eq(REFUND_ID), eq(USERNAME), eq(360_608L), any());
        }

        @DisplayName("매도 취소: 현물은 주식을, 레버리지는 포지션을 환불한다")
        @Test
        void givenSell_whenCanceling_thenRefundsStock() {
            given(trailingStopService.updateTrailingStopStatusByUserCancel(1L, USERNAME, STOCK_CODE))
                    .willReturn(Optional.of(UpdateTrailingStopStatusResult.of(
                            entity(TrailingStopType.SELL, LeverageRatio.SPOT), TrailingStopStatus.ACTIVE)))
                    .willReturn(Optional.of(UpdateTrailingStopStatusResult.of(
                            entity(TrailingStopType.SELL, LeverageRatio.X2), TrailingStopStatus.ACTIVE)));

            sut.registerCancel(request());
            sut.registerCancel(request());

            then(accountCommandRecorder).should().recordRefundStock(eq(REFUND_ID), eq(USERNAME), eq(STOCK_CODE), eq(LeverageRatio.SPOT), eq(10), any());
            then(accountCommandRecorder).should().recordRefundStock(eq(REFUND_ID), eq(USERNAME), eq(STOCK_CODE), eq(LeverageRatio.X2), eq(10), any());
        }

        @DisplayName("이력 저장이 실패하면 환불하지 않고 에러 발행 후 예외를 다시 던진다 (롤백 후 재시도)")
        @Test
        void givenSaveFails_whenCanceling_thenNoRefundAndRethrows() {
            givenActive(entity(TrailingStopType.BUY, LeverageRatio.SPOT));
            given(trailingStopCancelRepository.saveAndFlush(any())).willThrow(new IllegalStateException("db error"));

            assertThatThrownBy(() -> sut.registerCancel(request()))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("db error");

            then(accountCommandRecorder).shouldHaveNoInteractions();
            then(trailingStopBookRegistry).shouldHaveNoInteractions();
            then(trailingStopCancelResponseEventPublisher).should().publish(argThat(e ->
                    !e.success() && e.errorCode() == TrailingStopCancelErrorCode.INTERNAL_ERROR));
        }

        @DisplayName("환불 명령 기록이 실패하면 북에서 제거하지 않고 에러 발행 후 예외를 다시 던진다")
        @Test
        void givenRefundFails_whenCanceling_thenRethrows() {
            givenActive(entity(TrailingStopType.SELL, LeverageRatio.SPOT));
            willThrow(new IllegalStateException("outbox insert failed")).given(accountCommandRecorder).recordRefundStock(eq(REFUND_ID), eq(USERNAME), eq(STOCK_CODE), eq(LeverageRatio.SPOT), eq(10), any());

            assertThatThrownBy(() -> sut.registerCancel(request()))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("outbox insert failed");

            then(trailingStopBookRegistry).shouldHaveNoInteractions();
            then(stockServerTrailingStopResponseRepository).shouldHaveNoInteractions();
            then(trailingStopCancelResponseEventPublisher).should().publish(argThat(e ->
                    e.errorCode() == TrailingStopCancelErrorCode.INTERNAL_ERROR));
        }

        @DisplayName("현금 환불 실패도 예외를 다시 던진다")
        @Test
        void givenCashRefundFails_whenCanceling_thenRethrows() {
            givenActive(entity(TrailingStopType.BUY, LeverageRatio.SPOT));
            willThrow(new IllegalStateException("outbox insert failed")).given(accountCommandRecorder).recordRefundCash(eq(REFUND_ID), eq(USERNAME), eq(721_108L), any());

            assertThatThrownBy(() -> sut.registerCancel(request()))
                    .hasMessage("outbox insert failed");
        }

        @DisplayName("환불 이후 북 제거·응답 삭제가 실패해도 예외 없이 성공을 발행한다 (이중 환불 방지)")
        @Test
        void givenPostRefundFails_whenCanceling_thenStillSucceeds() {
            givenActive(entity(TrailingStopType.SELL, LeverageRatio.SPOT));
            willThrow(new IllegalStateException("book error")).given(trailingStopBookRegistry).remove(STOCK_CODE, 1L);
            willThrow(new IllegalStateException("redis down"))
                    .given(stockServerTrailingStopResponseRepository).delete(USERNAME, 1L);

            sut.registerCancel(request());

            then(accountCommandRecorder).should(times(1)).recordRefundStock(eq(REFUND_ID), eq(USERNAME), eq(STOCK_CODE), eq(LeverageRatio.SPOT), eq(10), any());
            then(trailingStopCancelResponseEventPublisher).should().publish(argThat(TrailingStopCancelResponseEvent::success));
        }
    }

    @Nested
    @DisplayName("forceCancelTrailingStop (시스템 강제 취소)")
    class ForceCancel {

        @DisplayName("이미 종료된 트레일링 스탑이면 아무것도 하지 않는다")
        @Test
        void givenClosed_whenForceCanceling_thenNothing() {
            given(trailingStopService.updateTrailingStopStatusByCancel(1L)).willReturn(
                    UpdateTrailingStopStatusResult.of(entity(TrailingStopType.SELL, LeverageRatio.SPOT), TrailingStopStatus.TRIGGERED));

            sut.forceCancelTrailingStop(1L);

            then(trailingStopCancelRepository).shouldHaveNoInteractions();
            then(accountCommandRecorder).shouldHaveNoInteractions();
        }

        @DisplayName("ACTIVE면 이력 저장·환불·북 제거 후 성공을 발행한다")
        @Test
        void givenActive_whenForceCanceling_thenCancels() {
            given(trailingStopService.updateTrailingStopStatusByCancel(1L)).willReturn(
                    UpdateTrailingStopStatusResult.of(entity(TrailingStopType.SELL, LeverageRatio.SPOT), TrailingStopStatus.ACTIVE));

            sut.forceCancelTrailingStop(1L);

            then(trailingStopCancelRepository).should().saveAndFlush(any(TrailingStopCancelEntity.class));
            then(trailingStopBookRegistry).should().remove(STOCK_CODE, 1L);
            then(trailingStopCancelResponseEventPublisher).should().publish(argThat(TrailingStopCancelResponseEvent::success));
        }

        // 환불은 outbox 기록 → 실패 = DB 오류 → 삼키지 않고 롤백
        @DisplayName("환불 명령 기록이 실패하면 예외를 던져 상태 변경까지 롤백되게 한다")
        @Test
        void givenRefundFails_whenForceCanceling_thenRethrows() {
            given(trailingStopService.updateTrailingStopStatusByCancel(1L)).willReturn(
                    UpdateTrailingStopStatusResult.of(entity(TrailingStopType.SELL, LeverageRatio.SPOT), TrailingStopStatus.ACTIVE));
            willThrow(new IllegalStateException("outbox insert failed")).given(accountCommandRecorder).recordRefundStock(eq(REFUND_ID), eq(USERNAME), eq(STOCK_CODE), eq(LeverageRatio.SPOT), eq(10), any());

            assertThatThrownBy(() -> sut.forceCancelTrailingStop(1L)).isInstanceOf(IllegalStateException.class);

            then(trailingStopCancelResponseEventPublisher).shouldHaveNoInteractions();
        }
    }

    // ===== helpers =====

    private TrailingStopCancelRequestEvent request() {
        return TrailingStopCancelRequestEvent.of(1L, STOCK_CODE, USERNAME);
    }

    private void givenActive(TrailingStopEntity entity) {
        given(trailingStopService.updateTrailingStopStatusByUserCancel(1L, USERNAME, STOCK_CODE))
                .willReturn(Optional.of(UpdateTrailingStopStatusResult.of(entity, TrailingStopStatus.ACTIVE)));
    }

    private TrailingStopEntity entity(TrailingStopType type, LeverageRatio ratio) {
        int trigger = type == TrailingStopType.BUY ? 72_100 : 67_900;
        TrailingStopEntity entity = TrailingStopEntity.of(USERNAME, STOCK_CODE, type, ratio,
                10, 3.0, 70_000, trigger, TrailingStopStatus.CANCELED);
        entity.setTrailingStopId(1L);
        return entity;
    }
}
