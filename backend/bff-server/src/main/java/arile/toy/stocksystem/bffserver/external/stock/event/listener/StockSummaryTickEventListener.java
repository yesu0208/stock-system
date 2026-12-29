package arile.toy.stocksystem.bffserver.external.stock.event.listener;

import arile.toy.stocksystem.bffserver.account.service.ValuationPushScheduler;
import arile.toy.stocksystem.bffserver.external.stock.event.StockSummaryTickEvent;
import arile.toy.stocksystem.bffserver.session.UserRedisSubscriptionRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
public class StockSummaryTickEventListener {

    // 틱마다 접속자 전원을 다시 계산하지 않고, 그 종목 보유자만 표시해 주기(기본 300ms)마다 묶어 보냄
    private final ValuationPushScheduler valuationPushScheduler;
    private final UserRedisSubscriptionRegistry subscriptionManager;

    @EventListener
    public void handleAccountUpdate(StockSummaryTickEvent event) {
        try {
            valuationPushScheduler.onTick(event.stockCode(), subscriptionManager.getAllConnectedUsernames());
        } catch (Exception e) {
            log.error("Failed to mark account/portfolio updates", e);
        }
    }
}
