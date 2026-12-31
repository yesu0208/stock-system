package arile.toy.stocksystem.accountserver.rank.scheduler;

import arile.toy.stocksystem.accountserver.market.holiday.HolidayRegistry;
import arile.toy.stocksystem.accountserver.rank.publisher.RankUpdatedPublisher;
import arile.toy.stocksystem.accountserver.rank.service.DailyRankBatchService;
import arile.toy.stocksystem.accountserver.batch.entity.BatchStep;
import arile.toy.stocksystem.accountserver.batch.service.BatchRunService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDate;

@Component
@RequiredArgsConstructor
@Slf4j
public class DailyRankBatchScheduler {

    private static final String LOCK_KEY = "lock:rank:daily-batch";
    private static final Duration LOCK_TTL = Duration.ofMinutes(30);

    private final StringRedisTemplate redisTemplate;
    private final DailyRankBatchService dailyRankBatchService;
    private final RankUpdatedPublisher rankUpdatedPublisher;
    private final HolidayRegistry holidayRegistry;

    /**
     * 20:15 — DailyLeverageBatchScheduler(20:10 이자 청구) 직후 실행.
     * 애프터마켓까지 반영된 최종 상태를 기준으로 수익률·랭크를 계산하기 위해
     * 정규장 마감(15:50) → 애프터마켓 마감(20:15)으로 이동.
     */
    // 단계 기록 (테스트 슬라이스에서는 없음 → 시각으로만 실행)
    private BatchRunService batchRunService;

    @Autowired(required = false)
    public void setBatchRunService(BatchRunService batchRunService) {
        this.batchRunService = batchRunService;
    }

    // 5분마다 앞 단계(LEVERAGE)가 끝났는지 확인하고, 끝났으면 하루 한 번만 실행 (실패하면 다음 확인 때 재시도)
    @Scheduled(cron = "0 15/5 20-23 * * MON-FRI", zone = "Asia/Seoul")
    public void run() {

        if (holidayRegistry.isHoliday(LocalDate.now())) {
            log.info("[DailyRankBatch] Today is a registered holiday. Skip.");
            return;
        }

        if (!acquireLock()) {
            log.info("[DailyRankBatch] Another instance already running.");
            return;
        }

        LocalDate today = batchRunService != null ? batchRunService.today() : null;
        try {
            if (batchRunService != null) {
                if (!batchRunService.shouldRun(today, BatchStep.RANK, BatchStep.LEVERAGE)) {
                    return;
                }
                batchRunService.markRunning(today, BatchStep.RANK);
            }
            dailyRankBatchService.runDailyBatch();
            rankUpdatedPublisher.publish();
            if (batchRunService != null) {
                batchRunService.markDone(today, BatchStep.RANK);
            }
        } catch (RuntimeException e) {
            if (batchRunService != null) {
                batchRunService.markFailed(today, BatchStep.RANK, e.toString());
            }
            throw e;
        } finally {
            redisTemplate.delete(LOCK_KEY);
        }
    }

    private boolean acquireLock() {
        return Boolean.TRUE.equals(
                redisTemplate.opsForValue().setIfAbsent(LOCK_KEY, "LOCKED", LOCK_TTL));
    }
}
