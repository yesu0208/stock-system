package arile.toy.stocksystem.stockserver.market.phase;

import arile.toy.stocksystem.stockserver.external.stock.checker.MarketTimeChecker;
import arile.toy.stocksystem.stockserver.external.stock.manager.ExternalStockProperties;
import arile.toy.stocksystem.stockserver.useraccount.client.AccountApiClient;
import arile.toy.stocksystem.stockserver.useraccount.outbox.AccountCommandOutboxPublisher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;

@Component
@RequiredArgsConstructor
@Slf4j
public class MarketCloseJob {

    private final MarketCloseLock marketCloseLock;
    private final MarketCloseCleanupService marketCloseCleanupService;
    private final AccountApiClient accountApiClient;
    private final MarketClosePublisher marketClosePublisher;
    private final ExternalStockProperties externalStockProperties;
    private final MarketCloseCoordinator marketCloseCoordinator;
    private final MarketTimeChecker marketTimeChecker;
    private final AccountCommandOutboxPublisher accountCommandOutboxPublisher;

    /** 정리 실패 건 재시도 횟수·간격 */
    private static final int CLEANUP_ATTEMPTS = 3;
    /** 테스트에서 0 으로 바꿀 수 있게 인스턴스 필드 */
    long cleanupRetryDelayMillis = 10_000L;

    @Scheduled(cron = "0 40 15 * * MON-FRI", zone = "Asia/Seoul")
    public void runMarketCloseJob() {

        if (marketTimeChecker.isTodayHoliday()) {
            log.info("[MarketCloseJob] Today is a registered holiday. Skip.");
            return;
        }

        if (!marketCloseLock.acquire()) {
            log.info("[MarketCloseJob] Another instance already running market close job.");
            return;
        }

        log.info("[MarketCloseJob] market close job started.");

        try {
            // 정리 실패 건은 몇 번 더 시도 (한 번만 시도하면 실패한 주문이 다음 날 warmup 으로 부활한다)
            // 그래도 남으면 완료 표시·정산까지 진행 (정산이 묶인 예약금을 풀어 주는 안전망)
            cleanUpWithRetry();

            boolean isLast = marketCloseCoordinator.markDoneAndCheckLast();

            if (isLast) {
                // 취소로 생긴 환불 명령을 먼저 최대한 보낸 뒤 정산 (정산과 늦은 환불이 섞이지 않게)
                accountCommandOutboxPublisher.drain(Duration.ofSeconds(60));
                accountApiClient.settleAll();
                marketClosePublisher.publishMarketClose("REGULAR");
                log.info("[MarketCloseJob] all groups finished cancel. settle-all triggered by this server.");
            } else {
                log.info("[MarketCloseJob] waiting for other groups to finish cancel before settle.");
            }

            log.info("[MarketCloseJob] market closing job finished.");

        } catch (Exception e) {
            log.error("[MarketCloseJob] market closing job failed.", e);

        } finally {
            marketCloseLock.release();
        }
    }

    private void cleanUpWithRetry() {
        for (int attempt = 1; attempt <= CLEANUP_ATTEMPTS; attempt++) {
            int failures = marketCloseCleanupService.cleanUp(externalStockProperties.getOpen());
            if (failures == 0) {
                return;
            }
            log.warn("[MarketCloseJob] cleanup failures={} (attempt {}/{})", failures, attempt, CLEANUP_ATTEMPTS);
            if (attempt < CLEANUP_ATTEMPTS) {
                try {
                    Thread.sleep(cleanupRetryDelayMillis);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }
}
