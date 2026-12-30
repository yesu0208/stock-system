package arile.toy.stocksystem.stockserver.external.stock.handler;

import arile.toy.stocksystem.stockserver.alert.service.AlertTriggerService;
import arile.toy.stocksystem.stockserver.autoorder.service.AutoOrderTriggerService;
import arile.toy.stocksystem.stockserver.chart.service.LiveDailyCandleService;
import arile.toy.stocksystem.stockserver.chart.service.LiveMinuteCandleService;
import arile.toy.stocksystem.stockserver.external.stock.event.TradePriceTickEvent;
import arile.toy.stocksystem.stockserver.external.stock.event.publisher.RedisTradePriceEventPublisher;
import arile.toy.stocksystem.stockserver.external.stock.message.TradePriceTickMessage;
import arile.toy.stocksystem.stockserver.external.stock.repository.StockServerRedisTradePriceRepository;
import arile.toy.stocksystem.stockserver.market.phase.MarketPhaseService;
import arile.toy.stocksystem.stockserver.otoco.service.OtocoEntryTriggerService;
import arile.toy.stocksystem.stockserver.otoco.service.OtocoExitTriggerService;
import arile.toy.stocksystem.stockserver.trade.service.TradeMatchingService;
import arile.toy.stocksystem.stockserver.trailingstop.service.TrailingStopTriggerService;
import arile.toy.stocksystem.stockserver.market.state.StockTradingState;
import arile.toy.stocksystem.stockserver.market.state.StockTradingState.TickKind;
import arile.toy.stocksystem.stockserver.external.stock.parser.TradePriceTickParser.TickMeta;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Timer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
public class TradePriceTickMessageHandler {

    private final RedisTradePriceEventPublisher redisTradePriceEventPublisher;
    private final StockServerRedisTradePriceRepository stockServerTradePriceRepository;
    private final TradeMatchingService tradeMatchingService;
    private final AutoOrderTriggerService autoOrderTriggerService;
    private final TrailingStopTriggerService trailingStopTriggerService;
    private final OtocoEntryTriggerService otocoEntryTriggerService;
    private final OtocoExitTriggerService otocoExitTriggerService;
    private final AlertTriggerService alertTriggerService;
    private final MarketPhaseService marketPhaseService;
    private final LiveDailyCandleService liveDailyCandleService;
    private final LiveMinuteCandleService liveMinuteCandleService;
    private final StockTradingState stockTradingState;   // 기준가·거래정지·VI·수신 생존

    private MeterRegistry meterRegistry = Metrics.globalRegistry;

    @Autowired
    public void setMeterRegistry(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    /**
     * 파싱된 체결가 틱 1건을 처리 (파싱은 TradePriceTickParser 가 한 번만)
     * 종목별 단일 실행기(StockTickExecutor)의 그 종목 레인에서 호출됨
     */
    public void process(TradePriceTickMessage tradePriceTickMessage) {
        process(tradePriceTickMessage, TickMeta.UNKNOWN);
    }

    /**
     * 틱의 뒤쪽 필드(영업일·거래정지·시간 구분·장운영)로 거래 상태를 먼저 갱신하고 틱 종류를 정함
     *  - 예상 체결가 틱(시간 구분 A·B·D, VI 중 C): 실제 체결이 아니므로 저장·발행·발동·체결을 하지 않음
     *  - 우리가 다루지 않는 매매의 틱(장후 시간외 종가 등): 현재가·차트만 갱신하고 발동·체결·알림은 하지 않음
     *  - 단일가 체결 틱: 체결 매칭을 단일가로 (TradeMatchingService)
     */
    public void process(TradePriceTickMessage tradePriceTickMessage, TickMeta meta) {
        String stockCode = tradePriceTickMessage.stockCode();

        TickKind kind = classify(tradePriceTickMessage, meta);
        if (meta.expectedPriceOnly() || meta.viActive()) {
            log.debug("Skip expected-price tick. stockCode={}, hourClassCode={}", stockCode, meta.hourClassCode());
            return;
        }
        boolean tradable = kind != TickKind.OTHER;

        // 단계별로 격리: 앞 단계(예: Redis 저장, 자동주문 발동)가 실패해도
        // 같은 틱의 체결 매칭·장 마감 전환 등 나머지 단계는 반드시 수행되어야 함
        // 틱 1건의 전체 처리 시간 (11단계 합계)
        Timer.Sample tickSample = Timer.start(meterRegistry);
        runStep(stockCode, "saveTradePrice", () -> stockServerTradePriceRepository.save(tradePriceTickMessage));
        runStep(stockCode, "publishTradePrice", () -> redisTradePriceEventPublisher.publish(
                TradePriceTickEvent.fromMessage(tradePriceTickMessage)));
        if (tradable) {
            runStep(stockCode, "autoOrder", () -> autoOrderTriggerService.getExternalTickMessageAndTrigger(tradePriceTickMessage));
            runStep(stockCode, "trailingStop", () -> trailingStopTriggerService.getExternalTickMessageAndTrail(tradePriceTickMessage));
            runStep(stockCode, "otocoEntry", () -> otocoEntryTriggerService.getExternalTickMessageAndTriggerEntry(tradePriceTickMessage));
            runStep(stockCode, "otocoExit", () -> otocoExitTriggerService.getExternalTickMessageAndSettleExit(tradePriceTickMessage));
            runStep(stockCode, "tradeMatching", () -> tradeMatchingService.getExternalTickMessageAndTrade(tradePriceTickMessage, kind));
            runStep(stockCode, "alert", () -> alertTriggerService.getExternalTickMessageAndCheckAlerts(tradePriceTickMessage));
        } else {
            log.debug("Skip matching for non-regular trade tick. stockCode={}, operationCode={}",
                    stockCode, meta.marketOperationCode());
        }
        runStep(stockCode, "closingCall", () -> marketPhaseService.closeMarketAfterClosingCall(
                tradePriceTickMessage.stockCode(), tradePriceTickMessage.tradeTime()));
        runStep(stockCode, "dailyCandle", () -> liveDailyCandleService.buildAndPublish(stockCode, tradePriceTickMessage));
        runStep(stockCode, "minuteCandle", () -> liveMinuteCandleService.updateAndPublish(stockCode, tradePriceTickMessage));
        tickSample.stop(timer("tick.process", null));
    }

    /** 상태 갱신이 실패하면 접속매매 틱으로 봄 (체결·발동이 멈추지 않게) */
    private TickKind classify(TradePriceTickMessage tick, TickMeta meta) {
        try {
            return stockTradingState.onTick(tick, meta);
        } catch (Exception e) {
            log.error("Trade price tick step failed. stockCode={}, step=tradingState", tick.stockCode(), e);
            return TickKind.CONTINUOUS;
        }
    }

    private void runStep(String stockCode, String step, Runnable action) {
        // 단계별 처리 시간 (실패해도 걸린 시간은 기록)
        Timer.Sample sample = Timer.start(meterRegistry);
        try {
            action.run();
        } catch (Exception e) {
            log.error("Trade price tick step failed. stockCode={}, step={}", stockCode, step, e);
        } finally {
            sample.stop(timer("tick.step", step));
        }
    }

    // 종목 코드는 태그로 쓰지 않음 (종목 수만큼 시계열이 늘어나므로 단계 이름만 구분)
    private Timer timer(String name, String step) {
        Timer.Builder builder = Timer.builder(name).publishPercentileHistogram();
        if (step != null) {
            builder.tag("step", step);
        }
        return builder.register(meterRegistry);
    }
}
