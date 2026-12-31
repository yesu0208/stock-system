package arile.toy.stocksystem.accountserver.batch.cleanup;

import arile.toy.stocksystem.accountserver.trade.repository.AppliedTradeRepository;
import arile.toy.stocksystem.accountserver.useraccount.repository.ProcessedRequestRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * 멱등 기록 정리 (매일 03:20, 기본 30일 보관)
 *  - applied_trades: 체결 중복 반영 방지 기록 (재전송은 며칠 안에 끝남)
 *  - processed_requests: 예약·환불 요청 결과
 *    기업 행위 기록(corporate:{actionId})은 남김 → 오래전 요청 번호를 다시 보내도 두 번 반영되지 않음
 * 원장(cash_ledger)은 지우지 않음 (잔고 설명·대사 근거)
 */
@Slf4j
@Component
public class RetentionCleanupJob {

    /** 기업 행위 중복 반영 방지 기록 (CorporateActionService) */
    static final String CORPORATE_ACTION_PREFIX = "corporate:";

    private final AppliedTradeRepository appliedTradeRepository;
    private final ProcessedRequestRepository processedRequestRepository;
    private final Duration retention;
    Clock clock = Clock.systemUTC();

    public RetentionCleanupJob(AppliedTradeRepository appliedTradeRepository,
                               ProcessedRequestRepository processedRequestRepository,
                               @Value("${cleanup.idempotency-retention-days:30}") long retentionDays) {
        this.appliedTradeRepository = appliedTradeRepository;
        this.processedRequestRepository = processedRequestRepository;
        this.retention = Duration.ofDays(retentionDays);
    }

    @Scheduled(cron = "0 20 3 * * *", zone = "Asia/Seoul")
    @Transactional
    public void cleanUp() {
        Instant before = clock.instant().minus(retention);
        int applied = appliedTradeRepository.deleteAppliedBefore(before);
        int processed = processedRequestRepository.deleteOlderThanKeeping(before, CORPORATE_ACTION_PREFIX);
        log.info("Idempotency records cleanup done. before={}, appliedTrades={}, processedRequests={}", before, applied, processed);
    }
}
