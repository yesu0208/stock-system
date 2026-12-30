package arile.toy.stocksystem.stockserver.external.stock.dispatcher;

import arile.toy.stocksystem.stockserver.external.stock.executor.StockTickExecutor;
import arile.toy.stocksystem.stockserver.external.stock.handler.BidAskPriceTickMessageHandler;
import arile.toy.stocksystem.stockserver.external.stock.handler.StateTickMessageHandler;
import arile.toy.stocksystem.stockserver.external.stock.handler.StockSummaryTickMessageHandler;
import arile.toy.stocksystem.stockserver.external.stock.handler.TradePriceTickMessageHandler;
import arile.toy.stocksystem.stockserver.external.stock.parser.TradePriceTickParser;
import arile.toy.stocksystem.stockserver.external.stock.parser.TradePriceTickParser.ParsedTradeTick;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
public class ExternalStockTickMessageDispatcher {

    private final StateTickMessageHandler stateTickMessageHandler;
    private final TradePriceTickMessageHandler tradePriceTickMessageHandler;
    private final BidAskPriceTickMessageHandler bidAskPriceTickMessageHandler;
    private final StockSummaryTickMessageHandler stockSummaryTickMessageHandler;
    private final StockTickExecutor stockTickExecutor;   // 종목별 단일 실행기

    public void dispatch(String message) {

        try {
            if (!message.contains("|")) {
                runSafely("state", () -> stateTickMessageHandler.handle(message));
                return;
            }

            String[] parts = message.split("\\|", 4);
            String trId = parts[1];

            if (trId.equals("H0STCNT0")) {
                // 한 번만 파싱하고, 레코드마다 그 종목의 레인에서 체결가 처리 → 요약 처리 순으로 실행
                // (WebSocket 스레드는 파싱·분배만 하고 바로 다음 메시지를 받음)
                for (ParsedTradeTick tick : TradePriceTickParser.parse(message)) {
                    stockTickExecutor.execute(tick.stockCode(), () -> {
                        if (tick.trade() != null) {
                            runSafely("tradePrice", () -> tradePriceTickMessageHandler.process(tick.trade(), tick.meta()));
                        }
                        // 예상 체결가 틱(장전·장후 예상, VI 단일가 중)은 현재가 요약도 갱신하지 않음
                        boolean expected = tick.meta().expectedPriceOnly() || tick.meta().viActive();
                        if (tick.summary() != null && !expected) {
                            runSafely("stockSummary", () -> stockSummaryTickMessageHandler.process(tick.summary()));
                        }
                    });
                }
            } else {
                runSafely("bidAskPrice", () -> bidAskPriceTickMessageHandler.handle(message));
            }
        } catch (Exception e) {
            log.error("External stock tick message dispatch failed. message={}", message, e);
        }
    }

    private void runSafely(String handlerName, Runnable handler) {
        try {
            handler.run();
        } catch (Exception e) {
            log.error("External stock tick handler failed. handler={}", handlerName, e);
        }
    }
}
