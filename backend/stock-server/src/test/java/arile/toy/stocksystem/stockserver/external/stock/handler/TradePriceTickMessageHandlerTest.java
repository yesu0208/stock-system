package arile.toy.stocksystem.stockserver.external.stock.handler;

import arile.toy.stocksystem.stockserver.alert.service.AlertTriggerService;
import arile.toy.stocksystem.stockserver.autoorder.service.AutoOrderTriggerService;
import arile.toy.stocksystem.stockserver.chart.service.LiveDailyCandleService;
import arile.toy.stocksystem.stockserver.chart.service.LiveMinuteCandleService;
import arile.toy.stocksystem.stockserver.external.stock.TickMessages;
import arile.toy.stocksystem.stockserver.external.stock.event.TradePriceTickEvent;
import arile.toy.stocksystem.stockserver.external.stock.event.publisher.RedisTradePriceEventPublisher;
import arile.toy.stocksystem.stockserver.external.stock.message.TickMessageType;
import arile.toy.stocksystem.stockserver.external.stock.message.TradePriceTickMessage;
import arile.toy.stocksystem.stockserver.external.stock.parser.TradePriceTickParser;
import arile.toy.stocksystem.stockserver.external.stock.parser.TradePriceTickParser.TickMeta;
import arile.toy.stocksystem.stockserver.external.stock.repository.StockServerRedisTradePriceRepository;
import arile.toy.stocksystem.stockserver.market.phase.MarketPhaseService;
import arile.toy.stocksystem.stockserver.market.state.StockTradingState;
import arile.toy.stocksystem.stockserver.market.state.StockTradingState.TickKind;
import arile.toy.stocksystem.stockserver.otoco.service.OtocoEntryTriggerService;
import arile.toy.stocksystem.stockserver.otoco.service.OtocoExitTriggerService;
import arile.toy.stocksystem.stockserver.trade.service.TradeMatchingService;
import arile.toy.stocksystem.stockserver.trailingstop.service.TrailingStopTriggerService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.*;

@DisplayName("[Handler] 체결가 시세 처리 테스트")
@ExtendWith(MockitoExtension.class)
class TradePriceTickMessageHandlerTest {

    @InjectMocks private TradePriceTickMessageHandler sut;

    @Mock private RedisTradePriceEventPublisher redisTradePriceEventPublisher;
    @Mock private StockServerRedisTradePriceRepository stockServerTradePriceRepository;
    @Mock private TradeMatchingService tradeMatchingService;
    @Mock private AutoOrderTriggerService autoOrderTriggerService;
    @Mock private TrailingStopTriggerService trailingStopTriggerService;
    @Mock private OtocoEntryTriggerService otocoEntryTriggerService;
    @Mock private OtocoExitTriggerService otocoExitTriggerService;
    @Mock private AlertTriggerService alertTriggerService;
    @Mock private MarketPhaseService marketPhaseService;
    @Mock private LiveDailyCandleService liveDailyCandleService;
    @Mock private LiveMinuteCandleService liveMinuteCandleService;
    @Mock private StockTradingState stockTradingState;

    @BeforeEach
    void setUp() {
        lenient().when(stockTradingState.onTick(any(), any())).thenReturn(TickKind.CONTINUOUS);
    }

    @DisplayName("필드를 파싱해 전일 대비 값을 계산하고 저장·발행 후 발동·체결·장 마감·캔들 순으로 처리한다")
    @Test
    void givenTick_whenHandling_thenParsesAndRunsAllSteps() {
        sut.process(parse(TickMessages.message("H0STCNT0", TickMessages.tradeRecord("005930", "70000", 1000))));

        ArgumentCaptor<TradePriceTickMessage> captor = ArgumentCaptor.forClass(TradePriceTickMessage.class);
        then(stockServerTradePriceRepository).should().save(captor.capture());
        TradePriceTickMessage tick = captor.getValue();
        assertThat(tick.tickMessageType()).isEqualTo(TickMessageType.TRADEPRICE);
        assertThat(tick.stockCode()).isEqualTo("005930");
        assertThat(tick.tradeTime()).isEqualTo("093000");
        assertThat(tick.curPrice()).isEqualTo(70_000);
        assertThat(tick.prevClosePrice()).isEqualTo(69_000);
        assertThat(tick.prevCloseRate()).isEqualTo("1.45");
        assertThat(tick.highPrice()).isEqualTo(71_000);
        assertThat(tick.totalTradingValue()).isEqualTo(70_000_000L);
        assertThat(tick.tradingType()).isEqualTo("1");
        assertThat(tick.prevDaySameTimeAccVolume()).isEqualTo(900);

        InOrder inOrder = inOrder(redisTradePriceEventPublisher, autoOrderTriggerService, trailingStopTriggerService,
                otocoEntryTriggerService, otocoExitTriggerService, tradeMatchingService, alertTriggerService,
                marketPhaseService, liveDailyCandleService, liveMinuteCandleService);
        inOrder.verify(redisTradePriceEventPublisher).publish(new TradePriceTickEvent("005930"));
        inOrder.verify(autoOrderTriggerService).getExternalTickMessageAndTrigger(tick);
        inOrder.verify(trailingStopTriggerService).getExternalTickMessageAndTrail(tick);
        inOrder.verify(otocoEntryTriggerService).getExternalTickMessageAndTriggerEntry(tick);
        inOrder.verify(otocoExitTriggerService).getExternalTickMessageAndSettleExit(tick);
        inOrder.verify(tradeMatchingService).getExternalTickMessageAndTrade(tick, TickKind.CONTINUOUS);
        inOrder.verify(alertTriggerService).getExternalTickMessageAndCheckAlerts(tick);
        inOrder.verify(marketPhaseService).closeMarketAfterClosingCall("005930", "093000");
        inOrder.verify(liveDailyCandleService).buildAndPublish("005930", tick);
        inOrder.verify(liveMinuteCandleService).updateAndPublish("005930", tick);
    }

