package arile.toy.stocksystem.stockserver.external.stock.handler;

import arile.toy.stocksystem.stockserver.external.stock.event.StockSummaryTickEvent;
import arile.toy.stocksystem.stockserver.external.stock.event.publisher.RedisStockSummaryEventPublisher;
import arile.toy.stocksystem.stockserver.external.stock.message.StockSummaryTickMessage;
import arile.toy.stocksystem.stockserver.external.stock.repository.StockServerRedisStockSummaryRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
public class StockSummaryTickMessageHandler {

    private final RedisStockSummaryEventPublisher redisStockSummaryEventPublisher;
    private final StockServerRedisStockSummaryRepository stockServerStockSummaryRepository;

    /**
     * 파싱된 요약 1건을 저장·발행 (파싱은 TradePriceTickParser 가 체결가 틱과 함께 한 번만)
     */
    public void process(StockSummaryTickMessage stockSummaryTickMessage) {
        stockServerStockSummaryRepository.save(stockSummaryTickMessage);
        redisStockSummaryEventPublisher.publish(
                StockSummaryTickEvent.fromMessage(stockSummaryTickMessage));
    }
}
