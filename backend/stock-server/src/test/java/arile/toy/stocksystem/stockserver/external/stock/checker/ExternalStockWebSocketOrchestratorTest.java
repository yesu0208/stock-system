package arile.toy.stocksystem.stockserver.external.stock.checker;

import arile.toy.stocksystem.stockserver.external.stock.approvalkey.ApprovalKeyService;
import arile.toy.stocksystem.stockserver.external.stock.event.ApprovalKeyRejectedEvent;
import arile.toy.stocksystem.stockserver.external.stock.listener.ExternalStockWebSocketClient;
import arile.toy.stocksystem.stockserver.external.stock.manager.ExternalStockProperties;
import arile.toy.stocksystem.stockserver.market.phase.GlobalMarketPhasePublisher;
import arile.toy.stocksystem.stockserver.market.phase.MarketPhaseService;
import arile.toy.stocksystem.stockserver.market.phase.StockServerMarketPhase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.*;

@DisplayName("[Orchestrator] 외부 시세 연결·장 단계 스케줄 테스트")
@ExtendWith(MockitoExtension.class)
class ExternalStockWebSocketOrchestratorTest {

    @InjectMocks private ExternalStockWebSocketOrchestrator sut;

    @Mock private ExternalStockWebSocketClient externalStockWebSocketClient;
    @Mock private ApprovalKeyService approvalKeyService;
    @Mock private ExternalStockProperties stockProperties;
    @Mock private MarketTimeChecker marketTimeChecker;
    @Mock private MarketPhaseService marketPhaseService;
    @Mock private GlobalMarketPhasePublisher globalMarketPhasePublisher;

    @Nested
    @DisplayName("서버 기동")
    class Startup {

        @DisplayName("장중이면 장 단계 설정 → 승인키 발급·연결·종목 구독 → 현재 단계 발행")
        @Test
        void givenMarketOpen_whenReady_thenConnectsAndSubscribes() {
            given(marketTimeChecker.isMarketOpenNow()).willReturn(true);
            given(marketTimeChecker.resolvePhase()).willReturn(StockServerMarketPhase.OPEN);
            given(approvalKeyService.getApprovalKey()).willReturn("key");
            given(stockProperties.getOpen()).willReturn(List.of("005930", "000660"));

            sut.onApplicationReady();

            InOrder inOrder = inOrder(marketPhaseService, externalStockWebSocketClient, globalMarketPhasePublisher);
            inOrder.verify(marketPhaseService).setScheduledMarkets();
            inOrder.verify(externalStockWebSocketClient).connect("key");
            inOrder.verify(externalStockWebSocketClient).subscribe("005930");
            inOrder.verify(externalStockWebSocketClient).subscribe("000660");
            inOrder.verify(globalMarketPhasePublisher).publish(StockServerMarketPhase.OPEN);
        }

        @DisplayName("장중 연결이 실패해도 예외 없이 단계를 발행한다 (서버 기동 실패 방지, 연결은 재시도 스케줄러가 담당)")
        @Test
        void givenConnectFails_whenReady_thenStillPublishes() {
            given(marketTimeChecker.isMarketOpenNow()).willReturn(true);
            given(marketTimeChecker.resolvePhase()).willReturn(StockServerMarketPhase.OPEN);
            given(approvalKeyService.getApprovalKey()).willThrow(new IllegalStateException("api down"));

            assertThatNoException().isThrownBy(() -> sut.onApplicationReady());

            then(globalMarketPhasePublisher).should().publish(StockServerMarketPhase.OPEN);
        }

        @DisplayName("장이 닫혀 있으면 연결하지 않고 전 종목을 닫고 CLOSED를 발행한다")
        @Test
        void givenMarketClosed_whenReady_thenClosesAll() {
            given(marketTimeChecker.isMarketOpenNow()).willReturn(false);

            sut.onApplicationReady();

            then(externalStockWebSocketClient).shouldHaveNoInteractions();
            then(marketPhaseService).should().closeAllMarkets();
            then(globalMarketPhasePublisher).should().publish(StockServerMarketPhase.CLOSED);
        }
    }

    @Nested
    @DisplayName("스케줄")
    class Schedules {

