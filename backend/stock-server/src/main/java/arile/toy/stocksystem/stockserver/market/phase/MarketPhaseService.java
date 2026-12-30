package arile.toy.stocksystem.stockserver.market.phase;

import arile.toy.stocksystem.stockserver.external.stock.checker.MarketTimeChecker;
import arile.toy.stocksystem.stockserver.external.stock.manager.ExternalStockProperties;
import arile.toy.stocksystem.stockserver.market.state.StockTradingState;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

@Service
@RequiredArgsConstructor
@Slf4j
public class MarketPhaseService {

    // 틱마다 쓰는 포맷터·시각은 상수로 (매번 새로 만들지 않음)
    private static final DateTimeFormatter TRADE_TIME_FORMAT = DateTimeFormatter.ofPattern("HHmmss");
    private static final LocalTime CLOSING_CALL_WINDOW_START = LocalTime.of(15, 29, 50);
    private static final LocalTime CLOSING_CALL_WINDOW_END = LocalTime.of(15, 37, 50);

    private final StockServerMarketPhaseRegistry registry;
    private final ExternalStockProperties stockProperties;
    private final MarketPhasePublisher marketPhasePublisher;
    private final MarketTimeChecker marketTimeChecker;
    private final StockTradingState stockTradingState;

    public void closeMarketAfterClosingCall(String stockCode, String tradeTime) {
        LocalTime time = LocalTime.parse(tradeTime, TRADE_TIME_FORMAT);

        if (!time.isBefore(CLOSING_CALL_WINDOW_START) && time.isBefore(CLOSING_CALL_WINDOW_END)) {
            updateMarketPhase(stockCode, StockServerMarketPhase.CLOSED);
        }
    }

    public void setScheduledMarkets() {
        StockServerMarketPhase currentPhase = marketTimeChecker.resolvePhase();
        if (currentPhase.isOrderable()) {
            stockProperties.getOpen()
                    .forEach(stockCode -> updateMarketPhase(stockCode, currentPhase));
        } else {
            closeScheduledOpenMarkets();
        }
        closeScheduledCloseMarkets();
    }

    public void closeAllMarkets() {
        closeScheduledOpenMarkets();
        closeScheduledCloseMarkets();
    }

    public void closeScheduledOpenMarkets() {
        stockProperties.getOpen()
                .forEach(stockCode -> updateMarketPhase(stockCode, StockServerMarketPhase.CLOSED));
    }

    public void closeScheduledCloseMarkets() {
        stockProperties.getClose()
                .forEach(stockCode -> updateMarketPhase(stockCode, StockServerMarketPhase.CLOSED));
    }

    public void openMorningCall() {
        stockProperties.getOpen()
                .forEach(stockCode -> updateMarketPhase(stockCode, StockServerMarketPhase.MORNING_CALL));
    }

    public void openRegularMarket() {
        stockProperties.getOpen()
                .forEach(stockCode -> updateMarketPhase(stockCode, StockServerMarketPhase.OPEN));
    }

    public void openClosingCall() {
        stockProperties.getOpen()
                .forEach(stockCode -> updateMarketPhase(stockCode, StockServerMarketPhase.CLOSING_CALL));
    }

    public void openAfterMarket() {
        stockProperties.getOpen()
                .forEach(stockCode -> updateMarketPhase(stockCode, StockServerMarketPhase.AFTER));
    }

    public void updateMarketPhase(String stockCode, StockServerMarketPhase phase) {
        if (registry.getPhase(stockCode) == phase) {
            return;
        }

        registry.setPhase(stockCode, phase);
        // 정규장·애프터마켓 시작: 이전 단계의 호가·체결로 접속매매를 판단하지 않게 (새 틱이 와야 즉시 체결)
        if (phase == StockServerMarketPhase.OPEN) {
            stockTradingState.resetContinuity(stockCode);
        } else if (phase == StockServerMarketPhase.AFTER) {
            stockTradingState.resetForAfterMarket(stockCode);
        }
        marketPhasePublisher.publish(stockCode, phase);
        log.info("Market {} for stock {}.", phase.name(), stockCode);
    }
}
