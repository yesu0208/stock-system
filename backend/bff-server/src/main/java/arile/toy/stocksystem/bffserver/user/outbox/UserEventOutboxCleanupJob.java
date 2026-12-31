package arile.toy.stocksystem.bffserver.user.outbox;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/** 발행 끝난 사용자 이벤트 outbox 정리 (매일 03:30, 기본 7일 보관) */
@Slf4j
@Component
public class UserEventOutboxCleanupJob {

    private final UserEventOutboxRepository repository;
    private final Duration retention;
    Clock clock = Clock.systemUTC();

    public UserEventOutboxCleanupJob(UserEventOutboxRepository repository,
                                     @Value("${cleanup.outbox-retention-days:7}") long retentionDays) {
        this.repository = repository;
        this.retention = Duration.ofDays(retentionDays);
    }

    @Scheduled(cron = "0 30 3 * * *", zone = "Asia/Seoul")
    @Transactional
    public void cleanUp() {
        Instant before = clock.instant().minus(retention);
        int deleted = repository.deletePublishedBefore(before);
        log.info("User event outbox cleanup done. before={}, deleted={}", before, deleted);
    }
}
