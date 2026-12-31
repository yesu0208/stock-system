package arile.toy.stocksystem.stockserver.common.cleanup;

import arile.toy.stocksystem.stockserver.trade.outbox.entity.OutboxStatus;
import arile.toy.stocksystem.stockserver.trade.outbox.repository.TradeOutboxRepository;
import arile.toy.stocksystem.stockserver.useraccount.outbox.AccountCommandOutboxRepository;
import arile.toy.stocksystem.stockserver.useraccount.outbox.AccountCommandStatus;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * 처리 끝난 outbox 정리 (매일 03:10, 기본 7일 보관)
 * 발행 끝난 체결 이벤트(PUBLISHED)와 처리 끝난 계좌 명령(DONE)이 쌓이면 테이블·인덱스가 커지고 폴링 쿼리가 느려지기 때문
 * FAILED 명령은 수동 확인 대상이라 지우지 않음. A·B 서버가 둘 다 돌아도 결과는 같음
 */
@Slf4j
@Component
public class OutboxCleanupJob {

    private final TradeOutboxRepository tradeOutboxRepository;
    private final AccountCommandOutboxRepository accountCommandOutboxRepository;
    private final Duration retention;
    Clock clock = Clock.systemUTC();

    public OutboxCleanupJob(TradeOutboxRepository tradeOutboxRepository,
                            AccountCommandOutboxRepository accountCommandOutboxRepository,
                            @Value("${cleanup.outbox-retention-days:7}") long retentionDays) {
        this.tradeOutboxRepository = tradeOutboxRepository;
        this.accountCommandOutboxRepository = accountCommandOutboxRepository;
        this.retention = Duration.ofDays(retentionDays);
    }

    @Scheduled(cron = "0 10 3 * * *", zone = "Asia/Seoul")
    @Transactional
    public void cleanUp() {
        Instant before = clock.instant().minus(retention);
        int trades = tradeOutboxRepository.deletePublishedBefore(OutboxStatus.PUBLISHED, before);
        int commands = accountCommandOutboxRepository.deleteByStatusBefore(AccountCommandStatus.DONE, before);
        log.info("Outbox cleanup done. before={}, tradeOutbox={}, accountCommandOutbox={}", before, trades, commands);
    }
}
