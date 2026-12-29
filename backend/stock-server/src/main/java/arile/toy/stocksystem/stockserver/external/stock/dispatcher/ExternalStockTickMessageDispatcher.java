package arile.toy.stocksystem.stockserver.external.stock.dispatcher;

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

    public void dispatch(String message) {

        try {
            if (!message.contains("|")) {
                runSafely("state", () -> stateTickMessageHandler.handle(message));
                return;
            }

            String[] parts = message.split("\\|", 4);
            String trId = parts[1];

            if (trId.equals("H0STCNT0")) {
                // 한 번만 파싱하고, 레코드마다 체결가 처리 → 요약 처리 순으로 실행
                for (ParsedTradeTick tick : TradePriceTickParser.parse(message)) {
                    if (tick.trade() != null) {
                        runSafely("tradePrice", () -> tradePriceTickMessageHandler.process(tick.trade()));
                    }
                    if (tick.summary() != null) {
                        runSafely("stockSummary", () -> stockSummaryTickMessageHandler.process(tick.summary()));
                    }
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