    @DisplayName("전일 종가가 0이면 등락률은 0.00이다")
    @Test
    void givenZeroPrevClose_whenHandling_thenZeroRate() {
        sut.process(parse(TickMessages.message("H0STCNT0", TickMessages.tradeRecord("005930", "1000", 1000))));

        then(stockServerTradePriceRepository).should().save(argThat(t -> t.prevCloseRate().equals("0.00")));
    }

    @DisplayName("한 단계가 실패해도 나머지 단계(체결 매칭·장 마감 전환 등)는 모두 수행한다")
    @Test
    void givenStepFails_whenHandling_thenRunsRemainingSteps() {
        willThrow(new IllegalStateException("redis down")).given(stockServerTradePriceRepository).save(any());
        willThrow(new IllegalStateException("auto order error"))
                .given(autoOrderTriggerService).getExternalTickMessageAndTrigger(any());

        sut.process(parse(TickMessages.message("H0STCNT0", TickMessages.tradeRecord("005930", "70000", 1000))));

        then(tradeMatchingService).should().getExternalTickMessageAndTrade(any(), eq(TickKind.CONTINUOUS));
        then(marketPhaseService).should().closeMarketAfterClosingCall(eq("005930"), any());
        then(liveMinuteCandleService).should().updateAndPublish(eq("005930"), any());
    }

    @DisplayName("예상 체결가 틱(시간 구분 B·VI 중 C)은 거래 상태만 갱신하고 저장·발행·발동·체결을 하지 않는다")
    @Test
    void givenExpectedPriceTick_whenHandling_thenOnlyUpdatesState() {
        TradePriceTickMessage tick = parse(TickMessages.message("H0STCNT0", TickMessages.tradeRecord("005930", "70000", 1000)));

        sut.process(tick, new TickMeta(null, false, "C"));
        sut.process(tick, new TickMeta(null, false, "B"));

        then(stockTradingState).should(times(2)).onTick(eq(tick), any());
        then(stockServerTradePriceRepository).shouldHaveNoInteractions();
        then(tradeMatchingService).shouldHaveNoInteractions();
        then(autoOrderTriggerService).shouldHaveNoInteractions();
    }

    @DisplayName("거래 상태 갱신이 실패하면 접속매매 틱으로 보고 체결을 계속한다")
    @Test
    void givenStateFails_whenHandling_thenTreatsAsContinuous() {
        given(stockTradingState.onTick(any(), any())).willThrow(new IllegalStateException("state error"));
        TradePriceTickMessage tick = parse(TickMessages.message("H0STCNT0", TickMessages.tradeRecord("005930", "70000", 1000)));

        sut.process(tick, TickMeta.UNKNOWN);

        then(tradeMatchingService).should().getExternalTickMessageAndTrade(tick, TickKind.CONTINUOUS);
    }

    @DisplayName("단일가 체결 틱은 틱 종류를 체결 매칭에 넘긴다")
    @Test
    void givenAuctionTick_whenHandling_thenPassesKind() {
        given(stockTradingState.onTick(any(), any())).willReturn(TickKind.AUCTION);
        TradePriceTickMessage tick = parse(TickMessages.message("H0STCNT0", TickMessages.tradeRecord("005930", "70000", 1000)));

        sut.process(tick, TickMeta.UNKNOWN);

        then(tradeMatchingService).should().getExternalTickMessageAndTrade(tick, TickKind.AUCTION);
    }

    @DisplayName("다루지 않는 매매의 틱(장후 시간외 종가 등)은 현재가·차트만 갱신하고 발동·체결·알림은 하지 않는다")
    @Test
    void givenOtherTick_whenHandling_thenSkipsMatching() {
        given(stockTradingState.onTick(any(), any())).willReturn(TickKind.OTHER);
        TradePriceTickMessage tick = parse(TickMessages.message("H0STCNT0", TickMessages.tradeRecord("005930", "70000", 1000)));

        sut.process(tick, new TickMeta(null, false, "0", "31", "5"));

        then(stockServerTradePriceRepository).should().save(tick);
        then(redisTradePriceEventPublisher).should().publish(new TradePriceTickEvent("005930"));
        then(marketPhaseService).should().closeMarketAfterClosingCall("005930", "093000");
        then(liveDailyCandleService).should().buildAndPublish("005930", tick);
        then(liveMinuteCandleService).should().updateAndPublish("005930", tick);
        then(autoOrderTriggerService).shouldHaveNoInteractions();
        then(trailingStopTriggerService).shouldHaveNoInteractions();
        then(otocoEntryTriggerService).shouldHaveNoInteractions();
        then(otocoExitTriggerService).shouldHaveNoInteractions();
        then(tradeMatchingService).shouldHaveNoInteractions();
        then(alertTriggerService).shouldHaveNoInteractions();
    }

    // 파싱은 TradePriceTickParser 가 맡음 (여러 건·파싱 실패 레코드는 TradePriceTickParserTest 에서 확인)
    private static TradePriceTickMessage parse(String message) {
        return TradePriceTickParser.parse(message).get(0).trade();
    }
}
