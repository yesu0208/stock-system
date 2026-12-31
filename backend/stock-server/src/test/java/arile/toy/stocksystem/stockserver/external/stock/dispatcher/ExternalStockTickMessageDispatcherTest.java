package arile.toy.stocksystem.stockserver.external.stock.dispatcher;

import arile.toy.stocksystem.stockserver.external.stock.TickMessages;
import arile.toy.stocksystem.stockserver.external.stock.executor.StockTickExecutor;
import arile.toy.stocksystem.stockserver.external.stock.handler.BidAskPriceTickMessageHandler;
import arile.toy.stocksystem.stockserver.external.stock.handler.StateTickMessageHandler;
import arile.toy.stocksystem.stockserver.external.stock.handler.StockSummaryTickMessageHandler;
import arile.toy.stocksystem.stockserver.external.stock.handler.TradePriceTickMessageHandler;
import arile.toy.stocksystem.stockserver.external.stock.message.StockSummaryTickMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.*;

@DisplayName("[Dispatcher] 외부 시세 메시지 분배 테스트")
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ExternalStockTickMessageDispatcherTest {

    private static final String TRADE_MESSAGE =
            TickMessages.message("H0STCNT0", TickMessages.tradeRecord("005930", "70000", -300));

    @InjectMocks private ExternalStockTickMessageDispatcher sut;

    @Mock private StateTickMessageHandler stateTickMessageHandler;
    @Mock private TradePriceTickMessageHandler tradePriceTickMessageHandler;
    @Mock private BidAskPriceTickMessageHandler bidAskPriceTickMessageHandler;
    @Mock private StockSummaryTickMessageHandler stockSummaryTickMessageHandler;
    @Mock private StockTickExecutor stockTickExecutor;

    @BeforeEach
    void runLaneTasksInline() {
        // 레인 작업을 테스트 스레드에서 바로 실행
        willAnswer(inv -> {
            inv.<Runnable>getArgument(1).run();
            return null;
        }).given(stockTickExecutor).execute(anyString(), any(Runnable.class));
    }

    @DisplayName("구분자가 없는 메시지는 상태 핸들러로 보낸다")
    @Test
    void givenJson_whenDispatching_thenState() {
        sut.dispatch("{\"header\":{\"tr_id\":\"PINGPONG\"}}");

        then(stateTickMessageHandler).should().handle("{\"header\":{\"tr_id\":\"PINGPONG\"}}");
        then(tradePriceTickMessageHandler).shouldHaveNoInteractions();
        then(stockTickExecutor).shouldHaveNoInteractions();
    }

    @DisplayName("체결가(H0STCNT0)는 한 번 파싱해 그 종목 레인에서 체결가·요약 순으로 처리, 그 외는 호가 핸들러로")
    @Test
    void givenRealtime_whenDispatching_thenRoutesByTrId() {
        sut.dispatch(TRADE_MESSAGE);
        sut.dispatch("0|H0STASP0|1|y");

        then(stockTickExecutor).should().execute(eq("005930"), any(Runnable.class));
        var inOrder = inOrder(tradePriceTickMessageHandler, stockSummaryTickMessageHandler);
        inOrder.verify(tradePriceTickMessageHandler).process(argThat(t -> t.stockCode().equals("005930") && t.curPrice() == 70_000), any());
        inOrder.verify(stockSummaryTickMessageHandler).process(new StockSummaryTickMessage("005930", 70_000, -300));
        then(bidAskPriceTickMessageHandler).should().handle("0|H0STASP0|1|y");
    }

    @DisplayName("한 메시지에 여러 종목이 있으면 레코드마다 그 종목의 레인으로 보낸다")
    @Test
    void givenMultipleStocks_whenDispatching_thenEachToItsLane() {
        sut.dispatch(TickMessages.message("H0STCNT0",
                TickMessages.tradeRecord("005930", "70000", 100),
                TickMessages.tradeRecord("000660", "120000", -500)));

        then(stockTickExecutor).should().execute(eq("005930"), any(Runnable.class));
        then(stockTickExecutor).should().execute(eq("000660"), any(Runnable.class));
        then(tradePriceTickMessageHandler).should(times(2)).process(any(), any());
    }

    @DisplayName("파싱할 수 없는 체결가 레코드는 체결가 처리를 건너뛰고, 요약은 해석되면 처리한다")
    @Test
    void givenInvalidTradeField_whenDispatching_thenSummaryOnly() {
        String[] record = TickMessages.tradeRecord("005930", "70000", -300);
        record[7] = "x";

        sut.dispatch(TickMessages.message("H0STCNT0", record));

        then(tradePriceTickMessageHandler).shouldHaveNoInteractions();
        then(stockSummaryTickMessageHandler).should().process(new StockSummaryTickMessage("005930", 70_000, -300));
    }

    @DisplayName("체결가 핸들러가 실패해도 요약 핸들러는 실행하고, 예외는 밖으로 던지지 않는다")
    @Test
    void givenHandlerFails_whenDispatching_thenIsolates() {
        willThrow(new IllegalStateException("boom")).given(tradePriceTickMessageHandler).process(any(), any());
        willThrow(new IllegalStateException("boom")).given(stockSummaryTickMessageHandler).process(any());

        assertThatNoException().isThrownBy(() -> sut.dispatch(TRADE_MESSAGE));

        then(stockSummaryTickMessageHandler).should().process(any());
    }

    @DisplayName("형식이 깨진 체결가 메시지도 예외를 밖으로 던지지 않는다")
    @Test
    void givenMalformedTradeMessage_whenDispatching_thenSwallows() {
        assertThatNoException().isThrownBy(() -> sut.dispatch("0|H0STCNT0|1|x"));

        then(tradePriceTickMessageHandler).shouldHaveNoInteractions();
    }

    @DisplayName("메시지가 null이어도 예외를 던지지 않고 어떤 핸들러도 호출하지 않는다")
    @Test
    void givenNullMessage_whenDispatching_thenSwallows() {
        assertThatNoException().isThrownBy(() -> sut.dispatch(null));

        then(stateTickMessageHandler).shouldHaveNoInteractions();
        then(tradePriceTickMessageHandler).shouldHaveNoInteractions();
        then(bidAskPriceTickMessageHandler).shouldHaveNoInteractions();
        then(stockSummaryTickMessageHandler).shouldHaveNoInteractions();
    }
}
