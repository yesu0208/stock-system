package arile.toy.stocksystem.stockserver.useraccount.outbox;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * outbox 명령 가져오기·결과 기록 (짧은 트랜잭션)
 * HTTP 전송은 트랜잭션 밖에서 하도록, 가져올 때는 '임대(lease)'만 걸고 바로 커밋한다.
 */
@Component
@RequiredArgsConstructor
public class AccountCommandOutboxClaimer {

    /** 전송 중 다른 인스턴스가 같은 명령을 가져가지 않게 미뤄두는 시간 (재시도 3회 × 타임아웃보다 길게) */
    static final Duration LEASE = Duration.ofSeconds(30);

    private final AccountCommandOutboxRepository repository;

    @Transactional
    public List<AccountCommandOutboxEntity> claim(int limit) {
        List<AccountCommandOutboxEntity> due = repository.lockDue(Instant.now(), limit);
        due.forEach(command -> command.lease(LEASE));
        return repository.saveAll(due);
    }

    @Transactional
    public void markDone(Long id, String note) {
        repository.findById(id).ifPresent(command -> command.markDone(note));
    }

    @Transactional
    public AccountCommandStatus markRetry(Long id, String error, int maxAttempts) {
        return repository.findById(id)
                .map(command -> {
                    command.markRetry(error, maxAttempts);
                    return command.getStatus();
                })
                .orElse(AccountCommandStatus.FAILED);
    }
}
