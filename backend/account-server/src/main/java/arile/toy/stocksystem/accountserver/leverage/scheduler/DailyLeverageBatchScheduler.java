package arile.toy.stocksystem.accountserver.leverage.scheduler;

import arile.toy.stocksystem.accountserver.leverage.event.publisher.InterestAppliedPublisher;
import arile.toy.stocksystem.accountserver.leverage.service.LeverageDailyBatchService;
import arile.toy.stocksystem.accountserver.market.holiday.HolidayRegistry;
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
public class DailyLeverageBatchScheduler {

    private static final String LOCK_KEY = "lock:leverage:daily-batch";
    private static final Duration LOCK_TTL = Duration.ofMinutes(10);

    private final StringRedisTemplate redisTemplate;
    private final LeverageDailyBatchService leverageDailyBatchService;
    private final InterestAppliedPublisher interestAppliedPublisher;
    private final HolidayRegistry holidayRegistry;

    /**
     * DailyRankBatchScheduler(20:15)보다 먼저 실행
     * RP 등급 계산(TotalAssetCalculator)이 레버리지 포지션의 대출금을 기준으로 순자산을 산정하므로,
     * 이자 누적이 반영된 이후에 등급 배치가 돌아야 정확
     *
     * 20:10 — AfterMarketCloseJob(20:05 미체결 정리) 직후,
     * DailyRankBatchScheduler(20:15) 이전에 실행되도록 배치.
     * 애프터마켓까지 반영된 최종 상태를 기준으로 이자·수익률·등급을 계산하기 위해
     * 정규장 마감(15:45) → 애프터마켓 마감(20:10)으로 이동.
     */
    // 단계 기록 (테스트 슬라이스에서는 없음 → 시각으로만 실행)
    private BatchRunService batchRunService;

    @Autowired(required = false)
    public void setBatchRunService(BatchRunService batchRunService) {
        this.batchRunService = batchRunService;
    }

    // 5분마다 앞 단계(SETTLE)가 끝났는지 확인하고, 끝났으면 하루 한 번만 실행 (실패하면 다음 확인 때 재시도)
    @Scheduled(cron = "0 10/5 20-23 * * MON-FRI", zone = "Asia/Seoul")
    public void run() {

        if (holidayRegistry.isHoliday(LocalDate.now())) {
            log.info("[LeverageDailyBatch] Today is a registered holiday. Skip.");
            return;
        }

        if (!acquireLock()) {
            log.info("[LeverageDailyBatch] Another instance already running.");
            return;
        }

        LocalDate today = batchRunService != null ? batchRunService.today() : null;
        try {
            if (batchRunService != null) {
                if (!batchRunService.shouldRun(today, BatchStep.LEVERAGE, BatchStep.SETTLE)) {
                    return;
                }
                batchRunService.markRunning(today, BatchStep.LEVERAGE);
            }
            leverageDailyBatchService.runDailyLeverageBatch();
            interestAppliedPublisher.publish();
            if (batchRunService != null) {
                batchRunService.markDone(today, BatchStep.LEVERAGE);
            }
        } catch (RuntimeException e) {
            if (batchRunService != null) {
                batchRunService.markFailed(today, BatchStep.LEVERAGE, e.toString());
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
