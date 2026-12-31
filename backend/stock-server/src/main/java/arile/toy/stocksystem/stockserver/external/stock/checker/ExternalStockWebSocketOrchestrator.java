package arile.toy.stocksystem.stockserver.external.stock.checker;

import arile.toy.stocksystem.stockserver.external.stock.approvalkey.ApprovalKeyService;
import arile.toy.stocksystem.stockserver.external.stock.event.ApprovalKeyRejectedEvent;
import arile.toy.stocksystem.stockserver.external.stock.listener.ExternalStockWebSocketClient;
import arile.toy.stocksystem.stockserver.external.stock.manager.ExternalStockProperties;
import arile.toy.stocksystem.stockserver.market.phase.GlobalMarketPhasePublisher;
import arile.toy.stocksystem.stockserver.market.phase.MarketPhaseService;
import arile.toy.stocksystem.stockserver.market.phase.StockServerMarketPhase;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;

@Component
@RequiredArgsConstructor
@Slf4j
public class ExternalStockWebSocketOrchestrator {

    private final ExternalStockWebSocketClient externalStockWebSocketClient;
    private final ApprovalKeyService approvalKeyService;
    private final ExternalStockProperties stockProperties;
    private final MarketTimeChecker marketTimeChecker;
    private final MarketPhaseService marketPhaseService;
    private final GlobalMarketPhasePublisher globalMarketPhasePublisher;

    // 재연결 백오프: 실패할 때마다 대기 5초 → 10초 → 20초 … 최대 5분
    // 3번 연속 실패하면 승인키를 버리고 다음 연결에서 새로 발급
    static final long BASE_BACKOFF_MILLIS = 5_000L;
    static final long MAX_BACKOFF_MILLIS = 5 * 60_000L;
    static final int INVALIDATE_KEY_AFTER_FAILURES = 3;
    private int consecutiveFailures;
    private long nextAttemptAtMillis;
    Clock clock = Clock.systemUTC();

