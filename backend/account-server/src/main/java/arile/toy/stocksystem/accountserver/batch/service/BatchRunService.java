package arile.toy.stocksystem.accountserver.batch.service;

import arile.toy.stocksystem.accountserver.batch.entity.BatchRunEntity;
import arile.toy.stocksystem.accountserver.batch.entity.BatchStatus;
import arile.toy.stocksystem.accountserver.batch.entity.BatchStep;
import arile.toy.stocksystem.accountserver.batch.repository.BatchRunRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;

/**
 * 장 마감 뒤 배치 순서 보장 (정산 → 레버리지 이자 → 등급)
 * 단계마다 batch_runs 에 RUNNING/DONE/FAILED 기록, 다음 단계는 앞 단계 DONE 을 확인한 뒤에만 실행 (5분마다 확인·재시도)
 * 시각으로만 이어 두면 앞 단계가 늦거나 실패해도 다음 단계가 그대로 돌기 때문
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BatchRunService {

    static final ZoneId KST = ZoneId.of("Asia/Seoul");
    /** 이 시각 이후 시도에서도 앞 단계가 끝나지 않았으면 오류 로그 (알림 대상) */
    static final LocalTime LAST_ATTEMPT = LocalTime.of(23, 55);
    /** 애프터마켓이 끝나고 미체결 정리·정산이 시작되는 시각 */
    static final LocalTime SETTLE_FROM = LocalTime.of(20, 0);

    private final BatchRunRepository batchRunRepository;

    Clock clock = Clock.systemUTC();

    public LocalDate today() {
        return LocalDate.now(clock.withZone(KST));
    }

    public boolean isLastAttempt() {
        return !LocalTime.now(clock.withZone(KST)).isBefore(LAST_ATTEMPT);
    }

    /**
     * 거래일 20:00 이후인데 오늘 정산(SETTLE)이 아직 끝나지 않았으면 true
     * 그 사이에는 미체결 주문·예약이 남아 있어 보유 수량·현금을 바꾸면 정리·정산과 어긋남
     */
    public boolean isWaitingForSettle(boolean tradingDay) {
        LocalDateTime now = LocalDateTime.now(clock.withZone(KST));
        return tradingDay
                && !now.toLocalTime().isBefore(SETTLE_FROM)
                && !isDone(now.toLocalDate(), BatchStep.SETTLE);
    }

    @Transactional(readOnly = true)
    public boolean isDone(LocalDate date, BatchStep step) {
        return batchRunRepository.findByRunDateAndStep(date, step)
                .map(run -> run.getStatus() == BatchStatus.DONE)
                .orElse(false);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markRunning(LocalDate date, BatchStep step) {
        BatchRunEntity run = batchRunRepository.findByRunDateAndStep(date, step)
                .orElseGet(() -> BatchRunEntity.running(date, step, clock.instant()));
        run.restart(clock.instant());
        batchRunRepository.save(run);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markDone(LocalDate date, BatchStep step) {
        finish(date, step, BatchStatus.DONE, null);
        log.info("[Batch] {} {} DONE", date, step);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markFailed(LocalDate date, BatchStep step, String message) {
        finish(date, step, BatchStatus.FAILED, message);
        log.error("[Batch] {} {} FAILED: {}", date, step, message);
    }

    private void finish(LocalDate date, BatchStep step, BatchStatus status, String message) {
        BatchRunEntity run = batchRunRepository.findByRunDateAndStep(date, step)
                .orElseGet(() -> BatchRunEntity.running(date, step, clock.instant()));
        run.finish(status, clock.instant(), message);
        batchRunRepository.save(run);
    }

    /**
     * 앞 단계(prerequisite)가 오늘 끝났고 이 단계(step)는 아직이면 true
     * 앞 단계가 아직이면 false (마지막 시도 시각이 지나면 오류 로그 → 알림)
     */
    public boolean shouldRun(LocalDate date, BatchStep step, BatchStep prerequisite) {
        if (isDone(date, step)) {
            return false;
        }
        if (prerequisite != null && !isDone(date, prerequisite)) {
            if (isLastAttempt()) {
                log.error("[Batch] {} {} not done by {}. {} skipped today.", date, prerequisite, LAST_ATTEMPT, step);
            } else {
                log.info("[Batch] {} waiting for {} ({}).", step, prerequisite, date);
            }
            return false;
        }
        return true;
    }
}