        @DisplayName("휴장일이면 모든 스케줄 작업을 건너뛴다")
        @Test
        void givenHoliday_whenScheduled_thenSkipsAll() {
            given(marketTimeChecker.isTodayHoliday()).willReturn(true);

            sut.preConnectBeforeMorningCall();
            sut.connectAtMorningCall();
            sut.openRegularMarket();
            sut.openClosingCall();
            sut.publishClosedAtSessionEnd();
            sut.closeRegularMarket();
            sut.openAfterMarket();
            sut.disconnectAtAfterMarketClose();

            then(externalStockWebSocketClient).shouldHaveNoInteractions();
            then(marketPhaseService).shouldHaveNoInteractions();
            then(globalMarketPhasePublisher).shouldHaveNoInteractions();
        }

        @DisplayName("동시호가 전 사전 연결: 끊겨 있으면 연결·구독하고 장 단계는 바꾸지 않는다")
        @Test
        void givenDisconnected_whenPreConnecting_thenConnectsWithoutPhaseChange() {
            given(marketTimeChecker.isTodayHoliday()).willReturn(false);
            given(externalStockWebSocketClient.isConnected()).willReturn(false);
            given(approvalKeyService.getApprovalKey()).willReturn("key");
            given(stockProperties.getOpen()).willReturn(List.of("005930"));

            sut.preConnectBeforeMorningCall();

            then(externalStockWebSocketClient).should().connect("key");
            then(externalStockWebSocketClient).should().subscribe("005930");
            then(marketPhaseService).shouldHaveNoInteractions();
            then(globalMarketPhasePublisher).shouldHaveNoInteractions();
        }

        @DisplayName("동시호가 전 사전 연결: 이미 연결되어 있으면 다시 연결하지 않는다")
        @Test
        void givenConnected_whenPreConnecting_thenSkipsConnect() {
            given(marketTimeChecker.isTodayHoliday()).willReturn(false);
            given(externalStockWebSocketClient.isConnected()).willReturn(true);

            sut.preConnectBeforeMorningCall();

            then(approvalKeyService).shouldHaveNoInteractions();
            then(externalStockWebSocketClient).should(never()).connect(anyString());
        }

        @DisplayName("아침 동시호가·애프터 시작: 연결이 실패해도 장 단계는 연다")
        @Test
        void givenConnectFails_whenPhaseStarts_thenStillOpensPhase() {
            given(marketTimeChecker.isTodayHoliday()).willReturn(false);
            given(approvalKeyService.getApprovalKey()).willThrow(new IllegalStateException("api down"));

            sut.connectAtMorningCall();
            sut.openAfterMarket();

            then(marketPhaseService).should().openMorningCall();
            then(globalMarketPhasePublisher).should().publish(StockServerMarketPhase.MORNING_CALL);
            then(marketPhaseService).should().openAfterMarket();
            then(globalMarketPhasePublisher).should().publish(StockServerMarketPhase.AFTER);
        }

        @DisplayName("이미 연결되어 있으면 다시 연결하지 않는다")
        @Test
        void givenConnected_whenMorningCall_thenSkipsConnect() {
            given(marketTimeChecker.isTodayHoliday()).willReturn(false);
            given(externalStockWebSocketClient.isConnected()).willReturn(true);

            sut.connectAtMorningCall();

            then(approvalKeyService).shouldHaveNoInteractions();
            then(externalStockWebSocketClient).should(never()).connect(anyString());
        }

        @DisplayName("정규장·마감 동시호가·장 종료·애프터 종료 단계 전환을 수행한다")
        @Test
        void whenPhaseSchedulesRun_thenTransitions() {
            given(marketTimeChecker.isTodayHoliday()).willReturn(false);

            sut.openRegularMarket();
            sut.openClosingCall();
            sut.publishClosedAtSessionEnd();
            sut.closeRegularMarket();
            sut.disconnectAtAfterMarketClose();

            then(marketPhaseService).should().openRegularMarket();
            then(globalMarketPhasePublisher).should().publish(StockServerMarketPhase.OPEN);
            then(marketPhaseService).should().openClosingCall();
            then(globalMarketPhasePublisher).should().publish(StockServerMarketPhase.CLOSING_CALL);
            then(marketPhaseService).should().closeScheduledOpenMarkets();
            then(externalStockWebSocketClient).should().disconnect();
            then(marketPhaseService).should().closeAllMarkets();
            then(globalMarketPhasePublisher).should(times(2)).publish(StockServerMarketPhase.CLOSED);
        }
    }