    @Order(10)
    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        if (marketTimeChecker.isMarketOpenNow()) {
            log.info("Server started during market hours");
            marketPhaseService.setScheduledMarkets();
            tryConnectAndSubscribe();
            globalMarketPhasePublisher.publish(marketTimeChecker.resolvePhase());
        } else {
            log.info("Market closed at startup. Skip connect.");
            marketPhaseService.closeAllMarkets();
            globalMarketPhasePublisher.publish(StockServerMarketPhase.CLOSED);
        }
    }

    @Scheduled(cron = "35 49 8 ? * MON-FRI", zone = "Asia/Seoul")
    public void preConnectBeforeMorningCall() {
        if (marketTimeChecker.isTodayHoliday()) return;
        log.info("Pre-connect before morning call (30s buffer)");
        connectAndSubscribeIfNeeded();
    }

    @Scheduled(cron = "5 50 8 ? * MON-FRI", zone = "Asia/Seoul")
    public void connectAtMorningCall() {
        if (marketTimeChecker.isTodayHoliday()) return;
        log.info("Morning call trigger");
        tryConnectAndSubscribe();
        marketPhaseService.openMorningCall();
        globalMarketPhasePublisher.publish(StockServerMarketPhase.MORNING_CALL);
    }

    @Scheduled(cron = "0 0 9 ? * MON-FRI", zone = "Asia/Seoul")
    public void openRegularMarket() {
        if (marketTimeChecker.isTodayHoliday()) return;
        marketPhaseService.openRegularMarket();
        globalMarketPhasePublisher.publish(StockServerMarketPhase.OPEN);
    }

    @Scheduled(cron = "0 20 15 ? * MON-FRI", zone = "Asia/Seoul")
    public void openClosingCall() {
        if (marketTimeChecker.isTodayHoliday()) return;
        marketPhaseService.openClosingCall();
        globalMarketPhasePublisher.publish(StockServerMarketPhase.CLOSING_CALL);
    }


    @Scheduled(cron = "0 30 15 ? * MON-FRI", zone = "Asia/Seoul")
    public void publishClosedAtSessionEnd() {
        if (marketTimeChecker.isTodayHoliday()) return;
        globalMarketPhasePublisher.publish(StockServerMarketPhase.CLOSED);
    }

    @Scheduled(cron = "0 38 15 ? * MON-FRI", zone = "Asia/Seoul")
    public void closeRegularMarket() {
        if (marketTimeChecker.isTodayHoliday()) return;
        marketPhaseService.closeScheduledOpenMarkets();
    }

    @Scheduled(cron = "5 0 16 ? * MON-FRI", zone = "Asia/Seoul")
    public void openAfterMarket() {
        if (marketTimeChecker.isTodayHoliday()) return;
        log.info("After-market trigger");
        tryConnectAndSubscribe();
        marketPhaseService.openAfterMarket();
        globalMarketPhasePublisher.publish(StockServerMarketPhase.AFTER);
    }

    @Scheduled(fixedDelay = 5_000)
    public void reconnectIfDisconnected() {
        if (!marketTimeChecker.shouldMaintainConnection()) return;
        if (externalStockWebSocketClient.isConnected()) return;
        if (!readyForAttempt()) return;   // 실패 뒤 백오프 중

        log.warn("WebSocket disconnected. Reconnecting...");
        connectAndSubscribeIfNeeded();
        marketPhaseService.setScheduledMarkets();
    }

    @Scheduled(cron = "0 0 20 ? * MON-FRI", zone = "Asia/Seoul")
    public void disconnectAtAfterMarketClose() {
        if (marketTimeChecker.isTodayHoliday()) return;
        externalStockWebSocketClient.disconnect();
        marketPhaseService.closeAllMarkets();
        globalMarketPhasePublisher.publish(StockServerMarketPhase.CLOSED);
    }

    private void tryConnectAndSubscribe() {
        try {
            connectAndSubscribeIfNeeded();
        } catch (Exception e) {
            log.error("External stock websocket connect failed. Will retry by reconnect scheduler.", e);
        }
    }

    private synchronized void connectAndSubscribeIfNeeded() {
        if (externalStockWebSocketClient.isConnected()) return;

        try {
            // 승인키는 캐시해 재사용 (연결할 때마다 발급하지 않음)
            String approvalKey = approvalKeyService.getApprovalKey();
            externalStockWebSocketClient.connect(approvalKey);

            stockProperties.getOpen()
                    .forEach(externalStockWebSocketClient::subscribe);
            consecutiveFailures = 0;
            nextAttemptAtMillis = 0;
        } catch (RuntimeException e) {
            onConnectFailure();
            throw e;
        }
    }

    /** 연결 실패: 백오프를 늘리고, 계속 실패하면 승인키를 새로 받게 함 */
    private void onConnectFailure() {
        consecutiveFailures++;
        if (consecutiveFailures >= INVALIDATE_KEY_AFTER_FAILURES) {
            approvalKeyService.invalidate();
        }
        long backoff = Math.min(MAX_BACKOFF_MILLIS, BASE_BACKOFF_MILLIS << Math.min(consecutiveFailures - 1, 10));
        nextAttemptAtMillis = clock.millis() + backoff;
        log.warn("External stock websocket connect failed {} time(s). Next attempt in {}s.",
                consecutiveFailures, backoff / 1000);
    }

    private synchronized boolean readyForAttempt() {
        return clock.millis() >= nextAttemptAtMillis;
    }

    /** KIS 가 승인키를 거절 → 키를 버리고 연결을 끊음 → 재연결 스케줄러가 새 키로 다시 연결 */
    @EventListener
    public void onApprovalKeyRejected(ApprovalKeyRejectedEvent event) {
        log.error("KIS rejected approval key: {}. Reconnecting with a new key.", event.message());
        approvalKeyService.invalidate();
        try {
            externalStockWebSocketClient.disconnect();
        } catch (RuntimeException e) {
            log.warn("Disconnect after approval key rejection failed.", e);
        }
    }
}
