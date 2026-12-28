package arile.toy.stocksystem.stockserver.useraccount.outbox;

import arile.toy.stocksystem.stockserver.useraccount.client.AccountApiClient;
import arile.toy.stocksystem.stockserver.useraccount.client.AccountApiClient.CallResult;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * 환불·무효화 명령 전송기
 * - 200ms 마다 보낼 차례인 명령을 가져와(임대) 트랜잭션 밖에서 account-server 로 전송
 * - 성공·거절(확정) → DONE, 전송 실패 → 지수 백오프 재시도, 한도 초과 → FAILED (+ 메트릭, FAILED 증가 알림)
 * - 거절은 '환불할 예약이 이미 없음'(장 마감 정산으로 풀림 등)이므로 다시 보내도 결과가 같아 종료 처리
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class AccountCommandOutboxPublisher {

    static final int BATCH_SIZE = 50;
    static final int MAX_ATTEMPTS = 30;

    private final AccountCommandOutboxClaimer claimer;
    private final AccountApiClient accountApiClient;
    private final AccountCommandOutboxRepository repository;

    private MeterRegistry meterRegistry = Metrics.globalRegistry;

    @Autowired
    public void setMeterRegistry(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    @Scheduled(fixedDelay = 200)
    public void publishDue() {
        try {
            publishBatch();
        } catch (Exception e) {
            log.error("Account command outbox publish failed.", e);
        }
    }

    /** @return 이번에 처리한 명령 수 */
    int publishBatch() {
        List<AccountCommandOutboxEntity> commands = claimer.claim(BATCH_SIZE);

        for (AccountCommandOutboxEntity command : commands) {
            CallResult result = accountApiClient.send(command);

            switch (result) {
                case SUCCESS -> claimer.markDone(command.getAccountCommandId(), null);
                case REJECTED -> {
                    log.warn("Account command rejected (nothing to apply). Marking done. requestId={}, type={}",
                            command.getRequestId(), command.getCommandType());
                    meterRegistry.counter("account.command.rejected", "type", command.getCommandType().name()).increment();
                    claimer.markDone(command.getAccountCommandId(), "REJECTED");
                }
                case UNKNOWN -> {
                    AccountCommandStatus status = claimer.markRetry(command.getAccountCommandId(), "UNKNOWN", MAX_ATTEMPTS);
                    if (status == AccountCommandStatus.FAILED) {
                        log.error("Account command FAILED after {} attempts. Manual check required. requestId={}, type={}, username={}",
                                MAX_ATTEMPTS, command.getRequestId(), command.getCommandType(), command.getUsername());
                        meterRegistry.counter("account.command.failed", "type", command.getCommandType().name()).increment();
                    }
                }
            }
        }
        return commands.size();
    }

    /**
     * 장 마감 정산 전에 남은 환불을 최대한 먼저 보냄 (정산과 늦은 환불이 섞이지 않게)
     * @return 시간 안에 모두 보냈으면 true
     */
    public boolean drain(Duration timeout) {
        Instant deadline = Instant.now().plus(timeout);
        while (Instant.now().isBefore(deadline)) {
            int processed = publishBatch();
            if (processed == 0 && repository.countByStatus(AccountCommandStatus.PENDING) == 0) {
                return true;
            }
            if (processed == 0) {
                sleep(200);
            }
        }
        long remaining = repository.countByStatus(AccountCommandStatus.PENDING);
        log.warn("Account command outbox not fully drained before deadline. pending={}", remaining);
        return remaining == 0;
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