    @Nested
    @DisplayName("재연결")
    class Reconnect {

        @DisplayName("연결을 유지할 시간이 아니거나 이미 연결되어 있으면 아무것도 하지 않는다")
        @Test
        void givenNotNeeded_whenChecking_thenNothing() {
            given(marketTimeChecker.shouldMaintainConnection()).willReturn(false, true);
            given(externalStockWebSocketClient.isConnected()).willReturn(true);

            sut.reconnectIfDisconnected();
            sut.reconnectIfDisconnected();

            then(approvalKeyService).shouldHaveNoInteractions();
            then(marketPhaseService).shouldHaveNoInteractions();
        }

        @DisplayName("끊겨 있으면 다시 연결·구독하고 장 단계를 재설정한다")
        @Test
        void givenDisconnected_whenChecking_thenReconnects() {
            given(marketTimeChecker.shouldMaintainConnection()).willReturn(true);
            given(externalStockWebSocketClient.isConnected()).willReturn(false);
            given(approvalKeyService.getApprovalKey()).willReturn("key");
            given(stockProperties.getOpen()).willReturn(List.of("005930"));

            sut.reconnectIfDisconnected();

            then(externalStockWebSocketClient).should().connect("key");
            then(externalStockWebSocketClient).should().subscribe("005930");
            then(marketPhaseService).should().setScheduledMarkets();
        }
    }

    @Nested
    @DisplayName("재연결 백오프·승인키 재발급")
    class Backoff {

        private void at(long secondsAfterStart) {
            sut.clock = Clock.fixed(Instant.parse("2026-12-24T01:00:00Z").plusSeconds(secondsAfterStart), ZoneOffset.UTC);
        }

        @DisplayName("연결이 실패할 때마다 5초 → 10초 → 20초 기다리고, 3번 연속 실패하면 승인키를 버린다. 성공하면 처음으로")
        @Test
        void givenRepeatedFailures_thenBacksOffAndInvalidatesKey() {
            given(marketTimeChecker.shouldMaintainConnection()).willReturn(true);
            given(externalStockWebSocketClient.isConnected()).willReturn(false);
            given(approvalKeyService.getApprovalKey()).willReturn("key");
            willThrow(new IllegalStateException("refused")).given(externalStockWebSocketClient).connect("key");

            at(0);
            assertThatThrownBy(() -> sut.reconnectIfDisconnected()).isInstanceOf(IllegalStateException.class);
            at(4);
            sut.reconnectIfDisconnected();                       // 백오프 중 → 시도 안 함
            then(externalStockWebSocketClient).should(times(1)).connect("key");

            at(5);
            assertThatThrownBy(() -> sut.reconnectIfDisconnected()).isInstanceOf(IllegalStateException.class);   // 2번째
            at(14);
            sut.reconnectIfDisconnected();
            then(externalStockWebSocketClient).should(times(2)).connect("key");
            then(approvalKeyService).should(never()).invalidate();

            at(15);
            assertThatThrownBy(() -> sut.reconnectIfDisconnected()).isInstanceOf(IllegalStateException.class);   // 3번째
            then(approvalKeyService).should(times(1)).invalidate();

            willDoNothing().given(externalStockWebSocketClient).connect("key");
            given(stockProperties.getOpen()).willReturn(List.of("005930"));
            at(35);
            sut.reconnectIfDisconnected();                       // 성공 → 백오프 초기화
            then(externalStockWebSocketClient).should(times(4)).connect("key");
            then(externalStockWebSocketClient).should().subscribe("005930");

            willThrow(new IllegalStateException("refused")).given(externalStockWebSocketClient).connect("key");
            at(36);
            assertThatThrownBy(() -> sut.reconnectIfDisconnected()).isInstanceOf(IllegalStateException.class);   // 다시 1번째
            then(approvalKeyService).should(times(1)).invalidate();
        }

        @DisplayName("KIS 가 승인키를 거절하면 키를 버리고 연결을 끊는다 (재연결 때 새 키 발급)")
        @Test
        void whenApprovalKeyRejected_thenInvalidatesAndDisconnects() {
            sut.onApprovalKeyRejected(new ApprovalKeyRejectedEvent("invalid approval : NOT FOUND"));

            then(approvalKeyService).should().invalidate();
            then(externalStockWebSocketClient).should().disconnect();
        }
    }
}
