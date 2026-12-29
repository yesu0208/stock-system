package arile.toy.stocksystem.stockserver.market.phase;

import arile.toy.stocksystem.stockserver.common.cache.ResponseCacheRebuilder;
import arile.toy.stocksystem.stockserver.common.time.MarketDay;
import arile.toy.stocksystem.stockserver.external.stock.checker.MarketTimeChecker;
import arile.toy.stocksystem.stockserver.external.stock.manager.ExternalStockProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * 장 전 정리 (평일 08:40 KST)
 *
 * 전날 마감 정리(MarketCloseJob·AfterMarketCloseJob)가 실패해 열린 상태로 남은 주문·자동주문·트레일링 스탑·OTOCO 를 취소한다.
 * warmup 은 이제 '오늘 접수분'만 메모리에 올리므로 남은 항목이 매칭되지는 않지만, DB·화면에는 열린 주문으로 보이고
 * 사용자가 취소할 수도 없으므로 여기서 정리한다.
 *
 * - 같은 그룹의 여러 인스턴스가 동시에 돌지 않도록 그룹·날짜별 Redis 표시(SETNX)로 하루 한 번만 실행
 * - 환불은 outbox 로 나가고, account-server 는 '정산 이전 예약'의 환불로 보고 무시한다
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class PreOpenCleanupJob {

    private static final Duration RUN_MARK_TTL = Duration.ofHours(12);

    private final MarketCloseCleanupService marketCloseCleanupService;
    private final ExternalStockProperties externalStockProperties;
    private final MarketTimeChecker marketTimeChecker;
    private final StringRedisTemplate redisTemplate;
    private final ResponseCacheRebuilder responseCacheRebuilder;

    @Value("${server.group}")
    private String serverGroup;

    /** 테스트에서 시간을 바꿀 수 있게 */
    Clock clock = Clock.systemUTC();

    @Scheduled(cron = "0 40 8 * * MON-FRI", zone = "Asia/Seoul")
    public void runPreOpenCleanup() {
        if (marketTimeChecker.isTodayHoliday()) {
            log.info("[PreOpenCleanup] Today is a registered holiday. Skip.");
            return;
        }

        List<String> stockCodes = externalStockProperties.getOpen();
        if (stockCodes == null || stockCodes.isEmpty()) {
            return;
        }

        String runKey = "pre-open-cleanup:" + serverGroup + ":" + MarketDay.today(clock);
        if (!Boolean.TRUE.equals(redisTemplate.opsForValue().setIfAbsent(runKey, "DONE", RUN_MARK_TTL))) {
            log.info("[PreOpenCleanup] Already ran today. group={}", serverGroup);
            return;
        }

        Instant startOfToday = MarketDay.startOfToday(clock);
        int failures = marketCloseCleanupService.cleanUpStale(stockCodes, startOfToday);
        if (failures > 0) {
            log.error("[PreOpenCleanup] Some stale items could not be canceled. group={}, failures={}", serverGroup, failures);
        }

        // 화면용 응답 캐시를 DB 기준으로 다시 맞춤 (취소된 전날 항목·삭제 실패로 남은 항목 정리)
        responseCacheRebuilder.rebuild(stockCodes);
    }
}
